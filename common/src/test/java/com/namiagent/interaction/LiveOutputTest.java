package com.namiagent.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.Json;
import com.namiagent.common.ToolCall;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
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
            web.start("问题");
            web.onModelEvent(LiveOutput.event("request").put("requestId", 77));
            web.onModelEvent(LiveOutput.event("delta").put("text", answer));
            web.onModelEvent(LiveOutput.event("response"));
            web.done(answer);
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
    void interactiveProgressReusesOneLineAndKeepsToolArgumentsOutOfIt() {
        LiveOutput live = new LiveOutput(out, true, events::add);
        live.onModelEvent(LiveOutput.event("request"));
        live.toolStarted(ToolCall.function("a", "read_file", "很长的参数"), null);
        live.onModelEvent(LiveOutput.event("request"));
        live.onModelEvent(LiveOutput.event("delta").put("text", "答案"));
        live.done("答案");
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .contains("第 1 步", "\r\033[2K", "执行 read_file", "第 2 步")
                .doesNotContain("很长的参数").containsOnlyOnce("答案").endsWith("答案\n\n");
    }

    @Test
    void printedDeltasAndJsonFallbackEachAppearOnceAndTheCourseReportsTheFailure() {
        String line = "循环计算总和，结果为五十五。".repeat(180);
        output.start("分段");
        output.onModelEvent(LiveOutput.event("request"));
        for (int start = 0; start < line.length(); start += 17) {
            output.onModelEvent(LiveOutput.event("delta")
                    .put("text", line.substring(start, Math.min(line.length(), start + 17))));
        }
        output.done(line);
        output.start("整包");
        output.onModelEvent(LiveOutput.event("request"));
        output.done(line);
        output.start("断流");
        output.onModelEvent(LiveOutput.event("error").put("text", "中断"));
        output.failed("中断，先检查工具");
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .isEqualTo(line + "\n\n" + line + "\n\n调用失败 · 中断，先检查工具\n\n");
        assertThat(events.stream().filter(e -> e.path("type").asString().equals("error")))
                .singleElement().satisfies(e -> assertThat(e.path("text").asString()).isEqualTo("中断，先检查工具"));
    }

    @Test
    void toolArgumentsAndTheirDisplayCopyAreIndependent() {
        var args = Json.mapper().createObjectNode().put("path", "原始文件");
        output.toolStarted(ToolCall.function("one", "read_file", args.toString()), args);
        args.put("path", "后续修改");
        assertThat(events.getFirst().path("args").path("path").asString()).isEqualTo("原始文件");
    }
}
