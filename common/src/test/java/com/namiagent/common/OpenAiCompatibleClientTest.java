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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.io.TempDir;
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

    @Test
    void inspectorDefaultsAndInvalidValues() {
        assertThat(InspectorSession.enabled("", false)).isFalse();
        assertThat(InspectorSession.enabled("", true)).isTrue();
        assertThat(InspectorSession.enabled(" TrUe ", false)).isTrue();
        assertThat(InspectorSession.enabled(" FALSE ", true)).isFalse();
        assertThat(InspectorSession.enabled("typo", true)).isFalse();
    }

    @Test
    void factoryHonorsEnvironmentAndReusesOnePanel(@TempDir Path dir) throws Exception {
        HttpServer model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new java.util.concurrent.ConcurrentLinkedQueue<JsonNode>();
        model.createContext("/chat/completions", exchange -> {
            try (exchange) {
                requests.add(Json.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                byte[] reply = """
                        {"choices":[{"message":{"role":"assistant","content":"仅由调用方显示"}}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        model.start();
        try {
            int port = model.getAddress().getPort();
            String config = "API_KEY=test-only-local-key\nBASE_URL=http://127.0.0.1:" + port + "\n";
            Files.writeString(dir.resolve(".env"), config);
            assertThat(probe(dir, "", "", "shared")).contains(">>> 模型请求", "<<< 模型响应")
                    .doesNotContain("实时面板");
            assertThat(requests.remove().has("stream")).isFalse();
            assertThat(probe(dir, "", "", "terminal")).containsOnlyOnce("实时面板 http://127.0.0.1:");
            Files.writeString(dir.resolve(".env"), config + "NAMI_INSPECTOR=true\n");
            assertThat(probe(dir, "", "", "shared")).containsOnlyOnce("实时面板 http://127.0.0.1:")
                    .containsOnlyOnce("仅由调用方显示").doesNotContain(">>>", "<<<");
            assertThat(requests.remove().path("stream").asBoolean()).isTrue();
            assertThat(probe(dir, " false ", "bad", "terminal")).doesNotContain("实时面板", "NAMI_INSPECTOR_PORT");
            assertThat(probe(dir, "FALSE", "bad", "shared")).contains(">>> 模型请求")
                    .doesNotContain("实时面板", "NAMI_INSPECTOR_PORT");
            assertThat(requests.remove().has("stream")).isFalse();
            for (String invalid : List.of("0", "65536", "abc", String.valueOf(port))) {
                String output = probe(dir, "true", invalid, "shared");
                assertThat(output).containsOnlyOnce("继续使用终端").containsOnlyOnce("仅由调用方显示")
                        .doesNotContain("实时面板 http", ">>>", "<<<");
                assertThat(requests.remove().path("stream").asBoolean()).isTrue();
            }
            assertThat(requests).isEmpty();
        } finally {
            model.stop(0);
        }
    }

    @Test
    void onlyCourseEntrancesOfferInputAndOnlyAfterStartup(@TempDir Path dir) throws Exception {
        Path config = dir.resolve(".env");
        Files.writeString(config, "API_KEY=local-test-key\n");
        assertThat(probe(dir, "", "", "1")).contains("input=false").doesNotContain("实时面板");
        assertThat(probe(dir, "", "", "2")).contains("input=true").containsOnlyOnce("实时面板 http");
        assertThat(probe(dir, "", "", "11")).contains("input=false").doesNotContain("实时面板");
        Files.writeString(config, "API_KEY=local-test-key\nNAMI_INSPECTOR=true\n");
        assertThat(probe(dir, "", "", "11")).contains("input=true").containsOnlyOnce("实时面板 http");
        assertThat(probe(dir, "false", "", "2")).contains("input=false").doesNotContain("实时面板");
        assertThat(probe(dir, "true", "70000", "2")).contains("input=false")
                .containsOnlyOnce("继续使用终端").doesNotContain("实时面板 http");
        assertThat(probe(dir, "true", "", "missing")).contains("input=false")
                .containsOnlyOnce("继续使用终端").doesNotContain("实时面板 http");
        assertThat(probe(dir, "true", "", "observer")).contains("input=false").containsOnlyOnce("实时面板 http");
    }

    // 用独立 JVM 从临时工作目录向上查找 .env，不改测试进程或仓库内的配置。
    private static String probe(Path dir, String flag, String port, String mode) throws Exception {
        Path cwd = Files.createDirectories(dir.resolve("work"));
        String classpath = System.getProperty("java.class.path");
        if (mode.equals("missing")) {
            // 单独复制编译产物，模拟发布时漏装 html，不能移走并发测试正在使用的资源。
            Path classes = Path.of(InspectorSession.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path copy = dir.resolve("no-html");
            try (var paths = Files.walk(classes)) {
                for (Path file : paths.filter(p -> p.toString().endsWith(".class")).toList()) {
                    Path to = copy.resolve(classes.relativize(file));
                    Files.createDirectories(to.getParent());
                    Files.copy(file, to);
                }
            }
            classpath = classpath.replace(classes.toString(), copy.toString());
        }
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, Probe.class.getName(), mode)
                .directory(cwd.toFile()).redirectErrorStream(true);
        var env = process.environment();
        for (String name : List.of("API_KEY", "BASE_URL", "TG_BOT_TOKEN")) env.remove(name);
        env.put("NAMI_INSPECTOR", flag);
        env.put("NAMI_INSPECTOR_PORT", port);
        var child = process.start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
            String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(child.exitValue()).as(output).isZero();
            return output;
        } finally {
            child.destroyForcibly();
        }
    }

    public static class Probe {
        public static void main(String[] args) throws InterruptedException {
            if (args[0].equals("observer")) {
                OpenAiCompatibleClient.fromEnv();
                System.out.println("input=" + (InspectorSession.shared().input() != null));
                return;
            }
            if (args[0].equals("missing") || args[0].matches("[0-9]+")) {
                int lesson = args[0].equals("missing") ? 2 : Integer.parseInt(args[0]);
                try (var panel = InspectorSession.forCourse(lesson)) {
                    panel.client();
                    OpenAiCompatibleClient.fromEnv();
                    System.out.println("input=" + (panel.input() != null));
                    if (panel.input() != null) {
                        var runner = Thread.startVirtualThread(() -> panel.interact(question -> "无需模型"));
                        runner.interrupt();
                        runner.join();
                    }
                    return;
                }
            }
            if (args[0].equals("terminal")) {
                try (var panel = InspectorSession.forTerminal()) {
                    return;
                }
            }
            new OpenAiCompatibleClient("explicit", null);
            OpenAiCompatibleClient.fromEnv();
            var client = OpenAiCompatibleClient.fromEnv();
            System.out.println(client.create(ChatRequest.withoutTools("m", List.of(ChatMessage.user("hi"))))
                    .message().content());
        }
    }
}
