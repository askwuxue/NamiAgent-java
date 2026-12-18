package com.namiagent.common;

import com.namiagent.inspector.PanelSession;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;

/** 一次受管课程的运行环境。课程线程用作用域读取，HTTP 线程直接持有目标面板。 */
public final class CourseRuntime implements AutoCloseable {
    private static final ThreadLocal<CourseRuntime> CURRENT = new ThreadLocal<>();

    private final int lesson;
    private final Path workspace;
    private final Map<String, String> environment;
    private final Runnable ready;
    private final PanelSession panel = new PanelSession();
    private final CourseTools tools = new CourseTools();
    private InspectorSession inspector;
    private HttpClient modelClient;
    private long requestId;
    private boolean closed;

    public CourseRuntime(int lesson, Path workspace, Path state, Map<String, String> settings, Runnable ready) {
        this.lesson = lesson;
        this.workspace = workspace;
        this.ready = ready;
        var values = new HashMap<String, String>();
        for (String name : new String[]{"API_KEY", "MODEL", "BASE_URL"}) {
            if (settings.containsKey(name)) values.put(name, settings.get(name));
        }
        values.put("NAMI_WORKSPACE", workspace.toString());
        values.put("NAMI_STATE_DIR", state.toString());
        environment = Map.copyOf(values);
    }

    public static CourseRuntime current() { return CURRENT.get(); }
    public Path workspace() { return workspace; }
    public CourseTools tools() { return tools; }
    public PanelSession panel() { return panel; }
    String value(String name) { return environment.get(name); }

    public <T> T call(Callable<T> action) throws Exception {
        CourseRuntime previous = current();
        CURRENT.set(this);
        try {
            return action.call();
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    /** 在提交点捕获。线程池里的任务结束后恢复原绑定，独立运行时不包装。 */
    public static <T> Callable<T> wrap(Callable<T> action) {
        CourseRuntime owner = current();
        return owner == null ? action : () -> owner.call(action);
    }

    synchronized InspectorSession open(int number) {
        if (closed || lesson != number || inspector != null) throw new IllegalStateException("课程入口不匹配");
        inspector = new InspectorSession(true, panel, lesson);
        return inspector;
    }

    synchronized InspectorSession inspector() {
        if (closed || inspector == null) throw new IllegalStateException("课程面板未开启");
        return inspector;
    }

    void ready() { ready.run(); }
    synchronized long nextRequestId() { return ++requestId; }

    synchronized HttpClient modelClient() {
        if (closed) throw new IllegalStateException("课程已关闭");
        if (modelClient == null) modelClient = ModelHttp.newClient();
        return modelClient;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        panel.close();
        if (modelClient != null) modelClient.shutdownNow();
        tools.close();
    }
}
