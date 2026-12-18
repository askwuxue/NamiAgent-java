package com.namiagent.launcher;

import static org.assertj.core.api.Assertions.*;

import com.namiagent.common.CourseRuntime;
import com.namiagent.common.InspectorSession;
import com.namiagent.common.Json;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

@Timeout(30)
class LauncherServerTest {
    @TempDir Path root;
    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<Integer, LessonSession> started = new ConcurrentHashMap<>();
    private final AtomicInteger launches = new AtomicInteger();
    private final CountDownLatch allowStart = new CountDownLatch(1);
    private LauncherServer server;
    private CourseHub hub;
    private CourseDirectories dirs;

    @BeforeEach
    void start() throws IOException {
        dirs = new CourseDirectories(root, root);
        hub = new CourseHub(dirs, (course, work, state) -> {
            launches.incrementAndGet();
            if (course.number() == 6) throw new IOException("secret");
            try {
                if (course.number() == 3 && !allowStart.await(5, TimeUnit.SECONDS)) throw new IOException();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            var session = new LessonSession(course, work, state, Map.of("API_KEY", "secret"), () -> {
                if (course.number() == 7) throw new IllegalStateException("secret");
                interact(course.number(), work);
            });
            started.put(course.number(), session);
            return session;
        });
        server = new LauncherServer(0, hub);
    }

    @AfterEach
    void close() {
        server.close();
        http.shutdownNow();
        assertThat(started.values()).noneMatch(LessonSession::isAlive);
    }

    // 走真正的 BrowserInput。用文件控制每个阶段的结束时机，无需调用模型。
    private static void interact(int lesson, Path work) {
        try (var session = InspectorSession.forCourse(lesson)) {
            session.interact(text -> {
                if (text.equals("approval")) return session.input().ask("write_file", "file", true).answer();
                if (!text.startsWith("test\n")) return text;
                pause(work, "generating");
                var reply = session.input().ask("write_file", text, true);
                pause(work, "tool");
                try (var children = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                    children.submit(CourseRuntime.wrap(() -> {
                        pause(CourseRuntime.current().workspace(), "subtask");
                        return null;
                    }));
                }
                return InspectorSession.save(reply.answer() + reply.note(), () -> pause(work, "saving"));
            });
        }
    }

    private static void pause(Path work, String stage) throws IOException {
        Files.createFile(work.resolve(stage));
        while (!Files.exists(work.resolve(stage + ".done"))) {
            try { Thread.sleep(10); } catch (InterruptedException e) { throw new IOException(e); }
        }
    }

    private HttpRequest.Builder post(String path, String text) {
        return HttpRequest.newBuilder(server.url().resolve(path)).timeout(Duration.ofSeconds(12))
                .header("Origin", "http://" + server.url().getAuthority())
                .header("Content-Type", "application/json").header("X-Nami-Inspector", "1")
                .POST(HttpRequest.BodyPublishers.ofString(text));
    }

    private String send(HttpRequest.Builder request, int code) throws Exception {
        var result = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).isEqualTo(code);
        assertThat(result.body()).doesNotContain("secret", "127.0.0.1:", "X-Nami-Control");
        return result.body();
    }

    private JsonNode catalog() { return Json.parse(hub.catalog()); }

    private String control(JsonNode current, long revision, int lesson) {
        var data = Json.mapper().createObjectNode().put("version", current.path("version").asLong())
                .put("instance", current.path("instance").asString()).put("revision", revision);
        if (lesson != 0) data.put("lesson", lesson);
        return Json.stringify(data);
    }

    private String path(JsonNode selected) {
        return "course/" + selected.path("version").asLong() + "/" + selected.path("instance").asString() + "/";
    }

    private JsonNode state() throws Exception {
        return Json.parse(send(HttpRequest.newBuilder(server.url().resolve(path(catalog()) + "state")), 200));
    }

