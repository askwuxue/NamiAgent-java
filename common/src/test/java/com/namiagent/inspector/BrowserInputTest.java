package com.namiagent.inspector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.interaction.Confirmations;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.node.ObjectNode;

@Timeout(10)
class BrowserInputTest {
    private final LinkedBlockingQueue<ObjectNode> snapshots = new LinkedBlockingQueue<>();

    @Test
    void concurrentSubmissionsConsumeOneIdleRevisionAndOnlyTheCourseCanFinishIt() throws Exception {
        var input = new BrowserInput(2, 1000, snapshots::add);
        assertThat(snapshots.take().path("revision").asLong()).isZero();
        var start = new CountDownLatch(1);
        String question = "问题\n  多行代码";
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> { start.await(); return input.submit(0, question); });
            var second = pool.submit(() -> { start.await(); return input.submit(0, question); });
            start.countDown();
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(1L, -1L);
        }
        assertThat(input.round()).isEqualTo(1);
        assertThat(input.next()).isEqualTo(question);
        assertThat(snapshots.take().path("busy").asBoolean()).isTrue();
        assertThat(input.submit(1, "不要排队")).isNegative();
        assertThat(input.beginStop(1)).isFalse();
        input.finish("结果", null);
        var result = snapshots.take();
        assertThat(result.path("busy").asBoolean()).isFalse();
        assertThat(result.path("answer").asString()).isEqualTo("结果");
        assertThat(input.submit(0, question)).isNegative();
        assertThat(input.beginStop(0)).isFalse();
        assertThat(input.submit(2, question)).isEqualTo(3);
        assertThat(input.next()).isEqualTo(question);
        assertThat(input.round()).isEqualTo(2);
        assertThat(snapshots.take().path("answer").asString()).isEmpty();
        input.finish("仍在内存的回答", "保存失败");
        var error = snapshots.take();
        assertThat(error.path("answer").asString()).isEqualTo("仍在内存的回答");
        assertThat(error.path("error").asString()).isEqualTo("保存失败");
        assertThat(input.beginStop(4)).isTrue();
        assertThat(input.submit(4, question)).isNegative();
        input.close();
        assertThat(input.next()).isNull();
    }

    @Test
    void onlyAllowedChoicesReachTheCourseAndIdenticalOperationsHaveDistinctIds() throws Exception {
        var input = running(10_000);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> Confirmations.browser(input, "run_shell", "echo ok",
                    false, BrowserInput.Reply::new));
            var pending = snapshots.take().path("pending");
            assertThat(pending.path("rememberable").asBoolean()).isFalse();
            var oldId = pending.path("id").asString();
            for (String invalid : List.of("a", "YES", "1", "")) {
                assertThatThrownBy(() -> input.confirm(oldId, invalid, "")).isInstanceOf(IllegalArgumentException.class);
            }
            assertThat(input.confirm("other", "y", "")).isFalse();
            assertThat(first.isDone()).isFalse();
            assertThat(input.confirm(oldId, "n", "保持原样")).isTrue();
            assertThat(first.get()).isEqualTo(new BrowserInput.Reply("n", "保持原样"));
            assertThat(snapshots.take().has("pending")).isFalse();

            var second = pool.submit(() -> input.ask("run_shell", "echo ok", false));
            String newId = snapshots.take().path("pending").path("id").asString();
            assertThat(newId).isNotEqualTo(oldId);
            assertThat(input.confirm(oldId, "y", "")).isFalse();
            assertThat(input.confirm(newId, "y", "")).isTrue();
            assertThat(second.get()).isEqualTo(new BrowserInput.Reply("y", ""));
            assertThat(snapshots.take().has("pending")).isFalse();

            var write = pool.submit(() -> input.ask("write_file", "a.txt", true));
            var file = snapshots.take().path("pending");
            assertThat(file.path("rememberable").asBoolean()).isTrue();
            assertThat(input.confirm(file.path("id").asString(), "a", "")).isTrue();
            assertThat(write.get()).isEqualTo(new BrowserInput.Reply("a", ""));
        }
    }

    @Test
    void racingDecisionsDoNotLeakIntoTheNextWaitingTask() throws Exception {
        var input = running(10_000);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> input.ask("write_file", "first", true));
            String id = snapshots.take().path("pending").path("id").asString();
            var second = pool.submit(() -> input.ask("write_file", "second", true));
            var start = new CountDownLatch(1);
            var yes = pool.submit(() -> { start.await(); return input.confirm(id, "y", ""); });
            var no = pool.submit(() -> { start.await(); return input.confirm(id, "n", ""); });
            start.countDown();
            assertThat(yes.get()).isNotEqualTo(no.get());
            assertThat(first.get().answer()).isEqualTo(yes.get() ? "y" : "n");
            assertThat(snapshots.take().has("pending")).isFalse();
            var next = snapshots.take().path("pending");
            assertThat(next.path("detail").asString()).isEqualTo("second");
            assertThat(input.confirm(id, "y", "")).isFalse();
            assertThat(input.confirm(next.path("id").asString(), "n", "第二项")).isTrue();
            assertThat(second.get()).isEqualTo(new BrowserInput.Reply("n", "第二项"));
        }
    }

    @Test
    void expiredDecisionIsDeniedAndCannotBeRevived() throws Exception {
        var input = running(50);
        var reply = input.ask("run_shell", "echo ok", false);
        String id = snapshots.take().path("pending").path("id").asString();
        assertThat(reply.answer()).isEqualTo("n");
        assertThat(reply.note()).contains("超时");
        assertThat(snapshots.take().has("pending")).isFalse();
        assertThat(input.confirm(id, "y", "")).isFalse();
    }

    @Test
    void interruptionWithdrawsOnlyThisPromptAndRestoresTheInterruptFlag() throws Exception {
        var input = running(10_000);
        var reply = new AtomicReference<BrowserInput.Reply>();
        var interrupted = new AtomicReference<Boolean>();
        Thread waiting = Thread.startVirtualThread(() -> {
            reply.set(input.ask("run_shell", "echo ok", false));
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        String id = snapshots.take().path("pending").path("id").asString();
        waiting.interrupt();
        waiting.join();
        assertThat(interrupted.get()).isTrue();
        assertThat(reply.get().answer()).isEqualTo("n");
        assertThat(snapshots.take().has("pending")).isFalse();
        assertThat(input.confirm(id, "y", "")).isFalse();
    }

    @Test
    void closeReleasesAllWaitersAndDeniesOutstandingOperations() throws Exception {
        var input = running(10_000);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> input.ask("write_file", "first", true));
            String id = snapshots.take().path("pending").path("id").asString();
            var second = pool.submit(() -> input.ask("write_file", "second", true));
            var course = pool.submit(input::next);
            input.close();
            assertThat(first.get().answer()).isEqualTo("n");
            assertThat(second.get().answer()).isEqualTo("n");
            assertThat(course.get()).isNull();
            assertThat(input.confirm(id, "y", "")).isFalse();
        }
    }

    private BrowserInput running(long timeoutMillis) throws InterruptedException {
        var input = new BrowserInput(3, timeoutMillis, snapshots::add);
        input.submit(0, "任务");
        input.next();
        snapshots.clear();
        return input;
    }
}
