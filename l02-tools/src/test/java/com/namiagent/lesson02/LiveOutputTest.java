package com.namiagent.lesson02;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class LiveOutputTest {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    private final List<ObjectNode> events = new ArrayList<>();
    private final LiveOutput output = new LiveOutput(out, false, events::add);

    @Test
    void browserTagsLongTextWithoutPrintingItOrRepeatingTheTerminalEvent() {
        var web = LiveOutput.browser(events::add);
        String answer = "多行中文回答\n".repeat(300);
        PrintStream original = System.out;
        try {
            System.setOut(out);
            web.accept(LiveOutput.event("turn_start").put("text", "问题"));
            web.onModelEvent(LiveOutput.event("request").put("requestId", 77));
            web.onModelEvent(LiveOutput.event("delta").put("text", answer));
            web.onModelEvent(LiveOutput.event("response"));
            web.accept(LiveOutput.event("done").put("text", answer));
        } finally {
            System.setOut(original);
        }
        assertThat(bytes.size()).isZero();
        assertThat(events).extracting(e -> e.path("type").asString())
                .containsExactly("turn_start", "request", "delta", "response", "done");
        assertThat(events.getLast().path("text").asString()).isEqualTo(answer);
        assertThat(events.getLast().path("requestId").asLong()).isEqualTo(77);
        assertThat(events.getLast().path("step").asInt()).isOne();
    }

    @Test
    void longChineseLineAndJsonFallbackPrintOnceAndOnlyOneErrorEndsTheTurn() throws IOException {
        String line = "循环计算总和，结果为五十五。".repeat(180);
        LlmClient model = request -> {
            output.onModelEvent(LiveOutput.event("request").put("requestId", request.messages().size()));
            String question = request.messages().getLast().content();
            if (question.equals("失败")) {
                output.onModelEvent(LiveOutput.event("error").put("text", "中断"));
                throw new IllegalStateException("中断");
            }
            if (question.equals("分段")) {
                for (int start = 0; start < line.length(); start += 17) {
                    output.onModelEvent(LiveOutput.event("delta")
                            .put("text", line.substring(start, Math.min(line.length(), start + 17))));
                }
            }
            output.onModelEvent(LiveOutput.event("response"));
            return new ChatResponse(ChatMessage.assistant(line), null);
        };
        Agent.runRepl(input("分段\n完整\n失败\nquit\n"), out, model, "test", new ToolRegistry(), output);
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEqualTo(
                "你> " + line + "\n\n你> " + line + "\n\n你> 调用失败 · 中断\n\n你> ");
        assertThat(events.stream().filter(e -> List.of("done", "error").contains(e.path("type").asString())))
                .extracting(e -> e.path("text").asString()).containsExactly(line, line, "中断");
    }

    @Test
    void terminalPrintsOnlyOneAnswerAndPanelReceivesAllToolsAndTurns() throws IOException {
        ToolRegistry tools = new ToolRegistry();
        tools.register("ping", "测试", ToolRegistry.stringParams(), args -> "工具返回");
        List<ChatMessage> replies = new ArrayList<>(List.of(
                ChatMessage.assistant(null, "推理", List.of(
                        ToolCall.function("a", "ping", "{bad"),
                        ToolCall.function("b", "ping", "{}"))),
                ChatMessage.assistant("分段回答"),
                ChatMessage.assistant("完整 JSON 回答")));
        LlmClient client = request -> {
            output.accept(LiveOutput.event("request"));
            ChatMessage reply = replies.removeFirst();
            if (reply.hasToolCalls()) output.accept(LiveOutput.event("reasoning").put("text", "推理"));
            if ("分段回答".equals(reply.content())) {
                output.accept(LiveOutput.event("delta").put("text", "分段"));
                assertThat(bytes.toString(StandardCharsets.UTF_8)).endsWith("分段");
                output.accept(LiveOutput.event("delta").put("text", "回答"));
            }
            output.accept(LiveOutput.event("response"));
            return new ChatResponse(reply, null);
        };

        Agent.runRepl(input("提问\n追问\nquit\n"), out, client, "test", tools, output);
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .isEqualTo("你> 分段回答\n\n你> 完整 JSON 回答\n\n你> ");
        assertThat(events.stream().map(e -> e.path("type").asString())).containsExactly(
                "turn_start", "request", "reasoning", "response",
                "tool_start", "tool_result", "tool_start", "tool_result",
                "request", "delta", "delta", "response", "done",
                "turn_start", "request", "response", "done");
        assertThat(events.get(4).path("args").asString()).isEqualTo("{bad");
        assertThat(events.get(5).path("result").asString()).contains("不是合法的 JSON");
        assertThat(events.get(6).path("args").isObject()).isTrue();
        assertThat(events.get(7).path("id").asString()).isEqualTo("b");
        assertThat(events.get(7).path("result").asString()).isEqualTo("工具返回");
        assertThat(events.get(12).path("step").asInt()).isEqualTo(2);
        assertThat(events.get(14).path("turn").asInt()).isEqualTo(2);
        assertThat(events.get(14).path("step").asInt()).isEqualTo(1);
    }

    @Test
    void modelFailureLeavesTheReplAndPriorConversationUsable() throws IOException {
        LlmClient client = request -> {
            output.accept(LiveOutput.event("request"));
            String question = request.messages().getLast().content();
            if (question.equals("断流")) {
                output.accept(LiveOutput.event("delta").put("text", "部分内容"));
                throw new IllegalStateException("响应流中断");
            }
            if (question.equals("继续")) {
                assertThat(request.messages()).extracting(ChatMessage::content)
                        .containsExactly(Agent.SYSTEM, "第一轮", "已完成", "继续");
            }
            return new ChatResponse(ChatMessage.assistant("已完成"), null);
        };
        Agent.runRepl(input("第一轮\n断流\n继续\nexit\n"), out, client, "test", new ToolRegistry(), output);
        assertThat(bytes.toString(StandardCharsets.UTF_8)).contains("部分内容\n调用失败 · 响应流中断")
                .endsWith("已完成\n\n你> ");
        assertThat(events.get(6).path("type").asString()).isEqualTo("error");
    }

    @Test
    void completedToolResultsSurviveAFailedFollowUpRequest() throws IOException {
        ToolRegistry tools = new ToolRegistry();
        tools.register("save", "测试", ToolRegistry.stringParams(), args -> "已保存");
        LlmClient client = request -> {
            output.accept(LiveOutput.event("request"));
            if (request.messages().size() == 2) {
                return new ChatResponse(ChatMessage.assistant(null, null,
                        List.of(ToolCall.function("a", "save", "{}"))), null);
            }
            if (request.messages().getLast().role().equals("tool")) {
                throw new IllegalStateException("接口超时");
            }
            assertThat(request.messages().get(3)).isEqualTo(ChatMessage.tool("a", "已保存"));
            return new ChatResponse(ChatMessage.assistant("上次已保存"), null);
        };
        Agent.runRepl(input("保存\n上次是否成功\nexit\n"), out, client, "test", tools, output);
        assertThat(bytes.toString(StandardCharsets.UTF_8)).contains("本轮已有工具调用", "上次已保存");
    }

    @Test
    void interactiveProgressReusesOneLineAndKeepsToolArgumentsOutOfIt() {
        LiveOutput live = new LiveOutput(out, true, events::add);
        live.accept(LiveOutput.event("request"));
        live.accept(LiveOutput.event("tool_start").put("name", "read_file").put("args", "很长的参数"));
        live.accept(LiveOutput.event("request"));
        live.accept(LiveOutput.event("delta").put("text", "答案"));
        live.accept(LiveOutput.event("done").put("text", "答案"));
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .contains("第 1 步", "\r\033[2K", "执行 read_file", "第 2 步")
                .doesNotContain("很长的参数").containsOnlyOnce("答案").endsWith("答案\n\n");
    }

    private BufferedReader input(String text) {
        return new BufferedReader(new StringReader(text));
    }
}
