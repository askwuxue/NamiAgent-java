package com.namiagent.lesson02;

import static com.namiagent.lesson02.ToolsFlowTest.event;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.CourseRuntime;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import com.namiagent.interaction.LiveOutput;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

class ToolsAgentTest {

    @TempDir
    Path tempDir;

    @Test
    void defaultRegistryUsesManagedWorkspaceForFilesAndCommands() throws Exception {
        for (String name : List.of("first", "second")) {
            Path workspace = Files.createDirectory(tempDir.resolve(name));
            Files.writeString(workspace.resolve("same.txt"), name);
            try (var runtime = new CourseRuntime(2, workspace, tempDir, Map.of(), () -> {})) {
                runtime.call(() -> {
                    var tools = new ToolRegistry();
                    BuiltinTools.registerAll(tools);
                    assertThat(tools.execute("read_file", Json.mapper().createObjectNode().put("path", "same.txt")))
                            .isEqualTo(name);
                    assertThat(tools.execute("run_shell", Json.mapper().createObjectNode().put("command", "cat same.txt")))
                            .isEqualTo("[exit 0]\n" + name);
                    return null;
                });
            }
        }
    }

    @Test
    void browserRoundPreservesMultilineInputAndPairedToolsAcrossAnInterruptedStream() {
        List<ObjectNode> trace = new ArrayList<>();
        var output = LiveOutput.browser(trace::add);
        var registry = new ToolRegistry();
        registry.register("test", "测试", ToolRegistry.stringParams(), args -> "已执行");
        var history = Agent.newSession();
        LlmClient model = request -> {
            output.onModelEvent(event("request").put("requestId", request.messages().size()));
            if (request.messages().size() == 2) {
                assertThat(request.messages().getLast().content()).isEqualTo("第一行\n第二行");
                return new ChatResponse(ChatMessage.assistant(null, null,
                        List.of(ToolCall.function("one", "test", "{}"))), null);
            }
            if (request.messages().getLast().role().equals("tool")) {
                output.onModelEvent(event("error").put("text", "断流"));
                throw new IllegalStateException("断流");
            }
            assertThat(request.messages().get(3)).isEqualTo(ChatMessage.tool("one", "已执行"));
            return new ChatResponse(ChatMessage.assistant("已恢复"), null);
        };
        assertThatThrownBy(() -> Agent.runTurn("第一行\n第二行", history, model, "test", registry, output))
                .hasMessage("断流");
        assertThat(Agent.runTurn("exit", history, model, "test", registry, output)).isEqualTo("已恢复");
        assertThat(trace).extracting(e -> e.path("type").asString()).containsExactly(
                "turn_start", "request", "tool_start", "tool_result", "request", "error",
                "turn_start", "request", "done");
        assertThat(trace.get(3).path("result").asString()).isEqualTo("已执行");
        assertThat(trace.getLast().path("turn").asInt()).isEqualTo(2);
    }

    @Test
    void multipleToolResultsStayOnTheOriginalRequestAndAreNotRepeated() throws IOException {
        List<ObjectNode> trace = new ArrayList<>();
        var out = new PrintStream(new ByteArrayOutputStream());
        LiveOutput output = new LiveOutput(out, false, trace::add);
        ToolRegistry registry = new ToolRegistry();
        registry.register("ok", "成功", ToolRegistry.stringParams(), args -> "结果");
        LlmClient model = request -> {
            boolean first = request.messages().size() == 2;
            long id = first ? 41 : 42;
            output.onModelEvent(event("request").put("requestId", id));
            ChatMessage message = first
                    ? ChatMessage.assistant(null, null, List.of(
                            ToolCall.function("a", "missing", "{}"), ToolCall.function("b", "ok", "{}")))
                    : ChatMessage.assistant("完成");
            output.onModelEvent(event("response").put("requestId", id));
            return new ChatResponse(message, null);
        };
        Agent.runRepl(new BufferedReader(new StringReader("测试\nexit\n")), out, model, "test", registry, output);
        var tools = trace.stream().filter(e -> e.path("type").asString().startsWith("tool_")).toList();
        assertThat(tools).extracting(e -> e.path("id").asString()).containsExactly("a", "a", "b", "b");
        assertThat(tools).allMatch(e -> e.path("requestId").asLong() == 41);
        assertThat(tools.get(1).path("result").asString()).startsWith("Error:");
        assertThat(tools.get(3).path("result").asString()).isEqualTo("结果");
        assertThat(trace.getLast().path("requestId").asLong()).isEqualTo(42);
    }

