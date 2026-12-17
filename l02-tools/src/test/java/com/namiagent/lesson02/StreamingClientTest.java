package com.namiagent.lesson02;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Json;
import com.namiagent.common.ToolCall;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class StreamingClientTest {
    private static final ChatRequest QUESTION = ChatRequest.withoutTools("model", List.of(ChatMessage.user("你好")));
    private final List<ObjectNode> events = new ArrayList<>();
    private final AtomicReference<JsonNode> sentBody = new AtomicReference<>();
    private final CountDownLatch firstDelta = new CountDownLatch(1);
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private StreamingClient mock(int status, String contentType, String... parts) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                sentBody.set(Json.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                exchange.getResponseHeaders().set("Content-Type", contentType);
                exchange.sendResponseHeaders(status, 0);
                for (int i = 0; i < parts.length; i++) {
                    // 两段时，服务端必须等客户端看到第一段才会发第二段，防止整包缓冲也能通过。
                    if (i > 0 && !firstDelta.await(5, TimeUnit.SECONDS)) {
                        return;
                    }
                    exchange.getResponseBody().write(parts[i].getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseBody().flush();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        return new StreamingClient("dummy-secret", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/", e -> {
            events.add(e);
            if (e.path("type").asString().equals("delta")) {
                firstDelta.countDown();
            }
        });
    }

    @Test
    void firstDeltaArrivesBeforeEndAndRequestMatchesTheWire() throws IOException {
        String first = """
                : keep-alive

                data: {"choices":[{"delta":{"role":"assistant","content":""}}],"usage":null}

                data: {"choices":[{"delta":{"reasoning_content":"思"}}]}

                data: {"choices":[{"delta":{"reasoning_content":"考","content":"你"}}]}

                """;
        String last = """
                data: {"choices":[{"delta":{"content":"好"},"finish_reason":"stop"}],
                data: "usage":{"prompt_tokens":8,"completion_tokens":5,"total_tokens":13}}

                data: [DONE]

                """;
        try (StreamingClient client = mock(200, "text/event-stream; charset=utf-8", first, last)) {
            ChatResponse reply = client.create(QUESTION);
            assertThat(reply.message()).isEqualTo(ChatMessage.assistant("你好", "思考", null));
            assertThat(reply.promptTokens()).isEqualTo(8);
            assertThat(reply.completionTokens()).isEqualTo(5);
            assertThat(events).extracting(e -> e.path("type").asString())
                    .containsExactly("request", "reasoning", "reasoning", "delta", "delta", "response");
            assertThat(events.get(3).path("text").asString()).isEqualTo("你");
            assertThat(events.getFirst().path("body")).isEqualTo(sentBody.get());
            assertThat(sentBody.get().path("stream").asBoolean()).isTrue();
            assertThat(sentBody.get().has("tools")).isFalse();
            assertThat(events.getLast().path("finish_reason").asString()).isEqualTo("stop");
            assertThat(events.getLast().path("status").asInt()).isEqualTo(200);
            assertThat(events.getLast().path("usage").path("total_tokens").asInt()).isEqualTo(13);
            assertThat(events.getLast().path("message").path("reasoning_content").asString()).isEqualTo("思考");
            assertThat(events.toString()).doesNotContain("dummy-secret", "Authorization");
        }
    }

    @Test
    void joinsInterleavedCallsByIndexAndReadsSeparateUsageChunk() throws IOException {
        String stream = """
                data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"b","function":{"name":"read_","arguments":"{\\\"path\\\":"}}]}}]}

                data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"list_dir","arguments":"{"}}]}}]}

                data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"","function":{"name":"file","arguments":"\\\"你.txt\\\"}"}},{"index":0,"function":{"arguments":"}"}}]},"finish_reason":"tool_calls"}]}

                data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":6}}

                data: [DONE]

                """;
        try (StreamingClient client = mock(200, "text/event-stream", stream)) {
            ChatResponse reply = client.create(QUESTION);
            assertThat(reply.message().toolCalls()).containsExactly(
                    ToolCall.function("a", "list_dir", "{}"),
                    ToolCall.function("b", "read_file", "{\"path\":\"你.txt\"}"));
            assertThat(reply.promptTokens()).isEqualTo(12);
            assertThat(events.getLast().path("message")).isEqualTo(Json.parse(Json.stringify(reply.message())));
        }
    }

    @Test
    void acceptsOrdinaryJsonWithoutInventingDeltas() throws IOException {
        String body = """
                {"choices":[{"message":{"content":null,"reasoning_content":"读文件","tool_calls":[
                  {"id":"a","function":{"name":"list_dir","arguments":"{}"}},
                  {"id":"b","function":{"name":"read_file","arguments":"{}"}}
                ]}}]}
                """;
        try (StreamingClient client = mock(200, "application/json; charset=UTF-8", body)) {
            ChatResponse reply = client.create(QUESTION);
            assertThat(reply.message().toolCalls()).extracting(ToolCall::id).containsExactly("a", "b");
            assertThat(reply.message().reasoningContent()).isEqualTo("读文件");
            assertThat(reply.usage()).isNull();
            assertThat(events).extracting(e -> e.path("type").asString()).containsExactly("request", "response");
        }
    }

    @Test
    void refusesToolCallsAfterDisconnectEvenIfTheLastFragmentLooksComplete() throws IOException {
        String stream = """
                data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"list_dir","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}

                """;
        try (StreamingClient client = mock(200, "text/event-stream", stream)) {
            assertThatThrownBy(() -> client.create(QUESTION))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("[DONE]");
            assertThat(events).hasSize(1);
        }
    }

    @Test
    void doneWithoutFinishReasonDoesNotAuthorizeToolCalls() throws IOException {
        String stream = """
                data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"list_dir","arguments":"{}"}}]}}]}

                data: [DONE]

                """;
        try (StreamingClient client = mock(200, "text/event-stream", stream)) {
            assertThatThrownBy(() -> client.create(QUESTION))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("未正常完成工具调用");
            assertThat(events).hasSize(1);
        }
    }

    @Test
    void hidesHttpErrorBodyThatMightEchoCredentials() throws IOException {
        try (StreamingClient client = mock(401, "application/json", "{\"error\":\"Authorization: Bearer dummy-secret\"}")) {
            assertThatThrownBy(() -> client.create(QUESTION)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("401").hasMessageNotContaining("dummy-secret").hasMessageNotContaining("Authorization");
            assertThat(events.toString()).doesNotContain("dummy-secret", "Authorization");
        }
    }
}
