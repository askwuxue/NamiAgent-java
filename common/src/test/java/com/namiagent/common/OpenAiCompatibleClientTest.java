package com.namiagent.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class OpenAiCompatibleClientTest {

    @Test
    void parseDotEnvHandlesCommentsExportAndQuotes() {
        String content = """
                # comment
                API_KEY = "sk-test-123"
                export BASE_URL='https://api.deepseek.com/'
                MODEL=deepseek-flash
                """;
        Map<String, String> parsed = Env.parseDotEnv(content);
        assertThat(parsed)
                .containsEntry("API_KEY", "sk-test-123")
                .containsEntry("BASE_URL", "https://api.deepseek.com/")
                .containsEntry("MODEL", "deepseek-flash");
    }

    @Test
    void chatMessageAndRequestPreserveReasoningContentAndOmitNullFields() {
        ChatMessage assistantWithThought = ChatMessage.assistant(
                null,
                "先检查当前目录结构",
                List.of(ToolCall.function("call_1", "read_file", "{\"path\":\"README.md\"}")));
        ChatMessage toolResult = ChatMessage.tool("call_1", "文件内容");

        List<ChatMessage> history = List.of(
                ChatMessage.system("你是助手"),
                ChatMessage.user("读一下 README"),
                assistantWithThought,
                toolResult);

        // 1. 验证会话 JSON 存盘与反序列化往返（提前保障第 4 课 save_session / load_session）
        String serializedHistory = Json.stringify(history);
        JsonNode arrayNode = Json.parse(serializedHistory);
        assertThat(arrayNode.get(0).has("tool_calls")).isFalse();
        assertThat(arrayNode.get(2).path("reasoning_content").asString()).isEqualTo("先检查当前目录结构");
        assertThat(arrayNode.get(2).has("content")).isFalse();
        assertThat(arrayNode.get(3).path("tool_call_id").asString()).isEqualTo("call_1");

        List<ChatMessage> restored = Json.mapper().readValue(
                serializedHistory, new TypeReference<List<ChatMessage>>() {});
        assertThat(restored).isEqualTo(history);

        // 2. 验证摘要请求不传 tools 时，请求 JSON 不输出 "tools" 键
        ChatRequest summaryReq = ChatRequest.withoutTools("deepseek-flash", history);
        JsonNode reqNode = Json.parse(Json.stringify(summaryReq));
        assertThat(reqNode.has("tools")).isFalse();
    }

    @Test
    void httpClientSendsPayloadAndParsesReasoningAndToolCalls() throws IOException {
        AtomicReference<String> capturedAuth = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

            String mockReply = """
                    {
                      "choices": [{
                        "message": {
                          "role": "assistant",
                          "content": null,
                          "reasoning_content": "需要先写入 hello.py",
                          "tool_calls": [{
                            "id": "call_abc",
                            "type": "function",
                            "function": {
                              "name": "write_file",
                              "arguments": "{\\"path\\":\\"hello.py\\",\\"content\\":\\"print(1)\\"}"
                            }
                          }]
                        }
                      }],
                      "usage": {
                        "prompt_tokens": 128,
                        "completion_tokens": 42
                      }
                    }
                    """;
            byte[] bytes = mockReply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            OpenAiCompatibleClient client = new OpenAiCompatibleClient("test-key", "http://127.0.0.1:" + port + "/");

            ObjectNode toolSchema = Json.mapper().createObjectNode();
            toolSchema.put("type", "function");
            toolSchema.putObject("function").put("name", "write_file");

            ChatRequest request = ChatRequest.of(
                    "deepseek-flash",
                    List.of(ChatMessage.user("写个脚本")),
                    List.of(toolSchema));
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            PrintStream original = System.out;
            ChatResponse resp;
            try (PrintStream capture = new PrintStream(log, true, StandardCharsets.UTF_8)) {
                System.setOut(capture);
                resp = client.create(request);
            } finally {
                System.setOut(original);
            }

            assertThat(capturedAuth.get()).isEqualTo("Bearer test-key");
            assertThat(capturedBody.get()).isEqualTo(Json.stringify(request));
            assertThat(log.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"))
                    .doesNotContain("test-key")
                    .containsSubsequence(
                            ">>> 模型请求 ── 1 条消息 · 1 个工具\n{",
                            "  \"messages\": [\n    {\n      \"role\": \"user\"",
                            "  \"tools\": [\n    {",
                            "<<< 模型响应 ── HTTP 200\n{",
                            "  \"choices\": [\n    {",
                            "        \"tool_calls\": [\n          {",
                            "  \"usage\": {");
            JsonNode sentJson = Json.parse(capturedBody.get());
            assertThat(sentJson.path("model").asString()).isEqualTo("deepseek-flash");
            assertThat(sentJson.path("tools")).hasSize(1);

            assertThat(resp.promptTokens()).isEqualTo(128);
            assertThat(resp.completionTokens()).isEqualTo(42);
            assertThat(resp.message().reasoningContent()).isEqualTo("需要先写入 hello.py");
            assertThat(resp.message().hasToolCalls()).isTrue();
            assertThat(resp.message().toolCalls().get(0).name()).isEqualTo("write_file");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpClientThrowsClearMessageOnHttpError() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            byte[] bytes = "{\"error\":\"invalid api key\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            OpenAiCompatibleClient client = new OpenAiCompatibleClient("bad-key", "http://127.0.0.1:" + port);
            assertThatThrownBy(() -> client.create(ChatRequest.withoutTools("m", List.of(ChatMessage.user("hi")))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("HTTP 401")
                    .hasMessageContaining("invalid api key");
        } finally {
            server.stop(0);
        }
    }
}
