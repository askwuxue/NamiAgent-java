package com.namiagent.interaction;

import com.namiagent.common.Env;
import com.namiagent.common.InspectorSession;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.StreamingClient;
import com.namiagent.common.ToolCall;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/** 一次串行对话的展示。模型提供响应片段，课程在实际执行工具和结束一轮时报告结果。 */
public final class LiveOutput {

    @FunctionalInterface
    public interface Turn {
        String run(String question, LlmClient client, LiveOutput output);
    }

    private final PrintStream out;
    private final boolean interactive;
    private final Consumer<ObjectNode> panel;
    private int turn;
    private int step;
    private long requestId;
    private String currentStatus;
    private boolean printedText;

    public LiveOutput(PrintStream out, boolean interactive, Consumer<ObjectNode> panel) {
        this.out = out;
        this.interactive = interactive;
        this.panel = panel;
    }

    public static LiveOutput browser(Consumer<ObjectNode> panel) {
        return new LiveOutput(null, false, panel);
    }

    public static LiveOutput silent() {
        return browser(event -> {});
    }

    /** 网页与终端共用同一套流式接收逻辑。关闭面板或端口冲突时，终端仍逐段显示。 */
    public static void interact(int lesson, Turn turn) throws IOException {
        String apiKey = Env.require("API_KEY");
        String baseUrl = Env.getOrDefault("BASE_URL", OpenAiCompatibleClient.DEFAULT_BASE_URL);
        try (var panel = InspectorSession.forCourse(lesson)) {
            boolean interactive = System.console() != null && !"dumb".equals(System.getenv("TERM"));
            LiveOutput output = panel.input() == null
                    ? new LiveOutput(System.out, interactive, panel) : browser(panel);
            try (var client = new StreamingClient(apiKey, baseUrl, output::onModelEvent)) {
                InspectorSession.Turn run = question -> turn.run(question, client, output);
                if (panel.input() != null) panel.interact(run);
                else terminalLoop(Terminal.stdin(), System.out, run);
            }
        }
    }

    public static void terminalLoop(BufferedReader in, PrintStream out, InspectorSession.Turn turn) throws IOException {
        Terminal.loop(in, out, question -> {
            try {
                turn.run(question);
            } catch (IllegalStateException reported) {
                // 课程已恢复上下文并报告错误，仍允许追问。线程中断由终端循环处理。
            }
        });
    }

    public void start(String question) {
        publish(event("turn_start").put("text", question));
    }

    public void toolStarted(ToolCall call, ObjectNode args) {
        ObjectNode start = event("tool_start").put("id", call.id()).put("name", call.name());
        if (args == null) start.put("args", call.arguments());
        else start.set("args", args.deepCopy());
        publish(start);
    }

    public void toolFinished(ToolCall call, String result) {
        publish(event("tool_result").put("id", call.id()).put("name", call.name()).put("result", result));
    }

    public void done(String answer) {
        publish(event("done").put("text", answer));
    }

    public void failed(String detail) {
        publish(event("error").put("text", detail));
    }

    static ObjectNode event(String type) {
        return Json.mapper().createObjectNode().put("type", type);
    }

    /** 课程恢复上下文后再报告一次最终错误，避免与模型客户端的错误事件重复。 */
    public void onModelEvent(ObjectNode event) {
        if (!"error".equals(event.path("type").asString())) publish(event);
    }

    private void publish(ObjectNode event) {
        String type = event.path("type").asString();
        if (type.equals("turn_start")) {
            turn++;
            requestId = 0;
            step = 0;
        } else if (type.equals("request")) {
            step++;
            requestId = event.path("requestId").asLong(0);
        }
        if (out != null) print(type, event);
        if (requestId != 0) event.put("requestId", requestId);
        event.put("turn", turn).put("step", step).put("at", System.currentTimeMillis());
        panel.accept(event);
    }

    private void print(String type, ObjectNode event) {
        String text = event.path("text").asString("");
        switch (type) {
            case "turn_start" -> printedText = false;
            case "request" -> {
                printedText = false;
                status("等待模型");
            }
            case "reasoning" -> {
                if (!printedText) status("思考中");
            }
            case "delta" -> {
                clearStatus();
                out.print(text);
                out.flush();
                printedText = true;
            }
            case "tool_start" -> {
                if (printedText) out.println();
                printedText = false;
                String name = event.path("name").asString("");
                status(name.matches("[a-zA-Z0-9_-]{1,24}") ? "执行 " + name : "执行工具");
            }
            case "done", "error" -> {
                clearStatus();
                if (type.equals("error")) {
                    if (printedText) out.println();
                    out.print("调用失败 · " + text);
                } else if (!printedText) {
                    // 部分兼容接口一次返回完整 JSON，未产生任何 delta。
                    out.print(text);
                }
                out.println();
                out.println();
            }
        }
    }

    private void status(String label) {
        if (!interactive || label.equals(currentStatus)) return;
        clearStatus();
        out.print("第 " + step + " 步 · " + label + "…");
        out.flush();
        currentStatus = label;
    }

    private void clearStatus() {
        if (currentStatus == null) return;
        out.print("\r\033[2K");
        currentStatus = null;
    }
}
