package com.namiagent.common;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(10)
class CourseRuntimeTest {
    @TempDir Path root;

    private CourseRuntime runtime(int lesson, String name, Runnable ready) {
        return new CourseRuntime(lesson, root.resolve(name), root.resolve("state-" + name),
                Map.of("API_KEY", "test-secret", "MODEL", name, "TG_BOT_TOKEN", "excluded"), ready);
    }

    @Test
    void scopesRestoreOnFailureAndWorkersUseCapturedConfiguration() throws Exception {
        try (var first = runtime(2, "first", () -> {});
             var second = runtime(3, "second", () -> {});
             var pool = Executors.newSingleThreadExecutor()) {
            Files.createDirectories(first.workspace());
            Files.writeString(first.workspace().resolve(".env"), "MODEL=untrusted\nTG_BOT_TOKEN=excluded");
            var action = first.call(() -> CourseRuntime.wrap(() -> {
                assertThat(Env.find("TG_BOT_TOKEN")).isEmpty();
                assertThat(Env.require("NAMI_WORKSPACE")).isEqualTo(first.workspace().toString());
                assertThat(Env.require("NAMI_STATE_DIR")).isEqualTo(root.resolve("state-first").toString());
                assertThatThrownBy(() -> second.call(() -> {
                    assertThat(Env.require("MODEL")).isEqualTo("second");
                    throw new IOException();
                })).isInstanceOf(IOException.class);
                return Env.require("MODEL");
            }));
            assertThat(pool.submit(action).get()).isEqualTo("first");
            assertThat(pool.submit(CourseRuntime::current).get()).isNull();
            assertThat(CourseRuntime.current()).isNull();
        }
    }

    @Test
    void sameLessonHasSeparateEntryRequestNumbersAndLifetime() throws Exception {
        try (var first = runtime(3, "a", () -> {});
             var other = runtime(3, "b", () -> {})) {
            var one = first.call(() -> InspectorSession.forCourse(3));
            var two = other.call(() -> InspectorSession.forCourse(3));
            assertThat(first.call(InspectorSession::shared)).isSameAs(one);
            assertThat(other.call(InspectorSession::shared)).isSameAs(two);
            assertThatThrownBy(() -> first.call(() -> InspectorSession.forCourse(3)))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> first.call(InspectorSession::forTerminal))
                    .isInstanceOf(IllegalStateException.class);
            try (var a = first.call(() -> new StreamingClient("fake", "http://localhost", one));
                 var b = other.call(() -> new StreamingClient("fake", "http://localhost", two))) {
                assertThat(a.allocateId()).isOne();
                assertThat(a.allocateId()).isEqualTo(2);
                assertThat(b.allocateId()).isOne();
            }
            first.close();
            assertThat(first.panel().idle(0)).isFalse();
            assertThat(other.panel().idle(0)).isTrue();
        }
    }

    @Test
    void readyOnlyAfterInitializationAndSaveFailureRetainsExactlyOneRedactedAnswer() throws Exception {
        var ready = new CountDownLatch(1);
        var turns = new AtomicInteger();
        try (var runtime = runtime(4, "four", ready::countDown)) {
            var ui = runtime.call(() -> InspectorSession.forCourse(4));
            assertThat(ready.getCount()).isOne();
            var worker = Thread.ofVirtual().start(() -> ui.interact(text -> {
                turns.incrementAndGet();
                return InspectorSession.save("result test-secret", () -> { throw new IOException("test-secret"); });
            }));
            try {
                assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
                var body = Json.mapper().createObjectNode().put("revision", 0).put("text", "test-secret");
                assertThat(runtime.panel().post("chat", body).statusCode()).isEqualTo(202);
                assertThat(runtime.panel().post("chat", body).statusCode()).isEqualTo(409);
                while (!runtime.panel().idle(2)) Thread.sleep(5);
                var state = new String(runtime.panel().state(), UTF_8);
                assertThat(state).containsOnlyOnce("result").contains("会话保存失败").doesNotContain("test-secret");
                assertThat(turns).hasValue(1);
            } finally {
                runtime.close();
                worker.join();
            }
        }
    }
}
