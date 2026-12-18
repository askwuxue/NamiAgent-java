package com.namiagent.lesson11;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 4 课 Context 的单元测试：前 4 个用例 1:1 移植自 lessons/lesson-11/tests/test_context.py，
 * 后面是规格补充的 renderForSummary 与 compact 摘要重组（FakeLlmClient，不打真实网络）。
 */
class ContextTest {

    @TempDir
    Path workspace;

    @TempDir
    Path sessionDir;

    // ---------- 移植自 lessons/lesson-11/tests/test_context.py ----------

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

    /** 一轮“假的”完整对话：user → assistant 发起工具调用 → tool 结果 → assistant 收尾。 */
    private static List<ChatMessage> fakeTurn(int i) {
        return List.of(
                ChatMessage.user("任务 " + i),
                ChatMessage.assistant(null, null, List.of(
                        ToolCall.function("c" + i, "read_file", "{\"path\": \"a\"}"))),
                ChatMessage.tool("c" + i, "x".repeat(100)),
                ChatMessage.assistant("完成 " + i));
    }

    private static List<ChatMessage> conversation(int turns) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(""));
        for (int i = 0; i < turns; i++) {
            messages.addAll(fakeTurn(i));
        }
        return messages;
    }

    private static List<String> toolContents(List<ChatMessage> messages) {
        return messages.stream()
                .filter(m -> "tool".equals(m.role()))
                .map(ChatMessage::content)
                .toList();
    }

    @Test
    void truncate() {
        String out = Context.truncateToolResult("x".repeat(10000));
        assertThat(out.length()).isLessThan(4200);
        assertThat(out).contains("省略");
        // 首尾各保留一半，中间用说明替换
        assertThat(out).isEqualTo("x".repeat(2000)
                + "\n...[中间省略 6000 字符]...\n"
                + "x".repeat(2000));
        assertThat(Context.truncateToolResult("short")).isEqualTo("short");
        // 恰好等于上限不动；只超 1 个字符也按规则截断
        assertThat(Context.truncateToolResult("x".repeat(4000))).isEqualTo("x".repeat(4000));
        assertThat(Context.truncateToolResult("x".repeat(4001), 4000))
                .isEqualTo("x".repeat(2000)
                        + "\n...[中间省略 1 字符]...\n"
                        + "x".repeat(2000));
    }

    @Test
    void clearOnlyChangesContent() {
        List<ChatMessage> msgs = conversation(5);
        int n = msgs.size();
        Context.clearOldToolResults(msgs, 1);
        assertThat(msgs.size()).isEqualTo(n);                   // 一条都没删
        assertThat(toolContents(msgs)).containsExactly(         // 只保留最近 1 条原文
                Context.PLACEHOLDER, Context.PLACEHOLDER, Context.PLACEHOLDER, Context.PLACEHOLDER,
                "x".repeat(100));
        checkPairing(msgs);                                      // tool_call_id 配对原样保留

        // 默认 keep=3；keep=0 时全部清理
        List<ChatMessage> byDefault = conversation(5);
        Context.clearOldToolResults(byDefault);
        assertThat(toolContents(byDefault)).containsExactly(
                Context.PLACEHOLDER, Context.PLACEHOLDER, "x".repeat(100), "x".repeat(100), "x".repeat(100));

        List<ChatMessage> clearAll = conversation(3);
        Context.clearOldToolResults(clearAll, 0);
        assertThat(toolContents(clearAll)).containsExactly(
                Context.PLACEHOLDER, Context.PLACEHOLDER, Context.PLACEHOLDER);
    }

    @Test
    void splitKeepsPairs() {
        List<ChatMessage> msgs = conversation(4);
        Optional<Context.CompactSplit> split = Context.splitForCompact(msgs, 2);
        assertThat(split).isPresent();
        Context.CompactSplit parts = split.get();
        assertThat(parts.recent().get(0)).isEqualTo(ChatMessage.user("任务 2"));
        // 只在 user 消息处切：旧段正好是去掉 system 的前两轮
        assertThat(parts.old()).containsExactlyElementsOf(msgs.subList(1, 9));

        List<ChatMessage> kept = new ArrayList<>();
        kept.add(msgs.get(0));
        kept.addAll(parts.recent());
        checkPairing(kept);
        assertThat(Context.splitForCompact(msgs.subList(0, 5), 2)).isEmpty();   // 只有一轮，不压缩
        // user 轮数恰好等于 keepTurns 时也不压缩
        assertThat(Context.splitForCompact(conversation(2), 2)).isEmpty();
        // 切出来的是独立拷贝而不是原列表的视图：调用方随后原地改写原列表（messages[:] = compact(...)）
        // 也不会让切分结果失效或被连带清空
        List<ChatMessage> source = conversation(4);
        Context.CompactSplit detached = Context.splitForCompact(source, 2).orElseThrow();
        source.clear();
        assertThat(detached.recent().get(0)).isEqualTo(ChatMessage.user("任务 2"));
        assertThat(detached.old()).hasSize(8);
    }

    @Test
    void sessionRoundtrip() throws IOException {
        List<ChatMessage> msgs = new ArrayList<>();
        msgs.add(ChatMessage.system("s"));
        msgs.add(ChatMessage.user("你好"));
        // 带工具调用与 reasoning_content 的消息也要无损往返
        msgs.add(ChatMessage.assistant("先看文件", "思考过程", List.of(
                ToolCall.function("c1", "read_file", "{\"path\":\"a\"}"))));
        msgs.add(ChatMessage.tool("c1", "工具返回"));

        Context.saveSession(sessionDir, "t", msgs);
        assertThat(Context.loadSession(sessionDir, "t")).contains(msgs);
        assertThat(Context.loadSession(sessionDir, "不存在")).isEmpty();

        // 存盘的是人可读的 pretty JSON，中文不转义，思考内容也保留
        String raw = Files.readString(sessionDir.resolve("t.json"), StandardCharsets.UTF_8);
        assertThat(raw).contains("\"role\"").contains("你好").contains("思考过程").contains("\n");

        // 会话文件不在工作区里，Agent 的 read_file 读不到（双保险视角）
        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, workspace);
        ObjectNode readArgs = Json.mapper().createObjectNode();
        readArgs.put("path", sessionDir.resolve("t.json").toString());
        assertThat(registry.execute("read_file", readArgs)).isEqualTo("[错误] 路径在工作区之外");
    }

    // ---------- 规格补充：渲染与摘要重组 ----------

    @Test
    void renderForSummaryKeepsToolCallsOneLine() {
        List<ChatMessage> msgs = new ArrayList<>();
        msgs.add(ChatMessage.user("任务 0"));
        // content 为 null 的 assistant：只渲染工具调用行
        msgs.add(ChatMessage.assistant(null, null, List.of(
                ToolCall.function("c0", "read_file", "{\"path\": \"a\"}"))));
        // 既有 content 又有工具调用：两行都渲染
        msgs.add(ChatMessage.assistant("先看文件", null, List.of(
                ToolCall.function("c1", "list_dir", "{\"path\": \".\"}"))));
        msgs.add(ChatMessage.assistant("完成 0", null, null));
        msgs.add(ChatMessage.tool("c0", null));

        assertThat(Context.renderForSummary(msgs)).isEqualTo(""
                + "[user] 任务 0\n"
                + "[assistant 调用工具] read_file({\"path\": \"a\"})\n"
                + "[assistant] 先看文件\n"
                + "[assistant 调用工具] list_dir({\"path\": \".\"})\n"
                + "[assistant] 完成 0\n"
                + "[tool] ");
    }

    @Test
    void compactSummarizesOldTurnsWithoutTools() {
        List<ChatMessage> msgs = conversation(4);
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient fakeClient = req -> {
            captured.add(req);
            return new ChatResponse(ChatMessage.assistant("一段摘要", null, null), new Usage(500, 50));
        };

        List<ChatMessage> out = Context.compact(fakeClient, "fake-model", msgs);

        // 摘要请求只发一次：不带 tools，system 是 SUMMARY_PROMPT，user 是渲染后的旧对话
        assertThat(captured).hasSize(1);
        ChatRequest summaryReq = captured.get(0);
        assertThat(summaryReq.model()).isEqualTo("fake-model");
        assertThat(summaryReq.tools()).isNull();
        assertThat(summaryReq.messages()).containsExactly(
                ChatMessage.system(Context.SUMMARY_PROMPT),
                ChatMessage.user(Context.renderForSummary(msgs.subList(1, 9))));

        // 重组：system + 摘要 user + 助手确认 + 最近两轮原样
        List<ChatMessage> expected = new ArrayList<>();
        expected.add(msgs.get(0));
        expected.add(ChatMessage.user("[以下是此前对话的摘要]\n一段摘要"));
        expected.add(ChatMessage.assistant("好的，我已了解之前的进展，继续。"));
        expected.addAll(msgs.subList(9, msgs.size()));
        assertThat(out).containsExactlyElementsOf(expected);
        checkPairing(out);
    }

    @Test
    void compactReturnsSameListWhenNothingToCompress() {
        List<ChatMessage> msgs = conversation(2);   // 只有 2 轮 user，等于 KEEP_LAST_TURNS，不压缩
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient fakeClient = req -> {
            captured.add(req);
            return new ChatResponse(ChatMessage.assistant("x", null, null), null);
        };
        assertThat(Context.compact(fakeClient, "fake-model", msgs)).isSameAs(msgs);
        assertThat(captured).isEmpty();
    }
}
