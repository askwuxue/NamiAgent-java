package com.namiagent.launcher;

import static org.assertj.core.api.Assertions.*;

import com.namiagent.common.CourseTools;
import com.namiagent.common.Env;
import com.namiagent.common.InspectorSession;
import com.namiagent.common.Json;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(15)
class LessonSessionTest {
    @TempDir Path root;

    public static class Standalone {
        public static void main(String[] args) {
            if (!"root-key".equals(Env.require("API_KEY")) || !"root-model".equals(Env.require("MODEL"))) {
                throw new IllegalStateException();
            }
        }
    }

    @Test
    void standaloneStillUsesEnvironmentBeforeAncestorDotEnv() throws Exception {
        Path work = Files.createDirectory(root.resolve("work"));
        Files.writeString(root.resolve(".env"), "API_KEY=unused\nMODEL=root-model\n");
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Standalone.class.getName()).directory(work.toFile());
        command.environment().put("API_KEY", "root-key");
        command.environment().put("MODEL", "");
        var standalone = command.start();
        try {
            assertThat(standalone.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(standalone.exitValue()).isZero();
        } finally {
            standalone.destroyForcibly();
        }
    }

    private LessonSession create(Course course, String model, LessonSession.Entry entry) {
        return new LessonSession(course, root, root.resolve(model), Map.of("API_KEY", "private", "MODEL", model), entry);
    }

    @Test
    void initializesOnlyTheSelectedClassAndRetriesWithFreshStaticState() throws Exception {
        // 模拟后几课的静态记忆路径及工具风险表。测试只编译一个入口，不要求其他模块已构建。
        Path source = Files.writeString(root.resolve("Probe.java"), """
                import com.namiagent.common.*;
                import java.nio.file.*;
                public class Probe {
                    static final String MEMORY = Env.require("NAMI_STATE_DIR");
                    static boolean allowed;
                    public static void main(String[] args) throws Exception {
                        if (allowed) throw new AssertionError();
                        allowed = true;
                        Files.writeString(CourseTools.resolve("path"), MEMORY);
                        try (var ui = InspectorSession.forCourse(11)) {
                            ui.interact(text -> text);
                        }
                    }
                }
                """);
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-classpath", System.getProperty("java.class.path"), source.toString())).isZero();
        assertThatThrownBy(() -> LessonSession.invoke(root, Standalone.class.getName()))
                .isInstanceOf(IllegalStateException.class);
        assertThatIllegalArgumentException().isThrownBy(() ->
                LessonSession.create(new Course(11, "arbitrary", "wrong", "Probe"), root, root));
        var first = create(Course.of(11), "one", () -> LessonSession.invoke(root, "Probe"));
        assertThat(root.resolve("path")).doesNotExist();
        String oldId;
        try (first) {
            first.start(() -> {});
            first.awaitReady(Duration.ofSeconds(3));
            assertThat(root.resolve("path")).hasContent(root.resolve("one").toString());
            assertThat(first.panel().idle(0)).isTrue();
            oldId = first.instance();
        }
        try (var retry = create(Course.of(11), "two", () -> LessonSession.invoke(root, "Probe"))) {
            retry.start(() -> {});
            retry.awaitReady(Duration.ofSeconds(3));
            assertThat(root.resolve("path")).hasContent(root.resolve("two").toString());
            assertThat(retry.instance()).isNotEqualTo(oldId);
            assertThat(first.panel().idle(0)).isFalse();
            assertThat(retry.panel().idle(0)).isTrue();
        }
    }

    @Test
    void missingInputOrMismatchedCourseCannotSignalReadiness() {
        for (int wrong : new int[]{0, 2}) {
            try (var session = create(Course.of(3), "invalid", () -> {
                if (wrong > 0) InspectorSession.forCourse(wrong);
            })) {
                session.start(() -> {});
                assertThatThrownBy(() -> session.awaitReady(Duration.ofSeconds(2)))
                        .isInstanceOf(IOException.class).hasMessageContaining("初始化失败");
            }
        }
    }

    @Test
    void timeoutRetainsDirectoryUntilLateInitializerHasStopped() throws Exception {
        var attempts = new AtomicInteger();
        var release = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        try (var dirs = new CourseDirectories(root, root);
             var hub = new CourseHub(dirs, (course, work, state) -> create(course, "test", () -> {
                 if (course.number() == 8 && attempts.incrementAndGet() == 1) {
                     entered.countDown();
                     // 模拟第三方初始化没有及时响应中断，随后才试图发布就绪。
                     while (release.getCount() > 0) {
                         try { release.await(); } catch (InterruptedException ignored) {}
                     }
                 }
                 try (var ui = InspectorSession.forCourse(course.number())) {
                     ui.interact(q -> q);
                 }
             }), Duration.ofMillis(500))) {
            var first = Json.parse(hub.select(new CourseHub.Selection(0, ""), 0, Course.of(3)));
            var expected = new CourseHub.Selection(1, first.path("instance").asString());
            try {
                assertThatThrownBy(() -> hub.select(expected, 0, Course.of(8)))
                        .isInstanceOf(IOException.class).hasMessageContaining("超时");
                assertThat(entered.getCount()).isZero();
                assertThatThrownBy(() -> hub.select(expected, 0, Course.of(8))).isInstanceOf(CourseHub.Conflict.class);
                assertThat(attempts).hasValue(1);
            } finally {
                release.countDown();
            }
            while (hub.catalog().contains("正在清理")) Thread.sleep(5);
            assertThat(Json.parse(hub.catalog()).path("current").asInt()).isEqualTo(3);
            assertThat(Json.parse(hub.select(expected, 0, Course.of(8))).path("current").asInt()).isEqualTo(8);
            assertThat(attempts).hasValue(2);
        }
    }

    @Test
    void closingDuringStartupReapsOnlyThisInstancesTool() throws Exception {
        var external = new ProcessBuilder("sleep", "60").start();
        var ready = new CountDownLatch(1);
        try (var session = create(Course.of(8), "mcp", () -> {
            var service = CourseTools.start(new ProcessBuilder("sleep", "60"));
            Files.writeString(root.resolve("service"), String.valueOf(service.pid()));
            ready.countDown();
            service.waitFor();
        })) {
            session.start(() -> {});
            assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> session.awaitReady(Duration.ofMillis(50)))
                    .isInstanceOf(IOException.class).hasMessageContaining("超时");
            session.close();
            session.close();
            assertThat(ProcessHandle.of(Long.parseLong(Files.readString(root.resolve("service"))))).isEmpty();
            assertThat(external.isAlive()).isTrue();
        } finally {
            external.destroyForcibly();
        }
    }
}
