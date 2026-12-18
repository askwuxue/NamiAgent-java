package com.namiagent.launcher;

import com.namiagent.common.Json;
import com.namiagent.inspector.PanelSession;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import tools.jackson.databind.JsonNode;

/** 选择版本每次切换都变，实例标识随课程会话保留，revision 由该课每次交互推进。 */
final class CourseHub implements AutoCloseable {
    interface Starter {
        LessonSession create(Course course, Path work, Path state) throws IOException;
    }
    static final class Conflict extends RuntimeException {}
    record Selection(long version, String instance) {}

    private final CourseDirectories dirs;
    private final Starter starter;
    private final Duration timeout;
    private final Map<Course, LessonSession> running = new HashMap<>();
    private final Map<Course, String> errors = new HashMap<>();
    private final Set<PanelSession.Subscription> streams = new HashSet<>();
    // 两个标签同时操作时拒绝较晚的一方，不排队。等待课程准备时目录仍可访问。
    private final ReentrantLock operation = new ReentrantLock();
    private LessonSession current;
    private Course starting;
    private boolean stopping;
    private long version;
    private long seq;
    private String catalog;

    CourseHub(CourseDirectories dirs, Starter starter) {
        this(dirs, starter, Duration.ofSeconds(35));
    }

    CourseHub(CourseDirectories dirs, Starter starter, Duration timeout) {
        this.timeout = timeout;
        this.dirs = dirs;
        this.starter = starter;
        publish();
    }

    private synchronized void publish() {
        var data = Json.mapper().createObjectNode()
                .put("seq", ++seq).put("version", version)
                .put("instance", current == null ? "" : current.instance())
                .put("current", current == null ? 0 : current.course().number())
                .put("starting", starting == null ? 0 : starting.number()).put("stopping", stopping);
        var list = data.putArray("courses");
        for (Course course : Course.ALL) {
            String status = course == starting ? "starting" : errors.containsKey(course) ? "failed"
                    : running.containsKey(course) ? "ready" : "new";
            list.addObject().put("number", course.number()).put("name", course.name())
                    .put("workspace", dirs.workspace(course).toString()).put("status", status)
                    .put("error", errors.getOrDefault(course, ""));
        }
        catalog = Json.stringify(data);
        notifyAll();
    }

    synchronized String catalog() { return catalog; }

    synchronized String after(String previous) throws InterruptedException {
        if (catalog == previous && !stopping) wait(15_000);
        return catalog;
    }

    private synchronized LessonSession check(Selection expected) {
        String instance = current == null ? "" : current.instance();
        if (stopping || version != expected.version() || !instance.equals(expected.instance())) throw new Conflict();
        return current;
    }

    private LessonSession active(Selection expected) {
        LessonSession active = check(expected);
        if (active == null) throw new Conflict();
        return active;
    }

    private void requireIdle(LessonSession active, long revision) {
        if (active == null ? revision != 0 : !active.panel().idle(revision)) throw new Conflict();
    }

    String select(Selection expected, long revision, Course course) throws IOException {
        if (!operation.tryLock()) throw new Conflict();
        try {
            LessonSession original = check(expected);
            requireIdle(original, revision);
            LessonSession target;
            synchronized (this) {
                check(expected);
                if (original != null && original.course() == course) return catalog;
                target = running.get(course);
                if (target != null && !target.isAlive()) throw new Conflict();
                starting = course;
                errors.remove(course);
                publish();
            }
            return activate(expected, course, target);
        } finally {
            operation.unlock();
        }
    }

    private String activate(Selection expected, Course course, LessonSession target) throws IOException {
        boolean fresh = target == null;
        try {
            if (fresh) {
                var paths = dirs.prepare(course);
                LessonSession created = starter.create(course, paths.work(), paths.state());
                target = created;
                synchronized (this) {
                    check(expected);
                    created.start(() -> exited(created));
                    running.put(course, created);
                }
                created.awaitReady(timeout);
            }
            synchronized (this) {
                check(expected);
                if (!target.isAlive() || running.get(course) != target) throw new IOException("课程已退出");
                switchTo(target);
            }
        } catch (IOException | RuntimeException failure) {
            if (fresh && target != null) target.close();
            synchronized (this) {
                if (fresh && !(failure instanceof Conflict)) {
                    errors.put(course, running.containsKey(course) ? "课程正在清理，请稍后重试。"
                            : "课程启动失败。请检查练习目录、状态目录和 MCP 配置后重试。");
                }
            }
            throw failure;
        } finally {
            synchronized (this) {
                starting = null;
                publish();
            }
        }
        return catalog();
    }

    private synchronized void exited(LessonSession ended) {
        if (stopping || !running.remove(ended.course(), ended)) return;
        errors.put(ended.course(), "课程会话已退出，内存记录可能丢失。可重新选择此课。");
        if (ended == current) switchTo(null);
        publish();
    }

    private void switchTo(LessonSession next) {
        current = next;
        version++;
        streams.forEach(PanelSession.Subscription::close);
        streams.clear();
    }

    byte[] state(Selection expected) {
        byte[] snapshot = active(expected).panel().state();
        check(expected);
        return snapshot;
    }

    synchronized PanelSession.Subscription subscribe(Selection expected, String cursor) {
        var events = active(expected).panel().subscribe(cursor);
        streams.add(events);
        return events;
    }

    synchronized void unsubscribe(PanelSession.Subscription stream) { streams.remove(stream); }

    PanelSession.Reply submit(Selection expected, String action, JsonNode body) {
        if (!operation.tryLock()) throw new Conflict();
        try {
            return active(expected).panel().post(action, body);
        } finally {
            operation.unlock();
        }
    }

    void beginStop(Selection expected, long revision) {
        if (!operation.tryLock()) throw new Conflict();
        try {
            requireIdle(check(expected), revision);
            synchronized (this) {
                check(expected);
                stopping = true;
                publish();
            }
        } finally {
            operation.unlock();
        }
    }

    @Override public void close() {
        List<LessonSession> sessions;
        synchronized (this) {
            stopping = true;
            switchTo(null);
            sessions = List.copyOf(running.values());
            running.clear();
            publish();
        }
        try (var cleanup = Executors.newVirtualThreadPerTaskExecutor()) {
            for (LessonSession session : sessions) cleanup.submit(session::close);
        } finally {
            dirs.close();
        }
    }
}
