package com.namiagent.lesson03;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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

class PermissionsAgentTest {

    @TempDir
    Path tempDir;

    @Test
    void replSharesPermissionMemoryAcrossTurnsAndDenialsGoBackToModel() throws IOException {
        Files.writeString(tempDir.resolve("notes.txt"), "笔记内容", StandardCharsets.UTF_8);

        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, tempDir);

        List<String> asked = new ArrayList<>();
        PermissionManager perms = new PermissionManager(tempDir, (name, args) -> {
            asked.add(name);
            // write_file 第一次就回答 a；其它工具一律拒绝并说明原因
            return name.equals("write_file")
                    ? new PermissionManager.AskReply("a", "")
                    : new PermissionManager.AskReply("n", "非交互测试");
        });

        List<ChatRequest> capturedRequests = new ArrayList<>();
        Deque<ChatMessage> script = new ArrayDeque<>();

        // 第一轮：写三个文件、跑两条命令、读两次文件（其中一次参数是坏 JSON）
        script.add(ChatMessage.assistant(null, "先写文件、跑命令、读文件", List.of(
                ToolCall.function("c1", "write_file", "{\"path\":\"a.txt\",\"content\":\"A\"}"),
                ToolCall.function("c2", "write_file", "{\"path\":\"b.txt\",\"content\":\"B\"}"),
                ToolCall.function("c3", "write_file", "{\"path\":\"c.txt\",\"content\":\"C\"}"),
                ToolCall.function("c4", "run_shell", "{\"command\":\"cat notes.txt\"}"),
                ToolCall.function("c5", "run_shell", "{\"command\":\"sudo ls\"}"),
                ToolCall.function("c6", "read_file", "{\"path\":\"notes.txt\"}"),
                ToolCall.function("c7", "read_file", "{bad json"))));
        script.add(ChatMessage.assistant("第一轮：文件已写好，命令被拒绝", "汇报", null));

        // 第二轮追问：write_file 仍被记住不再问，run_shell 每次都问
        script.add(ChatMessage.assistant(null, "再写一个文件并跑一条命令", List.of(
                ToolCall.function("c8", "write_file", "{\"path\":\"d.txt\",\"content\":\"D\"}"),
                ToolCall.function("c9", "run_shell", "{\"command\":\"ls\"}"))));
        script.add(ChatMessage.assistant("第二轮完成", "汇报", null));

        LlmClient fakeClient = req -> {
            capturedRequests.add(req);
            return new ChatResponse(script.removeFirst(), new Usage(120, 30));
        };

        ByteArrayOutputStream replOut = new ByteArrayOutputStream();
        Agent.runRepl(
                new BufferedReader(new StringReader("第一轮任务\n第二轮追问\nexit\n")),
                new PrintStream(replOut, true, StandardCharsets.UTF_8),
                fakeClient, "fake-model", registry, perms);

        // write_file 只问了一次（回答 a 后整个会话记住）；run_shell 每次都问；硬规则拦截和坏 JSON 根本不问
        assertThat(asked).containsExactly("write_file", "run_shell", "run_shell");
        assertThat(Files.readString(tempDir.resolve("d.txt"), StandardCharsets.UTF_8)).isEqualTo("D");

        // 第二步请求里带回了 7 条 tool 消息：允许的执行了，拒绝的带着原因回传给模型
        List<ChatMessage> toolMsgs = capturedRequests.get(1).messages().subList(3, 10);
        assertThat(toolMsgs.stream().map(ChatMessage::content)).containsExactly(
                "已写入 a.txt（1 字符）",
                "已写入 b.txt（1 字符）",
                "已写入 c.txt（1 字符）",
                "[权限拒绝] 用户拒绝了这次操作。原因：非交互测试。不要重试同一操作；请换一种方式，或向用户说明你想做什么、为什么。",
                "[权限拒绝] 命令命中危险模式，已被策略拦截：'sudo ls'",
                "笔记内容",
                "Error: 参数不是合法的 JSON");

        assertThat(replOut.toString(StandardCharsets.UTF_8))
                .contains("第一轮：文件已写好，命令被拒绝")
                .contains("第二轮完成");
    }

    @Test
    void handleCallRefusesEscapingPathBeforeExecuting() {
        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, tempDir);
        // 即使使用者愿意放行（一律回答 y），硬规则仍然拦下
        PermissionManager perms = new PermissionManager(tempDir, (name, args) -> new PermissionManager.AskReply("y", ""));

        String denied = Agent.handleCall(
                ToolCall.function("c1", "write_file", "{\"path\":\"../../evil.txt\",\"content\":\"x\"}"), perms, registry);
        assertThat(denied).isEqualTo("[权限拒绝] 路径 '../../evil.txt' 在工作区 " + perms.workspace() + " 之外，禁止访问。");

        String allowed = Agent.handleCall(
                ToolCall.function("c2", "read_file", "{\"path\":\"../no-such-file.txt\"}"), perms, registry);
        assertThat(allowed).startsWith("[权限拒绝] 路径 '../no-such-file.txt'");

        assertThat(Agent.handleCall(ToolCall.function("c3", "list_dir", "{bad"), perms, registry))
                .isEqualTo("Error: 参数不是合法的 JSON");
    }
}