    private void until(BooleanSupplier ready) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!ready.getAsBoolean()) {
            assertThat(System.nanoTime() - end).isNegative();
            Thread.sleep(15);
        }
    }

    @Test
    void oneStartupPerCourseAndStaleActionsCannotAffectReactivatedInstance() throws Exception {
        var request = post("select", control(catalog(), 0, 3));
        var original = http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString());
        until(() -> launches.get() > 0);
        assertThat(catalog().path("starting").asInt()).isEqualTo(3);
        send(request, 409);
        allowStart.countDown();
        assertThat(original.get().statusCode()).isEqualTo(200);
        JsonNode first = catalog();
        send(post("select", control(first, 0, 3)), 200);
        assertThat(catalog()).isEqualTo(first);
        send(post("select", control(first, 0, 4)), 200);
        send(post("select", control(catalog(), 0, 3)), 200);
        assertThat(catalog().path("instance")).isEqualTo(first.path("instance"));
        assertThat(catalog().path("version").asLong()).isEqualTo(3);
        assertThat(launches.get()).isEqualTo(2);
        send(post(path(first) + "chat", "{\"revision\":0,\"text\":\"old\"}"), 409);
        send(post(path(first) + "confirm", "{\"id\":\"old\",\"answer\":\"y\"}"), 409);
        send(post("stop", control(first, 0, 0)), 409);
        send(post("select", control(first, 0, 4)), 409);
        send(post("select", control(catalog(), 0, 6)), 503);
        assertThat(catalog().path("current").asInt()).isEqualTo(3);
        assertThat(state().path("revision").asInt()).isZero();
        send(post(path(catalog()) + "chat", "{\"revision\":0,\"text\":\"still here\"}"), 202);
        var retired = started.get(4);
        retired.panel().close();
        until(() -> catalog().path("courses").path(3).path("status").asString().equals("failed"));
        assertThat(started.get(3).isAlive()).isTrue();
        until(() -> {
            try { return !state().path("busy").asBoolean(); }
            catch (Exception e) { throw new AssertionError(e); }
        });
        assertThat(state().path("answer").asString()).isEqualTo("still here");
        send(post("select", control(catalog(), 2, 4)), 200);
        assertThat(started.get(4).instance()).isNotEqualTo(retired.instance());
    }

    @Test
    void busyUntilSaveFinishesWithOneTimeApprovalAndOriginalMultilineQuestion() throws Exception {
        send(post("select", control(catalog(), 0, 4)), 200);
        var current = catalog();
        var work = dirs.workspace(Course.of(4));
        String question = "test\n  跨行输入";
        var chat = post(path(current) + "chat", Json.stringify(Map.of("revision", 0, "text", question)));
        send(chat, 202);
        for (String phase : List.of("generating", "tool", "subtask", "saving")) {
            until(() -> Files.exists(work.resolve(phase)));
            var active = state();
            assertThat(active.path("busy").asBoolean()).isTrue();
            assertThat(active.path("text").asString()).isEqualTo(question);
            long revision = active.path("revision").asLong();
            send(post("select", control(current, revision, 5)), 409);
            send(post("stop", control(current, revision, 0)), 409);
            send(chat, 409);
            Files.createFile(work.resolve(phase + ".done"));
            if (phase.equals("generating")) {
                JsonNode pending;
                do { pending = state().path("pending"); } while (pending.isMissingNode());
                long remaining = pending.path("expiresAt").asLong() - System.currentTimeMillis();
                assertThat(remaining).isBetween(105000L, 120000L);
                send(post("select", control(current, revision + 1, 5)), 409);
                assertThat(state().path("pending")).isEqualTo(pending);
                var reply = post(path(current) + "confirm", Json.stringify(
                        Map.of("id", pending.path("id"), "answer", "n", "note", "保留原文件")));
                send(reply, 200);
                send(reply, 409);
            }
        }
        while (state().path("busy").asBoolean()) Thread.sleep(10);
        assertThat(state().path("answer").asString()).isEqualTo("n保留原文件");
        assertThat(launches.get()).isEqualTo(1);
        send(post("stop", control(current, 0, 0)), 409);
        send(post("stop", control(current, state().path("revision").asLong(), 0)), 200);
        server.awaitStop();
    }

    @Test
    void rejectsUntrustedRoutesAndInvalidRequestsBeforeStarting() throws Exception {
        String body = control(catalog(), 0, 1);
        send(post("select", body).setHeader("Origin", "https://example.invalid"), 403);
        send(post("select", body).setHeader("X-Nami-Inspector", "2"), 403);
        send(post("select", body).setHeader("Content-Type", "text/plain"), 415);
        send(post("select", " ".repeat(65537)), 413);
        for (String route : List.of("/expired/select", "select?a=b", "%73elect", "select/", "chat", "run_shell")) {
            send(post(route, body), 404);
        }
        for (String extra : List.of("command", "url", "mainClass", "args", "path", "lesson")) {
            send(post("select", "{\"" + extra + "\":1," + body.substring(1)), 400);
        }
        for (String invalid : List.of("[]", "null", "{}", body + "{}", control(catalog(), 0, -1),
                control(catalog(), 0, 12), control(catalog(), 0, Integer.MAX_VALUE))) {
            send(post("select", invalid), 400);
        }
        assertThat(launches.get()).isZero();
        send(post("select", control(catalog(), 0, 7)), 503);
        assertThat(catalog().path("current").asInt()).isZero();
        assertThat(started.get(7).isAlive()).isFalse();
    }

    @Test
    void switchingWakesOldStreamsAndReconnectReplaysOnlySelectedInstance() throws Exception {
        send(post("select", control(catalog(), 0, 2)), 200);
        var two = catalog();
        var panel = started.get(2).panel();
        panel.publish(Json.mapper().createObjectNode().put("type", "request").put("requestId", 1).put("text", "only-two"));
        var events = HttpRequest.newBuilder(server.url().resolve(path(two) + "events")).build();
        try (var stream = http.send(events, HttpResponse.BodyHandlers.ofInputStream()).body()) {
            var first = new java.io.BufferedReader(new java.io.InputStreamReader(stream));
            String line;
            do { line = first.readLine(); } while (line != null && !line.contains("only-two"));
            assertThat(line).isNotNull();
            send(post("select", control(two, 0, 4)), 200);
            assertThat(first.lines().toList()).noneMatch(frame -> frame.contains("only-two"));
        }
        send(HttpRequest.newBuilder(events.uri()), 409);
        send(post("select", control(catalog(), 0, 2)), 200);
        var replay = HttpRequest.newBuilder(server.url().resolve(path(catalog()) + "events"))
                .header("Last-Event-ID", "50").build();
        try (var lines = http.send(replay, HttpResponse.BodyHandlers.ofLines()).body()) {
            var data = lines.filter(line -> line.startsWith("data: ")).limit(3).toList();
            assertThat(data.get(1)).contains("reset");
            assertThat(data.get(2)).contains("only-two");
        }
    }

    @Test
    void rejectsExtraFieldsAndMalformedUtf8AndPreservesBrowserHeaders() throws Exception {
        var page = http.send(HttpRequest.newBuilder(server.url()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(page.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("frame-ancestors 'none'");
        send(post("select", control(catalog(), 0, 2)), 200);
        var chat = path(catalog()) + "chat";
        send(post(chat, "{\"revision\":0,\"text\":\"x\",\"revision\":0}"), 400);
        send(post(chat, "{\"revision\":0,\"text\":\"x\",\"lesson\":3}"), 400);
        send(post(chat, "").POST(HttpRequest.BodyPublishers.ofByteArray(new byte[]{(byte) 0xc0, (byte) 0x80})), 400);
        assertThat(state().path("revision").asInt()).isZero();
    }

    @Test
    void retryDoesNotInheritPendingApprovalEvenWhenRevisionMatches() throws Exception {
        var open = post("select", control(catalog(), 0, 4));
        send(open, 200);
        var first = catalog();
        var old = askForApproval();
        started.get(4).panel().close();
        until(() -> catalog().path("current").asInt() == 0);
        send(post("select", control(catalog(), 0, 4)), 200);
        var next = askForApproval();
        assertThat(next).isNotEqualTo(old);
        String answer = Json.stringify(Map.of("id", old, "answer", "a"));
        send(post(path(first) + "confirm", answer), 409);
        send(post(path(catalog()) + "confirm", answer), 409);
        assertThat(state().path("pending").path("id").asString()).isEqualTo(next);
        send(post(path(catalog()) + "confirm", Json.stringify(Map.of("id", next, "answer", "n"))), 200);
    }

    private String askForApproval() throws Exception {
        send(post(path(catalog()) + "chat", Json.stringify(Map.of("revision", 0, "text", "approval"))), 202);
        JsonNode pending;
        do { pending = state().path("pending"); } while (pending.isMissingNode());
        return pending.path("id").asString();
    }
}
