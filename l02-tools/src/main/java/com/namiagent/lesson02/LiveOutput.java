package com.namiagent.lesson02;

import com.namiagent.common.Json;
import java.io.PrintStream;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/** 两个入口共用事件标注，只有终端入口打印正文和进度。 */
final class LiveOutput implements Consumer<ObjectNode> {
    private final PrintStream out;
    private final boolean interactive;
    private final Consumer<ObjectNode> panel;
    private int turn;
    private int step;
    private long requestId;
    private String currentStatus;
    private boolean printedText;

    LiveOutput(PrintStream out, boolean interactive, Consumer<ObjectNode> panel) {
        this.out = out;
        this.interactive = interactive;
        this.panel = panel;
    }

    static LiveOutput browser(Consumer<ObjectNode> panel) {
        return new LiveOutput(null, false, panel);
    }

    static ObjectNode event(String type) {
        return Json.mapper().createObjectNode().put("type", type);
    }

    // runTurn 在恢复上下文后输出一次错误，包括本轮是否已有工具执行的提示。
    void onModelEvent(ObjectNode event) {
        if (!"error".equals(event.path("type").asString())) accept(event);
    }

    @Override
    public void accept(ObjectNode event) {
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
