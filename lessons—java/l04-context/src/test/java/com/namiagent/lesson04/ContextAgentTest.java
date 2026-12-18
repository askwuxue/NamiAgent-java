package com.namiagent.lesson04;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 第 4 课 Agent 的集成级测试（FakeLlmClient，不打真实网络）：
 * 会话持久化跨进程续接、按真实 token 数触发清理 / 压缩、第 1 层截断走真实链路，
 * 以及第 3 课已有行为（权限记忆、拒绝回传）的回归。
 */
class ContextAgentTest {

    @TempDir
    Path tempDir;      // 工作区

    @TempDir
    Path sessionDir;   // STATE_DIR/sessions

    private static void appendFakeTurn(List<ChatMessage> messages, int i) {
        messages.add(ChatMessage.user("任务 " + i));
        messages.add(ChatMessage.assistant(null, null, List.of(
                ToolCall.function("c" + i, "read_file", "{\"path\": \"a\"}"))));
        messages.add(ChatMessage.tool("c" + i, "x".repeat(100)));
        messages.add(ChatMessage.assistant("完成 " + i));
    }

    /** 每条 tool 消息，前面必须有声明了该 tool_call_id 的 assistant 消息。 */
    private static void checkPairing(List<ChatMessage> messages) {
        List<String> declared = new ArrayList<>();
        for (ChatMessage m : messages) {
            if ("assistant".equals(m.role()) && m.toolCalls() != null) {
                for (ToolCall c : m.toolCalls()) {
                    declared.add(c.id());
                }
            }
            if ("tool".equals(m.role())) {
                assertThat(declared).as("孤立的 tool 消息: %s", m.toolCallId()).contains(m.toolCallId());
            }
        }
    }

    /** 一台“照剧本演”的假模型：按顺序吐出 script 里的回复，并把收到的请求全部记录下来。 */
    private LlmClient scriptedClient(List<ChatMessage> script, List<ChatRequest> captured) {
        Deque<ChatMessage> deque = new ArrayDeque<>(script);
        return req -> {
            captured.add(req);
            return new ChatResponse(deque.removeFirst(), new Usage(120, 30));
        };
    }

