package com.namiagent.common;

import com.namiagent.inspector.LiveInspector;
import java.io.IOException;
import java.util.Locale;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/** 模型客户端的诊断开关。课程入口负责交互，面板只接收诊断副本。 */
public final class InspectorSession implements Consumer<ObjectNode>, AutoCloseable {
    private static InspectorSession current;

    private final boolean enabled;
    private final LiveInspector panel;
    private final DiagnosticFilter filter;
    private final ToolReturns returns;

    private InspectorSession(boolean enabled, LiveInspector panel) {
        this.enabled = enabled;
        this.panel = panel;
        filter = new DiagnosticFilter(Env.require("API_KEY"), Env.getOrDefault("TG_BOT_TOKEN", ""));
        returns = panel == null ? null : new ToolReturns(panel::contains, this);
    }

    /** 已有流式终端的入口显式管理关闭，默认打开面板。 */
    public static InspectorSession forTerminal() {
        return open(true);
    }

    /** 课程共用的工厂。exec:java 可能继续等待 HTTP 线程，不能只靠 JVM 退出钩子。 */
    static synchronized InspectorSession shared() {
        if (current == null) {
            current = open(false);
            if (current.panel != null) {
                Thread owner = Thread.currentThread();
                InspectorSession session = current;
                Thread.ofPlatform().name("inspector-close").start(() -> {
                    try {
                        owner.join();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    } finally {
                        session.close();
                    }
                });
            }
        }
        return current;
    }

    static boolean enabled(String setting, boolean defaultOn) {
        return switch (setting.strip().toLowerCase(Locale.ROOT)) {
            case "" -> defaultOn;
            case "true" -> true;
            case "false" -> false;
            default -> {
                System.err.println("NAMI_INSPECTOR 仅支持 true 或 false，面板已关闭");
                yield false;
            }
        };
    }

    private static InspectorSession open(boolean defaultOn) {
        Env.require("API_KEY");
        if (!enabled(Env.getOrDefault("NAMI_INSPECTOR", ""), defaultOn)) {
            return new InspectorSession(false, null);
        }
        String port = Env.getOrDefault("NAMI_INSPECTOR_PORT", "").strip();
        try {
            int number = port.isEmpty() ? 0 : Integer.parseInt(port);
            if (!port.isEmpty() && (number < 1 || number > 65535)) throw new NumberFormatException();
            var server = new LiveInspector(number);
            System.out.println("实时面板 " + server.url());
            return new InspectorSession(true, server);
        } catch (NumberFormatException invalid) {
            System.err.println("NAMI_INSPECTOR_PORT 应为 1～65535，继续使用终端");
        } catch (IOException | SecurityException unavailable) {
            System.err.println("实时面板无法启动，请检查端口和页面资源，继续使用终端");
        }
        // 面板启动失败仍按已选的流式模式工作，避免回退时泄漏整段日志。
        return new InspectorSession(true, null);
    }

    boolean enabled() {
        return enabled;
    }

    ChatResponse observe(StreamingClient client, ChatRequest request) {
        long id = StreamingClient.nextRequestId();
        if (returns != null) returns.match(request.messages());
        ChatResponse result = client.create(request, id);
        if (returns != null) returns.remember(id, result.message());
        return result;
    }

    @Override
    public void accept(ObjectNode event) {
        if (panel == null) return;
        filter.publish(event, panel::publish);
    }

    @Override
    public void close() {
        synchronized (InspectorSession.class) {
            if (panel != null) panel.close();
            if (current == this) current = null;
        }
    }
}