    @Test
    void registryPreservesOrderCatchesErrorsAndTruncatesLongOutput() {
        ToolRegistry registry = new ToolRegistry();
        registry.register("first", "第一个工具", ToolRegistry.stringParams("a", "参数A"), args -> "ok:" + args.path("a").asString(""));
        registry.register("boom", "会抛异常的工具", ToolRegistry.stringParams(), args -> {
            throw new IOException("磁盘不可读");
        });
        registry.register("huge", "超长输出工具", ToolRegistry.stringParams(), args -> "x".repeat(9500));

        List<ObjectNode> schemas = registry.getSchemas();
        assertThat(schemas).hasSize(3);
        assertThat(schemas.stream().map(s -> s.path("function").path("name").asString()).toList())
                .containsExactly("first", "boom", "huge");

        // 1. 未知工具不抛异常，提示可用工具清单
        String unknown = registry.execute("non_existent", Json.parseObject("{}"));
        assertThat(unknown).isEqualTo("Error: 不存在工具 'non_existent'，可用工具：first, boom, huge");

        // 2. 工具内部抛异常统一转为 Error 字符串
        String failed = registry.execute("boom", Json.parseObject("{}"));
        assertThat(failed).isEqualTo("Error: IOException: 磁盘不可读");

        // 3. 超出 8000 字符自动截断并注明原始总长度
        String truncated = registry.execute("huge", Json.parseObject("{}"));
        assertThat(truncated)
                .startsWith("x".repeat(100))
                .endsWith("\n...（已截断，共 9500 字符）");
        assertThat(truncated.indexOf("\n...（已截断")).isEqualTo(ToolRegistry.MAX_OUTPUT);
    }

    @Test
    void builtinFileAndShellToolsWorkInsideWorkspace() {
        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, tempDir);

        assertThat(registry.getToolNames())
                .containsExactly("list_dir", "read_file", "write_file", "run_shell", "fetch_url");

        // 1. 空目录提示
        assertThat(registry.execute("list_dir", Json.parseObject("{\"path\":\".\"}"))).isEqualTo("(空目录)");

        // 2. 自动创建父目录写入并读回
        String writeRes = registry.execute(
                "write_file",
                Json.parseObject("{\"path\":\"sub/hello.txt\",\"content\":\"你好 Nami\"}"));
        assertThat(writeRes).isEqualTo("已写入 sub/hello.txt（7 字符）");
        assertThat(Files.exists(tempDir.resolve("sub/hello.txt"))).isTrue();

        String readRes = registry.execute("read_file", Json.parseObject("{\"path\":\"sub/hello.txt\"}"));
        assertThat(readRes).isEqualTo("你好 Nami");

        // 3. list_dir 区分目录（末尾带 /）与普通文件并按字典序排列
        registry.execute("write_file", Json.parseObject("{\"path\":\"alpha.txt\",\"content\":\"a\"}"));
        String listRes = registry.execute("list_dir", Json.parseObject("{}"));
        assertThat(listRes).isEqualTo("alpha.txt\nsub/");

        // 4. 读取不存在文件返回 Error 文本而非崩溃
        String missingRes = registry.execute("read_file", Json.parseObject("{\"path\":\"missing.txt\"}"));
        assertThat(missingRes).startsWith("Error: NoSuchFileException:");

        // 5. run_shell 返回退出码 + stdout + stderr，且工作目录为 workspace
        String shellOk = registry.execute("run_shell", Json.parseObject("{\"command\":\"cat alpha.txt\"}"));
        assertThat(shellOk).isEqualTo("[exit 0]\na");

