package com.namiagent.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CourseToolsTest {
    @TempDir Path root;

    private CourseRuntime course(String name) throws IOException {
        return new CourseRuntime(8, Files.createDirectory(root.resolve(name)), root,
                Map.of("API_KEY", "fake-model-key"), () -> {});
    }

    private ProcessBuilder probe() {
        var command = new ProcessBuilder("/bin/sh", "-c",
                "pwd -P; printf '%s|%s|%s|%s' \"$API_KEY\" \"$TG_BOT_TOKEN\" \"$LOCAL_VALUE\" \"$LANG\"");
        command.environment().putAll(Map.of("API_KEY", "fake-key", "TG_BOT_TOKEN", "fake-token",
                "LOCAL_VALUE", "inherited", "LANG", "C"));
        return command;
    }

    private String output(Process process) throws Exception {
        assertThat(process.waitFor(3, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isZero();
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    @Test
    void managedToolsUseOnlyAllowedEnvironmentAndExplicitSettings() throws Exception {
        try (var runtime = course("first")) {
            String dir = runtime.workspace().toRealPath() + "\n";
            assertThat(output(runtime.call(() -> CourseTools.start(probe())))).isEqualTo(dir + "|||C");
            var cfg = Map.of("LOCAL_VALUE", "configured", "LANG", "POSIX");
            assertThat(output(runtime.call(() -> CourseTools.start(probe(), cfg))))
                    .isEqualTo(dir + "||configured|POSIX");
            assertThatThrownBy(() -> runtime.call(() ->
                    CourseTools.start(new ProcessBuilder(root.resolve("missing").toString()))))
                    .isInstanceOf(IOException.class);
        }
        assertThat(output(CourseTools.start(probe().directory(root.toFile()))))
                .isEqualTo(root.toRealPath() + "\nfake-key|fake-token|inherited|C");
        assertThat(CourseTools.resolve("relative")).isEqualTo(Path.of("relative"));
    }

    @Test
    void concurrentCloseOnlyTerminatesOwnProcessesIncludingNewStarts() throws Exception {
        try (var first = course("a"); var second = course("b");
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var idle = new ProcessBuilder("/bin/sh", "-c", "/bin/sleep 30 & echo $!; wait");
            Process managed = first.call(() -> CourseTools.start(idle));
            long childPid = Long.parseLong(managed.inputReader().readLine());
            var child = ProcessHandle.of(childPid).orElseThrow();
            Process other = second.call(() -> CourseTools.start(new ProcessBuilder("/bin/sleep", "30")));
            var start = new CountDownLatch(1);
            var late = workers.submit(first.call(() -> CourseRuntime.wrap(() -> {
                start.await();
                try {
                    return CourseTools.start(new ProcessBuilder("/bin/sleep", "30"));
                } catch (IOException closed) {
                    assertThat(closed).hasMessageContaining("关闭");
                    return null;
                }
            })));
            start.countDown();
            var anotherClose = workers.submit(first.tools()::close);
            first.tools().close();
            anotherClose.get(3, TimeUnit.SECONDS);
            Process racing = late.get(3, TimeUnit.SECONDS);
            if (racing != null) assertThat(racing.isAlive()).isFalse();
            assertThat(managed.isAlive()).isFalse();
            assertThat(child.onExit().get(3, TimeUnit.SECONDS).isAlive()).isFalse();
            assertThat(other.isAlive()).isTrue();
            assertThatThrownBy(() -> first.call(() -> CourseTools.start(probe())))
                    .isInstanceOf(IOException.class).hasMessageContaining("关闭");
        }
    }

    @Test
    void managedDiagnosticsStaySilentAndStandaloneDiagnosticsRemainVisible() throws Exception {
        PrintStream original = System.out;
        var bytes = new ByteArrayOutputStream();
        try (var runtime = course("logs"); var out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            System.setOut(out);
            runtime.call(() -> {
                CourseTools.log("fake-model-key");
                return null;
            });
            CourseTools.log("standalone");
            assertThat(bytes.toString(StandardCharsets.UTF_8).strip()).isEqualTo("standalone");
        } finally {
            System.setOut(original);
        }
    }

    @Test
    void detachedDescendantIsReapedEvenIfItsParentExitsOnEof() throws Exception {
        try (var runtime = course("mcp")) {
            var command = new ProcessBuilder("/bin/sh", "-c", "/bin/sleep 30 & echo $!; read line; exit 0");
            var service = runtime.call(() -> CourseTools.start(command));
            long pid = Long.parseLong(service.inputReader().readLine());
            var child = ProcessHandle.of(pid).orElseThrow();
            try {
                runtime.call(() -> {
                    CourseTools.closeInput(service, service.getOutputStream());
                    return null;
                });
                assertThat(service.waitFor(3, TimeUnit.SECONDS)).isTrue();
                assertThat(service.exitValue()).isZero();
                assertThat(child.onExit().get(3, TimeUnit.SECONDS).isAlive()).isFalse();
            } finally {
                child.destroyForcibly();
            }
        }
    }
}
