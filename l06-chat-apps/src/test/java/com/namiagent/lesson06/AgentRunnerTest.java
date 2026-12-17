package com.namiagent.lesson06;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 第 6 课重构后的核心循环测试：第一个用例 1:1 移植自 lessons/lesson-06/tests/test_bot.py 的
 * test_run_loop_pairs_tool_messages；其余把第 4 课的会话持久化与 token 阈值用例
 * 适配到 Session / AgentRunner 的新架构上。
 */
class AgentRunnerTest {

    @TempDir
    Path tempDir;      // 工作区

    @TempDir
    Path sessionDir;

    private static final PermissionManager.AskHandler NO =
            (name, args) -> new PermissionManager.AskReply("n", "");

    private Session session(String name, boolean persist) throws IOException {
        return new Session(name, tempDir, sessionDir, NO, persist);
    }

    /** 一台“照剧本演”的假模型：按顺序吐出 script 里的回复，并记录收到的请求。 */
    private static LlmClient scripted(List<ChatMessage> script, List<ChatRequest> captured) {
        Deque<ChatMessage> deque = new ArrayDeque<>(script);
        return req -> {
            captured.add(req);
            return new ChatResponse(deque.removeFirst(), new Usage(120, 30));
        };
    }

    @Test
    void runLoopPairsToolMessages() throws IOException {
        Files.writeString(tempDir.resolve("a.txt"), "hello", StandardCharsets.UTF_8);
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient client = scripted(List.of(
                ChatMessage.assistant(null, null, List.of(
                        ToolCall.function("c1", "read_file", "{\"path\":\"a.txt\"}"))),
                ChatMessage.assistant("内容是 hello", null, null)), captured);

        Session s = session("t1", false);
        String reply = AgentRunner.run(s, "读 a.txt", client, "fake-model", msg -> {
        }, null);
        assertThat(reply).isEqualTo("内容是 hello");

        List<String> roles = s.messages().stream().map(ChatMessage::role).toList();
        assertThat(roles).containsExactly("system", "user", "assistant", "tool", "assistant");
        assertThat(s.messages().get(3).toolCallId()).isEqualTo("c1");
        assertThat(s.messages().get(3).content()).isEqualTo("hello");
        assertThat(com.namiagent.common.Json.stringify(s.messages())).contains("内容是 hello");   // 能序列化
    }

    @Test
    void sessionReloadsPersistedConversation() throws IOException {
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient client = scripted(List.of(ChatMessage.assistant("第一句回答", null, null)), captured);

        Session s = session("default", true);
        AgentRunner.run(s, "第一句", client, "fake-model", msg -> {
        }, null);
        s.save();
        assertThat(Files.exists(sessionDir.resolve("default.json"))).isTrue();

        // 新进程/新会话：同名 Session 装载落盘内容，system 每次现拼
        List<ChatRequest> secondRun = new ArrayList<>();
        LlmClient client2 = scripted(List.of(ChatMessage.assistant("第二句回答", null, null)), secondRun);
        Session s2 = new Session("default", tempDir, sessionDir, NO, true);
        assertThat(AgentRunner.run(s2, "第二句", client2, "fake-model", msg -> {
        }, null)).isEqualTo("第二句回答");
        assertThat(secondRun.get(0).messages().stream().map(ChatMessage::content))
                .contains("第一句", "第一句回答", "第二句");
        assertThat(s2.messages().get(0)).isEqualTo(ChatMessage.system(AgentRunner.BASE_SYSTEM));
    }

    @Test
    void softLimitClearsOldToolResultsBeforeCall() throws IOException {
        Session s = session("t", false);
        for (int i = 0; i < 5; i++) {
            s.messages().add(ChatMessage.user("任务 " + i));
            s.messages().add(ChatMessage.assistant(null, null, List.of(
                    ToolCall.function("c" + i, "read_file", "{\"path\": \"a\"}"))));
            s.messages().add(ChatMessage.tool("c" + i, "x".repeat(100)));
            s.messages().add(ChatMessage.assistant("完成 " + i, null, null));
        }
        s.setPromptTokens(17000);   // 上一轮已超软限：这一步先清理再请求

        List<ChatRequest> captured = new ArrayList<>();
        LlmClient client = scripted(List.of(ChatMessage.assistant("知道了", null, null)), captured);
        assertThat(AgentRunner.run(s, "新任务", client, "fake-model", msg -> {
        }, null)).isEqualTo("知道了");

        List<String> tools = captured.get(0).messages().stream()
                .filter(m -> "tool".equals(m.role())).map(ChatMessage::content).toList();
        assertThat(tools).containsExactly(
                Context.PLACEHOLDER, Context.PLACEHOLDER,
                "x".repeat(100), "x".repeat(100), "x".repeat(100));
        assertThat(s.promptTokens()).isEqualTo(120);
    }

    @Test
    void hardLimitCompactsOldTurnsIntoSummary() throws IOException {
        Session s = session("t", false);
        for (int i = 0; i < 4; i++) {
            s.messages().add(ChatMessage.user("任务 " + i));
            s.messages().add(ChatMessage.assistant(null, null, List.of(
                    ToolCall.function("c" + i, "read_file", "{\"path\": \"a\"}"))));
            s.messages().add(ChatMessage.tool("c" + i, "x".repeat(100)));
            s.messages().add(ChatMessage.assistant("完成 " + i, null, null));
        }
        s.setPromptTokens(25000);

        // 第一次调用是摘要请求的回复，第二次才是正式步骤的回复
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient client = scripted(List.of(
                ChatMessage.assistant("压缩后的摘要", null, null),
                ChatMessage.assistant("最终回答", null, null)), captured);
        assertThat(AgentRunner.run(s, "新任务", client, "fake-model", msg -> {
        }, null)).isEqualTo("最终回答");

        ChatRequest summaryReq = captured.get(0);
        assertThat(summaryReq.tools()).isNull();
        assertThat(summaryReq.messages().get(0)).isEqualTo(ChatMessage.system(Context.SUMMARY_PROMPT));

        List<ChatMessage> reorg = captured.get(1).messages();
        assertThat(reorg.get(1)).isEqualTo(ChatMessage.user("[以下是此前对话的摘要]\n压缩后的摘要"));
        assertThat(reorg.get(2)).isEqualTo(ChatMessage.assistant("好的，我已了解之前的进展，继续。"));
        assertThat(reorg.get(3)).isEqualTo(ChatMessage.user("任务 3"));
        assertThat(reorg.get(reorg.size() - 1)).isEqualTo(ChatMessage.user("新任务"));
        // messages 本体被原地替换（末尾再追加本次的最终回答）
        assertThat(s.messages().subList(0, reorg.size())).isEqualTo(reorg);
    }

    @Test
    void browserTurnSavesTheMainSessionOnlyAfterSuccess() throws IOException {
        Session s = session("default", true);
        var captured = new ArrayList<ChatRequest>();
        var client = scripted(List.of(ChatMessage.assistant("答复一"), ChatMessage.assistant("答复二")), captured);
        assertThat(AgentRunner.runBrowserTurn(s, "一", client)).isEqualTo("答复一");
        assertThatThrownBy(() -> AgentRunner.runBrowserTurn(s, "断流", request -> {
            throw new IllegalStateException("中断");
        })).hasMessage("中断");
        assertThat(AgentRunner.runBrowserTurn(s, "二", client)).isEqualTo("答复二");
        assertThat(captured.getLast().messages()).extracting(ChatMessage::content)
                .contains("一", "答复一", "二").doesNotContain("断流");
        assertThat(session("default", true).messages()).isEqualTo(s.messages());
    }
}