        String shellErr = registry.execute("run_shell", Json.parseObject("{\"command\":\"echo oops >&2; exit 2\"}"));
        assertThat(shellErr).isEqualTo("[exit 2]\noops\n");
    }

    @Test
    void runShellTimeoutIsConvertedToErrorString() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(
                "fast_timeout_shell",
                "1秒超时测试",
                ToolRegistry.stringParams("command", "cmd"),
                args -> BuiltinTools.runShell(tempDir, args, 1));

        String res = registry.execute("fast_timeout_shell", Json.parseObject("{\"command\":\"sleep 5\"}"));
        assertThat(res).startsWith("Error: TimeoutException:");
    }

    @Test
    void fetchUrlSendsUserAgentAndHandlesErrors() throws IOException {
        AtomicReference<String> capturedUa = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hello", exchange -> {
            capturedUa.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            byte[] body = "来自本地网页的内容".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.createContext("/missing", exchange -> {
            byte[] body = "not found".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(404, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            ToolRegistry registry = new ToolRegistry();
            BuiltinTools.registerAll(registry, tempDir);

            String ok = registry.execute(
                    "fetch_url",
                    Json.parseObject("{\"url\":\"http://127.0.0.1:" + port + "/hello\"}"));
            assertThat(ok).isEqualTo("来自本地网页的内容");
            assertThat(capturedUa.get()).isEqualTo("nami-agent");

            String http404 = registry.execute(
                    "fetch_url",
                    Json.parseObject("{\"url\":\"http://127.0.0.1:" + port + "/missing\"}"));
            assertThat(http404).startsWith("Error: IOException: HTTP Error 404");

            String badScheme = registry.execute(
                    "fetch_url",
                    Json.parseObject("{\"url\":\"file:///etc/hosts\"}"));
            assertThat(badScheme).startsWith("Error: IllegalArgumentException:");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void agentSelfHealsFromBadJsonAndMissingFileAndSharesHistoryAcrossReplTurns() throws IOException {
        Files.writeString(tempDir.resolve("real-notes.txt"), "核心结论：工具报错即上下文", StandardCharsets.UTF_8);

        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, tempDir);

        List<ChatRequest> capturedRequests = new ArrayList<>();
        Deque<ChatMessage> script = new ArrayDeque<>();

        // 第一轮对话：第 1 步传坏 JSON + 读错文件名 -> 第 2 步收到报错后调用 list_dir 和 read_file -> 第 3 步汇总
        script.add(ChatMessage.assistant(
                null,
                "先尝试读取 notes.txt",
                List.of(
                        ToolCall.function("c1", "read_file", "{bad json"),
                        ToolCall.function("c2", "read_file", "{\"path\":\"notes.txt\"}"))));
        script.add(ChatMessage.assistant(
                null,
                "看到报错了，先列目录确认真名",
                List.of(ToolCall.function("c3", "list_dir", "{\"path\":\".\"}"))));
        script.add(ChatMessage.assistant(
                null,
                "找到 real-notes.txt，现在读取",
                List.of(ToolCall.function("c4", "read_file", "{\"path\":\"real-notes.txt\"}"))));
        script.add(ChatMessage.assistant("找到了 real-notes.txt，内容是：核心结论：工具报错即上下文", "总结完毕", null));

        // 第二轮 REPL 追问：验证共用同一份 messages 上下文
        script.add(ChatMessage.assistant("刚才读到的文件名是 real-notes.txt。"));

        LlmClient fakeClient = req -> {
            capturedRequests.add(req);
            return new ChatResponse(script.removeFirst(), new Usage(120, 30));
        };

        String userInputs = "帮我读一下笔记\n刚才读的文件叫什么？\nexit\n";
        ByteArrayOutputStream replOutBytes = new ByteArrayOutputStream();
        Agent.runRepl(
                new BufferedReader(new StringReader(userInputs)),
                new PrintStream(replOutBytes, true, StandardCharsets.UTF_8),
                fakeClient,
                "fake-model",
                registry);

        String replOutput = replOutBytes.toString(StandardCharsets.UTF_8);
        assertThat(replOutput)
                .contains("你> ")
                .contains("核心结论：工具报错即上下文")
                .contains("刚才读到的文件名是 real-notes.txt。");

        // 验证坏 JSON 和文件不存在都被包装成 tool 消息喂回，且保留了 reasoning_content
        List<ChatMessage> secondStepMsgs = capturedRequests.get(1).messages();
        assertThat(secondStepMsgs.get(2).reasoningContent()).isEqualTo("先尝试读取 notes.txt");
        assertThat(secondStepMsgs.get(3).content()).isEqualTo("Error: 参数不是合法的 JSON");
        assertThat(secondStepMsgs.get(4).content()).startsWith("Error: NoSuchFileException:");

        // 验证第二轮追问的请求里完整保留了第一轮对话历史
        List<ChatMessage> secondTurnReqMsgs = capturedRequests.get(4).messages();
        assertThat(secondTurnReqMsgs.get(1).content()).isEqualTo("帮我读一下笔记");
        assertThat(secondTurnReqMsgs.get(secondTurnReqMsgs.size() - 1).content()).isEqualTo("刚才读的文件叫什么？");
    }
}
