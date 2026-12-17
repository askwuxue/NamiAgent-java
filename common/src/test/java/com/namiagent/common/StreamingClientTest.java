package com.namiagent.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
    private volatile int requests;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private StreamingClient mock(int status, String contentType, String... parts) throws IOException {
        return mock(ModelHttp.DEFAULT_TIMEOUT, status, contentType, parts);
    }

    private StreamingClient mock(Duration timeout, int status, String contentType, String... parts) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                requests++;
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
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/";
        return new StreamingClient(new ModelHttp("dummy-secret", baseUrl, timeout), e -> {
            events.add(e);
            if (e.path("type").asString().equals("delta")) {
                firstDelta.countDown();
            }
        });
    }

    private void assertSingleFailure() {
        assertThat(requests).isEqualTo(1);
        assertThat(events).extracting(e -> e.path("type").asString()).containsExactly("request", "error");
        assertThat(events.getLast().path("requestId")).isEqualTo(events.getFirst().path("requestId"));
        assertThat(events.getLast().path("text").asString()).isNotBlank();
        assertThat(events.toString()).doesNotContain("dummy-secret", "Authorization");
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
            assertThat(requests).isEqualTo(1);
            long requestId = events.getFirst().path("requestId").asLong();
            assertThat(requestId).isPositive();
            assertThat(events).allSatisfy(e -> {
                assertThat(e.path("requestId").asLong()).isEqualTo(requestId);
                assertThat(e.path("at").asLong()).isPositive();
            });
            assertThat(events.getFirst().path("body")).isEqualTo(sentBody.get());
            assertThat(sentBody.get().path("stream").asBoolean()).isTrue();
            assertThat(sentBody.get().has("tools")).isFalse();
            assertThat(sentBody.get().has("requestId")).isFalse();
            assertThat(sentBody.get().path("stream_options").path("include_usage").asBoolean()).isTrue();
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
            assertThat(reply.completionTokens()).isEqualTo(6);
            assertThat(events.getLast().path("message")).isEqualTo(Json.parse(Json.stringify(reply.message())));
        }
    }

    @Test
    void passesRawArgumentsAndReasoningBackToNextRequestWithoutInventingUsage() throws IOException {
        String stream = """
                data: {"choices":[{"delta":{"reasoning_content":"先"}}]}

                data: {"choices":[{"delta":{"content":"准备","reasoning_content":"检查","tool_calls":[
                data: {"index":0,"id":"a","function":{"name":"read_file","arguments":"{invalid "}},
                data: {"index":1,"id":"b","function":{"name":"list_dir","arguments":"{}"}}
                data: ]},"finish_reason":"tool_calls"}]}

                data: [DONE]

                """;
        try (StreamingClient client = mock(200, "text/event-stream", stream)) {
            ChatResponse reply = client.create(QUESTION);
            assertThat(reply.message().content()).isEqualTo("准备");
            assertThat(reply.message().reasoningContent()).isEqualTo("先检查");
            assertThat(reply.message().toolCalls()).extracting(ToolCall::arguments).containsExactly("{invalid ", "{}");
            assertThat(reply.usage()).isNull();
            assertThat(events.getLast().has("usage")).isFalse();

            var history = List.of(ChatMessage.user("你好"), reply.message(),
                    ChatMessage.tool("a", "参数解析错误"), ChatMessage.tool("b", "目录为空"));
            var tools = List.of(Json.parseObject("{\"type\":\"function\"}"));
            client.create(ChatRequest.of("model", history, tools));
            assertThat(sentBody.get().path("messages")).isEqualTo(Json.parse(Json.stringify(history)));
            assertThat(sentBody.get().path("tools")).isEqualTo(Json.parse(Json.stringify(tools)));
            assertThat(events.getLast().path("requestId")).isNotEqualTo(events.getFirst().path("requestId"));
            assertThat(requests).isEqualTo(2);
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
            assertThat(requests).isEqualTo(1);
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
            assertSingleFailure();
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
            assertSingleFailure();
        }
    }

    @Test
    void hidesHttpErrorBodyThatMightEchoCredentials() throws IOException {
        try (StreamingClient client = mock(401, "application/json", "{\"error\":\"Authorization: Bearer dummy-secret\"}")) {
            assertThatThrownBy(() -> client.create(QUESTION)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("401").hasMessageNotContaining("dummy-secret").hasMessageNotContaining("Authorization");
            assertSingleFailure();
        }
    }

    @Test
    void malformedFrameAfterToolDataCannotReturnAnAction() throws IOException {
        String stream = """
                data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"read_file","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}

                data: {"error":dummy-secret}

                data: [DONE]

                """;
        try (StreamingClient client = mock(200, "text/event-stream", stream)) {
            assertThatThrownBy(() -> client.create(QUESTION))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("JSON");
            assertSingleFailure();
        }
    }

    @Test
    void malformedArgumentFieldNeverTurnsIntoAnEmptyInvocation() throws IOException {
        String stream = """
                data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"read_file","arguments":{"path":"x"}}}]},"finish_reason":"tool_calls"}]}

                data: [DONE]

                """;
        try (StreamingClient client = mock(200, "text/event-stream", stream)) {
            assertThatThrownBy(() -> client.create(QUESTION))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("字段格式");
            assertSingleFailure();
        }
    }

    @Test
    void rejectsErrorEventsEvenOnHttpSuccess() throws IOException {
        try (StreamingClient client = mock(200, "text/event-stream",
                "data: {\"error\":{\"message\":\"Authorization: Bearer dummy-secret\"}}\n\n")) {
            assertThatThrownBy(() -> client.create(QUESTION))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("返回错误");
            assertSingleFailure();
        }
    }

    @Test
    void timesOutWhenBodyStallsAfterHeaders() throws IOException {
        // 只发注释，服务端等不到首段文字的确认。客户端必须主动结束读取。
        try (StreamingClient client = mock(Duration.ofSeconds(1), 200, "text/event-stream",
                ": waiting\n\n", "data: [DONE]\n\n")) {
            assertThatThrownBy(() -> client.create(QUESTION))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("超时");
            assertSingleFailure();
        } finally {
            firstDelta.countDown();
        }
    }
}
