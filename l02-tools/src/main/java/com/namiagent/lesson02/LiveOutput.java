package com.namiagent.lesson02;

import com.namiagent.common.Json;
import java.io.PrintStream;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/** 同一条事件同步更新终端和面板。轮次按用户输入计数，步骤按模型请求计数。 */
final class LiveOutput implements Consumer<ObjectNode> {
    private final PrintStream out;
    private final boolean interactive;
    private final Consumer<ObjectNode> panel;
    private int turn;
    private int step;
    private String currentStatus;
    private boolean printedText;

    LiveOutput(PrintStream out, boolean interactive, Consumer<ObjectNode> panel) {
        this.out = out;
        this.interactive = interactive;
        this.panel = panel;
    }

    static ObjectNode event(String type) {
        return Json.mapper().createObjectNode().put("type", type);
    }

    @Override
    public void accept(ObjectNode event) {
        String type = event.path("type").asString();
        String text = event.path("text").asString("");
        switch (type) {
            case "turn_start" -> {
                turn++;
                step = 0;
                printedText = false;
            }
            case "request" -> {
                step++;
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
        event.put("turn", turn).put("step", step).put("at", System.currentTimeMillis());
        panel.accept(event);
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
