package com.namiagent.common;

import com.namiagent.inspector.BrowserInput;
import com.namiagent.inspector.LiveInspector;
import com.namiagent.inspector.PanelSession;
import java.io.IOException;
import java.util.Locale;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/** 课程入口选择输入方式。模型工厂只能复用当前监听器或启动只读观察。 */
public final class InspectorSession implements Consumer<ObjectNode>, AutoCloseable {
    private static InspectorSession current;

    private final boolean enabled;
    private final PanelSession panel;
    private final CourseRuntime owner;
    private final BrowserInput input;
    private final DiagnosticFilter filter;
    private final ToolReturns returns;

    InspectorSession(boolean enabled, PanelSession panel, int lesson) {
        owner = CourseRuntime.current();
        this.enabled = enabled;
        this.panel = panel;
        filter = new DiagnosticFilter(Env.getOrDefault("API_KEY", ""), Env.getOrDefault("TG_BOT_TOKEN", ""));
        returns = panel == null ? null : new ToolReturns(panel::contains, this);
        input = panel == null || lesson == 0 ? null : panel.enableInput(lesson, filter::state);
    }

    /** 由本机 main 显式持有并关闭。第 1 课关闭面板且未传任务时仍可先打印用法。 */
    public static synchronized InspectorSession forCourse(int lesson) {
        if (lesson < 1 || lesson > 11) throw new IllegalArgumentException("课程编号应为 1～11");
        return start(lesson, lesson == 2);
    }

    public static synchronized InspectorSession forTerminal() {
        return start(0, true);
    }

    private static InspectorSession start(int lesson, boolean defaultOn) {
        CourseRuntime runtime = CourseRuntime.current();
        if (runtime != null) return runtime.open(lesson);
        if (current != null) throw new IllegalStateException("当前进程已有课程入口");
        current = open(lesson, defaultOn);
        return current;
    }

    /** exec:java 可能继续等待 HTTP 线程，普通观察入口不能只靠 JVM 退出钩子。 */
    static synchronized InspectorSession shared() {
        CourseRuntime runtime = CourseRuntime.current();
        if (runtime != null) return runtime.inspector();
        if (current == null) {
            current = open(0, false);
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

    private static InspectorSession open(int lesson, boolean defaultOn) {
        if (!enabled(Env.getOrDefault("NAMI_INSPECTOR", ""), defaultOn)) {
            return new InspectorSession(false, null, lesson);
        }
        String port = Env.getOrDefault("NAMI_INSPECTOR_PORT", "").strip();
        try {
            int number = port.isEmpty() ? 0 : Integer.parseInt(port);
            if (!port.isEmpty() && (number < 1 || number > 65535)) throw new NumberFormatException();
            Env.require("API_KEY");
            var server = new LiveInspector(number);
            var session = new InspectorSession(true, server, lesson);
            if (lesson == 0) System.out.println("实时面板 " + server.url());
            return session;
        } catch (NumberFormatException invalid) {
            System.err.println("NAMI_INSPECTOR_PORT 应为 1～65535，继续使用终端");
        } catch (IOException | SecurityException unavailable) {
            System.err.println("实时面板无法启动，请检查端口和页面资源，继续使用终端");
        }
        // 保留原来的流式回退，避免面板启动失败时泄漏整段报文。
        return new InspectorSession(true, null, lesson);
    }

    boolean enabled() {
        return enabled;
    }

    public BrowserInput input() {
        return input;
    }

    public LlmClient client() {
        return OpenAiCompatibleClient.fromEnv(this);
    }

    @FunctionalInterface
    public interface Turn {
        String run(String question) throws IOException;
    }

    @FunctionalInterface
    public interface Save {
        void run() throws IOException;
    }

    private static final class SaveFailure extends IOException {
        final String answer;

        SaveFailure(String answer, Exception cause) {
            super(cause);
            this.answer = answer;
        }
    }

    /** 由各课传入原保存动作。保存失败时仍保留已得到的回答。 */
    public static String save(String answer, Save action) throws IOException {
        try {
            action.run();
            return answer;
        } catch (IOException | RuntimeException e) {
            throw new SaveFailure(answer, e);
        }
    }

    /** 只有课程线程在这里串行处理问题。模型请求、工具和保存都在状态锁外。 */
    public void interact(Turn turn) {
        if (input == null) throw new IllegalStateException("当前入口未启用网页交互");
        // 到这里为止各课的上下文、权限和工具都已就绪。初始化失败时不公布无效链接。
        if (owner != null) owner.ready();
        else if (panel instanceof LiveInspector server) System.out.println("实时面板 " + server.url());
        try {
            while (!Thread.currentThread().isInterrupted()) {
                String question = input.next();
                if (question == null) return;
                String answer = "";
                String error = "";
                try {
                    answer = turn.run(question);
                } catch (SaveFailure e) {
                    answer = e.answer;
                    error = "会话保存失败，回答已保留在内存中。重启前请检查存储目录。";
                } catch (IOException | RuntimeException e) {
                    error = "本轮失败 · " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
                if (!error.isEmpty()) error += " 已执行的工具操作可能仍然有效，请先核对结果。";
                input.finish(answer, error);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    ChatResponse observe(StreamingClient client, ChatRequest request) {
        long id = client.allocateId();
        if (returns != null) returns.match(request.messages());
        ChatResponse result = client.create(request, id);
        if (returns != null) returns.remember(id, result.message());
        return result;
    }

    @Override
    public void accept(ObjectNode event) {
        if (panel == null) return;
        filter.publish(event, copy -> {
            if (input != null) copy.put("round", input.round());
            panel.publish(copy);
        });
    }

    @Override
    public void close() {
        if (panel != null) panel.close();
        if (owner != null) return;
        synchronized (InspectorSession.class) {
            if (current == this) current = null;
        }
    }
}