    private ToolRegistry registry() {
        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, tempDir);
        return registry;
    }

    private PermissionManager autoAllow() {
        return new PermissionManager(tempDir, (name, toolArgs) -> new PermissionManager.AskReply("y", ""));
    }

    private void runRepl(LlmClient client, String input) throws IOException {
        Agent.runRepl(
                new BufferedReader(new StringReader(input)),
                new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8),
                client, "fake-model", registry(), autoAllow(), sessionDir);
    }

    // ---------- 会话持久化 ----------

    @Test
    void replSavesSessionAndReloadsItNextRun() throws IOException {
        // 第一次运行：一轮对话后退出（captured 列表由闭包写入，调用方自己持有）
        List<ChatRequest> firstRun = new ArrayList<>();
        runRepl(
                scriptedClient(List.of(ChatMessage.assistant("第一句回答", null, null)), firstRun),
                "第一句\n");
        assertThat(firstRun.get(0).messages()).hasSize(2);   // 新会话：只有 system + user

        // 每轮结束自动落盘
        assertThat(Files.readString(sessionDir.resolve("default.json"), StandardCharsets.UTF_8))
                .contains("第一句", "第一句回答");

        // 第二次运行：先装载旧会话再继续，发给模型的第一条请求带着上一轮的完整历史
        List<ChatRequest> secondRun = new ArrayList<>();
        runRepl(
                scriptedClient(List.of(ChatMessage.assistant("第二句回答", null, null)), secondRun),
                "第二句\n");
        assertThat(secondRun.get(0).messages().stream().map(ChatMessage::content))
                .contains("第一句", "第一句回答", "第二句");

        // 会话文件里两轮都在，开头仍是 system
        List<ChatMessage> saved = Context.loadSession(sessionDir, "default").orElseThrow();
        assertThat(saved.get(0)).isEqualTo(ChatMessage.system(Agent.SYSTEM));
        assertThat(saved.stream().map(ChatMessage::content))
                .contains("第一句", "第一句回答", "第二句", "第二句回答");
    }

    // ---------- 三层治理走真实链路 ----------

    @Test
    void softLimitClearsOldToolResultsBeforeNextCall() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system("s"));
        for (int i = 0; i < 5; i++) {
            appendFakeTurn(messages, i);
        }

        List<ChatRequest> captured = new ArrayList<>();
        LlmClient fakeClient = scriptedClient(
                List.of(ChatMessage.assistant("知道了", null, null)), captured);

        Agent.TokenUsage usage = new Agent.TokenUsage();
        usage.setPromptTokens(17000);   // 上一轮已超软限（16000）：这一步先清理再请求

        String answer = Agent.run("新任务", messages, fakeClient, "fake-model", registry(), autoAllow(), usage);

        assertThat(answer).isEqualTo("知道了");
        assertThat(usage.promptTokens()).isEqualTo(120);   // 已把本次响应的真实 token 数记回来

        // 发给模型的请求里：5 条 tool 消息中较早的 2 条（5 - 保留 3）已替换为占位符，其余原样
        List<ChatMessage> requested = captured.get(0).messages();
        assertThat(requested.stream().filter(m -> "tool".equals(m.role())).map(ChatMessage::content))
                .containsExactly(
                        Context.PLACEHOLDER, Context.PLACEHOLDER,
                        "x".repeat(100), "x".repeat(100), "x".repeat(100));
        checkPairing(requested);
        // user 消息本体不受影响，新任务已追加
        assertThat(requested.get(requested.size() - 1)).isEqualTo(ChatMessage.user("新任务"));
        // messages 本体也被原地清理（保存会话时存的就是清理后的版本）
        assertThat(messages.stream().filter(m -> "tool".equals(m.role())).map(ChatMessage::content))
                .containsExactly(
                        Context.PLACEHOLDER, Context.PLACEHOLDER,
                        "x".repeat(100), "x".repeat(100), "x".repeat(100));
    }

    @Test
    void hardLimitCompactsOldTurnsIntoSummary() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system("系统提示"));
        for (int i = 0; i < 4; i++) {
            appendFakeTurn(messages, i);
        }

        // 第一次调用是摘要请求的回复，第二次才是正式步骤的回复
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient fakeClient = scriptedClient(List.of(
                ChatMessage.assistant("压缩后的摘要", null, null),
                ChatMessage.assistant("最终回答", null, null)), captured);

        Agent.TokenUsage usage = new Agent.TokenUsage();
        usage.setPromptTokens(25000);   // 上一轮已超硬限（24000）：先压缩再请求

        String answer = Agent.run("新任务", messages, fakeClient, "fake-model", registry(), autoAllow(), usage);

        assertThat(answer).isEqualTo("最终回答");

        // 第一次调用是摘要请求：不带 tools，system 是 SUMMARY_PROMPT
        ChatRequest summaryReq = captured.get(0);
        assertThat(summaryReq.tools()).isNull();
        assertThat(summaryReq.messages().get(0)).isEqualTo(ChatMessage.system(Context.SUMMARY_PROMPT));
        assertThat(summaryReq.messages().get(1).content()).startsWith("[user] 任务 0");

        // 第二次调用（带 tools）收到重组后的消息：
        // system + 摘要 user + 助手确认 + 最近两轮（第 3 轮起）+ 新任务
        ChatRequest stepReq = captured.get(1);
        assertThat(stepReq.tools()).isNotEmpty();
        List<ChatMessage> reorg = stepReq.messages();
        assertThat(reorg.get(0)).isEqualTo(ChatMessage.system("系统提示"));
        assertThat(reorg.get(1)).isEqualTo(ChatMessage.user("[以下是此前对话的摘要]\n压缩后的摘要"));
        assertThat(reorg.get(2)).isEqualTo(ChatMessage.assistant("好的，我已了解之前的进展，继续。"));
        assertThat(reorg.get(3)).isEqualTo(ChatMessage.user("任务 3"));
        assertThat(reorg.get(reorg.size() - 1)).isEqualTo(ChatMessage.user("新任务"));
        // 只在 user 边界切：保留段里的 tool_call 配对完整
        checkPairing(reorg);
        // messages 本体已被原地替换为压缩后的版本（末尾再追加本次的最终回答）
        assertThat(messages.size()).isEqualTo(reorg.size() + 1);
        assertThat(messages.subList(0, reorg.size())).isEqualTo(reorg);
        assertThat(messages.get(messages.size() - 1)).isEqualTo(ChatMessage.assistant("最终回答", null, null));
    }

    @Test
    void replTruncatesToolResultsAndKeepsPermissionMemory() throws IOException {
        Files.writeString(tempDir.resolve("notes.txt"), "笔记内容", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("big.txt"), "x".repeat(6000), StandardCharsets.UTF_8);

        List<String> asked = new ArrayList<>();
        PermissionManager perms = new PermissionManager(tempDir, (name, toolArgs) -> {
            asked.add(name);
            // write_file 第一次就回答 a；其它工具一律拒绝并说明原因
            return name.equals("write_file")
                    ? new PermissionManager.AskReply("a", "")
                    : new PermissionManager.AskReply("n", "非交互测试");
        });

        ToolRegistry registry = registry();

        List<ChatRequest> captured = new ArrayList<>();
        Deque<ChatMessage> script = new ArrayDeque<>();
        // 第一轮：写文件、读大文件（结果要被截断）、跑被拒的命令、读坏 JSON 参数
        script.add(ChatMessage.assistant(null, "干活", List.of(
                ToolCall.function("c1", "write_file", "{\"path\":\"a.txt\",\"content\":\"A\"}"),
                ToolCall.function("c2", "read_file", "{\"path\":\"big.txt\"}"),
                ToolCall.function("c3", "run_shell", "{\"command\":\"ls\"}"),
                ToolCall.function("c4", "read_file", "{bad json"))));
        script.add(ChatMessage.assistant("第一轮完成", "汇报", null));
        // 第二轮：write_file 已被记住不再问；run_shell 每次都问
        script.add(ChatMessage.assistant(null, "再写一个", List.of(
                ToolCall.function("c5", "write_file", "{\"path\":\"b.txt\",\"content\":\"B\"}"),
                ToolCall.function("c6", "run_shell", "{\"command\":\"ls\"}"))));
        script.add(ChatMessage.assistant("第二轮完成", "汇报", null));

        Agent.runRepl(
                new BufferedReader(new StringReader("第一轮任务\n第二轮追问\n")),
                new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8),
                req -> {
                    captured.add(req);
                    return new ChatResponse(script.removeFirst(), new Usage(120, 30));
                },
                "fake-model", registry, perms, sessionDir);

        // write_file 只问了一次（回答 a 后整个会话记住）；run_shell 每次都问
        assertThat(asked).containsExactly("write_file", "run_shell", "run_shell");
        assertThat(Files.readString(tempDir.resolve("b.txt"), StandardCharsets.UTF_8)).isEqualTo("B");

        // 第二步请求（下标 1）里的 4 条 tool 消息：截断的、拒绝的、坏 JSON 的都在
        List<ChatMessage> step2 = captured.get(1).messages();
        assertThat(step2.get(3).content()).isEqualTo("已写入 a.txt（1 字符）");
        assertThat(step2.get(4).content())          // 第 1 层截断：6000 → 头 2000 + 说明 + 尾 2000
                .isEqualTo("x".repeat(2000)
                        + "\n...[中间省略 2000 字符]...\n"
                        + "x".repeat(2000));
        assertThat(step2.get(5).content())
                .startsWith("[权限拒绝] 用户拒绝了这次操作。原因：非交互测试。");
        assertThat(step2.get(6).content()).isEqualTo("Error: 参数不是合法的 JSON");

        // 落盘的会话里，截断后的工具结果同样只有 4000 出头的字符
        List<ChatMessage> saved = Context.loadSession(sessionDir, "default").orElseThrow();
        assertThat(saved.stream()
                .filter(m -> "tool".equals(m.role()) && "c2".equals(m.toolCallId()))
                .findFirst().orElseThrow().content())
                .startsWith("x".repeat(2000))
                .endsWith("x".repeat(2000));
    }

    // ---------- 第 3 课行为的回归（handleCall 未变） ----------

    @Test
    void handleCallRefusesEscapingPathBeforeExecuting() {
        ToolRegistry registry = registry();
        // 即使使用者愿意放行（一律回答 y），硬规则仍然拦下
        PermissionManager perms = autoAllow();

        String denied = Agent.handleCall(
                ToolCall.function("c1", "write_file", "{\"path\":\"../../evil.txt\",\"content\":\"x\"}"), perms, registry);
        assertThat(denied).isEqualTo("[权限拒绝] 路径 '../../evil.txt' 在工作区 " + perms.workspace() + " 之外，禁止访问。");

        String allowed = Agent.handleCall(
                ToolCall.function("c2", "read_file", "{\"path\":\"../no-such-file.txt\"}"), perms, registry);
        assertThat(allowed).startsWith("[权限拒绝] 路径 '../no-such-file.txt'");

        assertThat(Agent.handleCall(ToolCall.function("c3", "list_dir", "{bad"), perms, registry))
                .isEqualTo("Error: 参数不是合法的 JSON");
    }

    /** REPL 内跨轮共享 usage：第一轮记下的真实 token 数会影响第二轮的清理决策。 */
    @Test
    void usageCarriesOverTurnsWithinOneRepl() throws IOException {
        // 剧本：第一轮回复带 17000 prompt_tokens；第二轮开始前应触发清理（此处历史里没有 tool 消息，清理是无害空操作）
        List<ChatRequest> captured = new ArrayList<>();
        List<ChatMessage> script = List.of(
                ChatMessage.assistant("第一轮回答", null, null),
                ChatMessage.assistant("第二轮回答", null, null));
        Deque<ChatMessage> deque = new ArrayDeque<>(script);
        LlmClient fakeClient = req -> {
            captured.add(req);
            return new ChatResponse(deque.removeFirst(), new Usage(17000, 30));
        };

        Agent.runRepl(
                new BufferedReader(new StringReader("第一问\n第二问\n")),
                new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8),
                fakeClient, "fake-model", registry(), autoAllow(), sessionDir);

        // 两轮都正常回答，且第二轮的请求确实带着第一轮的历史
        assertThat(captured.get(1).messages().stream().map(ChatMessage::content))
                .contains("第一问", "第一轮回答", "第二问");
        // 软限不删 user / assistant 消息，只是清理 tool 结果
        assertThat(captured.get(1).messages()).hasSize(4);
    }

    @Test
    void browserFailureAfterCompactionRestoresSafeHistoryWithoutRepeatingTools() throws IOException {
        List<ChatMessage> messages = Agent.newSession();
        for (int i = 0; i < 4; i++) appendFakeTurn(messages, i);
        var before = List.copyOf(messages);
        var usage = new Agent.TokenUsage();
        usage.setPromptTokens(25000);
        var permissions = autoAllow();
        var tools = registry();
        var captured = new ArrayList<ChatRequest>();
        var replies = new ArrayDeque<ChatMessage>();
        LlmClient client = request -> {
            captured.add(request);
            if (request.tools() == null) {
                return new ChatResponse(ChatMessage.assistant("摘要"), new Usage(120, 30));
            }
            if (replies.isEmpty()) throw new IllegalStateException("断流");
            return new ChatResponse(replies.removeFirst(), new Usage(120, 30));
        };

        // 压缩成功但第一步就断流，连摘要也一并撤回。
        assertThatThrownBy(() -> Agent.runBrowserTurn("未完成", messages, client, tools, permissions,
                usage, sessionDir)).hasMessage("断流");
        assertThat(captured.get(1).messages().get(1).content()).contains("摘要");
        assertThat(messages).isEqualTo(before);
        assertThat(usage.promptTokens()).isEqualTo(25000);

        // 本次压缩后写入成功，第二步才断流。已完成的一对调用和结果必须保留。
        replies.add(ChatMessage.assistant(null, null, List.of(ToolCall.function("done", "write_file",
                "{\"path\":\"ok.txt\",\"content\":\"已执行\"}"))));
        assertThatThrownBy(() -> Agent.runBrowserTurn("写入", messages, client, tools, permissions,
                usage, sessionDir)).hasMessage("断流");
        assertThat(messages.getLast().toolCallId()).isEqualTo("done");
        assertThat(messages.get(1).content()).contains("摘要");
        assertThat(Files.readString(tempDir.resolve("ok.txt"))).isEqualTo("已执行");
        Files.writeString(tempDir.resolve("ok.txt"), "之后手工修改");

        replies.add(ChatMessage.assistant("只继续对话"));
        assertThat(Agent.runBrowserTurn("追问", messages, client, tools, permissions, usage, sessionDir))
                .isEqualTo("只继续对话");
        assertThat(Files.readString(tempDir.resolve("ok.txt"))).isEqualTo("之后手工修改");
        assertThat(captured).hasSize(6);
        var sent = captured.getLast().messages();
        checkPairing(sent);
        assertThat(sent).extracting(ChatMessage::content).doesNotContain("未完成").contains("写入", "追问");
        assertThat(Context.loadSession(sessionDir, "default").orElseThrow()).isEqualTo(messages);
    }
}
