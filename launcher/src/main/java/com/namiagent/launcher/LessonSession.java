package com.namiagent.launcher;

import com.namiagent.common.CourseRuntime;
import com.namiagent.common.Env;
import com.namiagent.common.Json;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.inspector.PanelSession;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 一次选课保留原 main 的调用栈，直到课程退出。实例结束后才能重新使用同一目录。 */
final class LessonSession implements AutoCloseable {
    interface Entry { void run() throws Exception; }

    private final Course course;
    private final String instance = UUID.randomUUID().toString();
    private final CountDownLatch initialized = new CountDownLatch(1);
    private final CourseRuntime runtime;
    private final Thread worker;
    private Runnable onExit;
    private volatile boolean closing;

    static LessonSession create(Course course, Path work, Path state) {
        if (course != Course.of(course.number())) throw new IllegalArgumentException("课程未登记");
        Path root = Path.of(System.getProperty("nami.root", System.getProperty("user.dir")));
        Path classes = root.resolve("lessons—java").resolve(course.module()).resolve("target/classes");
        var settings = Map.of(
                "API_KEY", Env.require("API_KEY"),
                "BASE_URL", Env.getOrDefault("BASE_URL", OpenAiCompatibleClient.DEFAULT_BASE_URL),
                "MODEL", Env.getOrDefault("MODEL", OpenAiCompatibleClient.DEFAULT_MODEL));
        return new LessonSession(course, work, state, settings, () -> invoke(classes, course.mainClass()));
    }

    // 每次重试重新初始化本课静态字段。父加载器只共享 launcher、common 及其依赖。
    static void invoke(Path classes, String entry) throws Exception {
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, LessonSession.class.getClassLoader())) {
            Class<?> type = Class.forName(entry, false, loader);
            if (type.getClassLoader() != loader) throw new IllegalStateException("课程不应出现在启动器类路径中");
            type.getMethod("main", String[].class).invoke(null, (Object) new String[0]);
        } finally {
            // 共享 mapper 可能缓存本课 Scheduler.Task 的类型。只在退出实例时释放，切换不触发。
            Json.mapper().clearCaches();
        }
    }

    LessonSession(Course course, Path work, Path state, Map<String, String> settings, Entry entry) {
        this.course = course;
        runtime = new CourseRuntime(course.number(), work, state, settings, initialized::countDown);
        worker = Thread.ofPlatform().daemon().name("nami-lesson-" + course.number()).unstarted(() -> {
            try (runtime) {
                runtime.call(() -> {
                    entry.run();
                    return null;
                });
            } catch (Exception | LinkageError | AssertionError failed) {
                // 初始化错误可能带有配置原文。由启动器按实例发布统一失败提示。
            } finally {
                closing = true;
                initialized.countDown();
                // 课程已退出、上下文已解绑、工具已释放，此时才归还目录。
                onExit.run();
            }
        });
    }

    Course course() { return course; }
    String instance() { return instance; }
    PanelSession panel() { return runtime.panel(); }
    boolean isAlive() { return !closing && worker.isAlive(); }

    void start(Runnable exited) {
        onExit = exited;
        worker.start();
    }

    void awaitReady(Duration timeout) throws IOException {
        try {
            if (!initialized.await(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IOException("课程启动超时，请检查课程配置或 MCP 服务后重试");
            }
            if (!isAlive() || !panel().idle(0)) throw new IOException("课程初始化失败");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("课程启动已取消");
        }
    }

    @Override public void close() {
        closing = true;
        boolean initializedBeforeStop = initialized.getCount() == 0;
        initialized.countDown();
        panel().close();
        try {
            // 空闲时让 main 正常返回，按课程原顺序释放 MCP。卡在初始化中的工具立即取消。
            if (initializedBeforeStop && worker.isAlive()) worker.join(500);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            runtime.close();
        }
        worker.interrupt();
        try {
            worker.join(1000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
