package com.namiagent.inspector;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.node.ObjectNode;

@Timeout(10)
class PanelSessionTest {
    @Test
    void equalIdsHaveSeparateHistoryLimitsReplayAndActiveRequests() throws IOException {
        try (var first = new PanelSession(); var second = new PanelSession()) {
            first.publish(event("request", 1).put("text", "进行中"));
            second.publish(event("request", 1).put("text", "另一课"));
            second.publish(event("response", 1).put("text", "已结束"));
            for (int n = 2; n <= 12; n++) {
                first.publish(event("request", n));
                first.publish(event("response", n));
            }
            assertThat(first.contains(1)).isTrue();
            assertThat(first.contains(2)).isFalse();
            assertThat(first.contains(3)).isTrue();
            assertThat(replay(first, "1")).contains("\"reset\"", "进行中").doesNotContain("另一课");
            assertThat(replay(second, "1")).contains("已结束").doesNotContain("reset", "另一课", "进行中");
            first.close();
            assertThat(replay(second, "invalid")).contains("\"reset\"", "另一课", "已结束");
        }
    }

    @Test
    void cancellingOneWaitingStreamPreservesOtherReadersAndTheCourse() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
                var panel = new PanelSession(); var first = panel.subscribe(null); var second = panel.subscribe(null)) {
            var input = panel.enableInput(3, state -> state);
            var left = new Frames();
            var right = new Frames();
            var one = pool.submit(() -> { first.stream(left); return null; });
            var two = pool.submit(() -> { second.stream(right); return null; });
            assertThat(left.next()).contains("connected");
            assertThat(right.next()).contains("connected");
            assertThat(left.next()).contains("event: state");
            assertThat(right.next()).contains("event: state");
            first.close();
            one.get(2, SECONDS);
            assertThat(two.isDone()).isFalse();
            panel.publish(event("request", 1).put("text", "仍可用"));
            assertThat(right.next()).contains("仍可用");
            assertThat(panel.idle(0)).isTrue();
            var waiting = pool.submit(input::next);
            panel.close();
            two.get(2, SECONDS);
            assertThat(waiting.get(2, SECONDS)).isNull();
            assertThat(panel.idle(0)).isFalse();
        }
    }

    @Test
    void sharedActionsValidateBeforeChangingStateAndNeverReplayAnswersOrDecisions() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var panel = new PanelSession()) {
            var chat = Json.mapper().createObjectNode().put("text", "任务").put("revision", 0);
            assertThat(panel.post("chat", chat).statusCode()).isEqualTo(404);
            var ids = new LinkedBlockingQueue<String>();
            var input = panel.enableInput(3, state -> {
                if (state.has("pending")) ids.add(state.path("pending").path("id").asString());
                return state;
            });
            assertThat(panel.post("stop", chat).statusCode()).isEqualTo(404);
            assertThat(panel.post("chat", chat.deepCopy().put("unknown", "x")).statusCode()).isEqualTo(400);
            assertThat(panel.post("chat", chat.deepCopy().put("text", "  ")).statusCode()).isEqualTo(400);
            assertThat(panel.post("chat", chat.deepCopy().put("revision", -1)).statusCode()).isEqualTo(400);
            assertThat(panel.idle(0)).isTrue();
            assertThat(panel.post("chat", chat).statusCode()).isEqualTo(202);
            assertThat(panel.idle(1)).isFalse();
            assertThat(panel.post("chat", chat).statusCode()).isEqualTo(409);
            assertThat(input.next()).isEqualTo("任务");
            var choice = pool.submit(() -> input.ask("write_file", "a.txt", false));
            var confirm = Json.mapper().createObjectNode().put("id", ids.take()).put("answer", "y");
            assertThat(panel.post("confirm", confirm.deepCopy().put("note", 0)).statusCode()).isEqualTo(400);
            assertThat(panel.post("confirm", confirm.deepCopy().put("extra", true)).statusCode()).isEqualTo(400);
            assertThat(panel.post("confirm", confirm.deepCopy().put("answer", "a")).statusCode()).isEqualTo(400);
            assertThat(panel.post("confirm", confirm).statusCode()).isEqualTo(200);
            assertThat(choice.get().answer()).isEqualTo("y");
            assertThat(panel.post("confirm", confirm).statusCode()).isEqualTo(409);
            input.finish("原回答", "保存失败");
            input.finish("重复", "");
            assertThat(panel.idle(4)).isTrue();
            assertThat(replay(panel, null)).containsOnlyOnce("原回答").contains("保存失败").doesNotContain("重复");
            assertThat(panel.post("chat", chat).statusCode()).isEqualTo(409);
        }
    }

    @Test
    void slowReaderCannotHoldThePanelLockDuringSwitch() throws Exception {
        var writing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor();
             var panel = new PanelSession(); var reader = panel.subscribe(null)) {
            panel.enableInput(2, state -> state);
            var output = new ByteArrayOutputStream() {
                @Override public void flush() throws IOException {
                    if (size() < 20) return; // 跳过连接注释，模拟状态帧尚未写完。
                    writing.countDown();
                    try { release.await(); }
                    catch (InterruptedException interrupted) { throw new IOException(interrupted); }
                }
            };
            var stream = workers.submit(() -> { reader.stream(output); return null; });
            try {
                assertThat(writing.await(2, SECONDS)).isTrue();
                workers.submit(reader::close).get(1, SECONDS);
                workers.submit(() -> panel.publish(event("request", 1))).get(1, SECONDS);
                assertThat(panel.idle(0)).isTrue();
            } finally {
                release.countDown();
            }
            stream.get(1, SECONDS);
        }
    }

    private static ObjectNode event(String type, int request) {
        return Json.mapper().createObjectNode().put("type", type).put("requestId", request);
    }

    private static String replay(PanelSession panel, String cursor) throws IOException {
        try (var subscription = panel.subscribe(cursor)) {
            var bytes = new ByteArrayOutputStream() {
                int batches;
                @Override public void flush() {
                    if (++batches == 2) subscription.close(); // 首次连接后只读一批快照与历史。
                }
            };
            subscription.stream(bytes);
            return bytes.toString(UTF_8);
        }
    }

    private static class Frames extends ByteArrayOutputStream {
        private final LinkedBlockingQueue<String> frames = new LinkedBlockingQueue<>();

        @Override public void flush() {
            frames.add(toString(UTF_8));
            reset();
        }

        String next() throws InterruptedException { return frames.poll(2, SECONDS); }
    }
}
