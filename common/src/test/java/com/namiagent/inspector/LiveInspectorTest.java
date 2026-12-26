package com.namiagent.inspector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.common.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Timeout(15)
class LiveInspectorTest {
    @Test
    void onlyServesTheSessionPageAndReadOnlyStreamOnLoopback() throws IOException, InterruptedException {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0)) {
            URI url = panel.url();
            assertThat(url.getHost()).isEqualTo("127.0.0.1");
            var page = http.send(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(page.statusCode()).isEqualTo(200);
            assertThat(page.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(page.headers().firstValue("Content-Security-Policy").orElse(""))
                    .contains("connect-src 'self'", "frame-ancestors 'none'");
            assertThat(page.body()).contains("EventSource", "messages", "tools")
                    .doesNotContain("SSE 事件记录", "更多事件", "id=\"events\"", "id=\"received\"",
                            "id=\"frames\"", "id=\"more\"");
            var forbidden = HttpRequest.newBuilder(url.resolve("events")).header("Origin", "https://example.org");
            var post = HttpRequest.newBuilder(url).POST(HttpRequest.BodyPublishers.noBody());
            assertThat(http.send(forbidden.build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
            assertThat(http.send(post.build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(405);
            for (String other : new String[]{"/", "/events", "other", "events?command=run", "%65vents"}) {
                var get = HttpRequest.newBuilder(url.resolve(other)).build();
                assertThat(http.send(get, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
            }
        }
    }

    @Test
    void missingResourcesAndPortConflictsDoNotLeakListenersAndCloseIsIdempotent() throws Exception {
        assertThatThrownBy(() -> new LiveInspector(0, "/missing-inspector.html")).isInstanceOf(IOException.class);
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0)) {
            URI old = panel.url();
            assertThatThrownBy(() -> new LiveInspector(old.getPort())).isInstanceOf(IOException.class);
            try (var reader = connect(http, panel, null)) {
                panel.close();
                panel.close();
                try (var fresh = new LiveInspector(old.getPort())) {
                    assertThat(fresh.url().getPath()).isNotEqualTo(old.getPath());
                    var get = HttpRequest.newBuilder(old.resolve("events")).build();
                    assertThat(http.send(get, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
                }
            }
        }
    }

    @Test
    void twoLiveReadersReconnectOrRefreshWithoutRepeatingTheLastEvent() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0)) {
            try (var first = connect(http, panel, null); var second = connect(http, panel, null)) {
                panel.publish(event("turn_start", 0).put("turn", 1).put("text", "问题\n"));
                assertThat(read(first, 1).path("text").asString()).isEqualTo("问题\n");
                assertThat(read(second, 1).path("type").asString()).isEqualTo("turn_start");
                panel.publish(event("request", 21).put("turn", 1));
                panel.publish(event("delta", 21).put("turn", 1).put("text", "回答"));
                assertThat(read(first, 2).path("requestId").asLong()).isEqualTo(21);
                assertThat(read(first, 3).path("text").asString()).isEqualTo("回答");
            }
            try (var resume = connect(http, panel, "2"); var refresh = connect(http, panel, null)) {
                assertThat(read(resume, 3).path("text").asString()).isEqualTo("回答");
                assertThat(read(refresh, 1).path("type").asString()).isEqualTo("turn_start");
                assertThat(read(refresh, 2).path("type").asString()).isEqualTo("request");
                assertThat(read(refresh, 3).path("text").asString()).isEqualTo("回答");
                panel.publish(event("response", 21).put("turn", 1));
                panel.publish(event("done", 21).put("turn", 1).put("text", "回答"));
                assertThat(read(resume, 4).path("type").asString()).isEqualTo("response");
                assertThat(read(resume, 5).path("type").asString()).isEqualTo("done");
            }
        }
    }

    @Test
    void interleavedSuccessAndFailureKeepTheirOwnDetailsAndSummaryIsIndependent() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0)) {
            var summary = event("request", 101);
            summary.putObject("body").putArray("messages");
            var normal = event("request", 102);
            normal.putObject("body").putArray("tools").addObject().put("name", "read_file");
            var success = event("response", 102);
            success.putObject("usage").put("prompt_tokens", 18);
            success.putObject("message").putArray("tool_calls").addObject().put("id", "abc");
            var events = List.of(summary, normal, event("reasoning", 101).put("text", "摘要推理"),
                    event("delta", 102).put("text", "普通回答"), event("delta", 101).put("text", "摘要正文"),
                    success, event("error", 101).put("text", "摘要失败"),
                    event("tool_return", 102).put("id", "abc").put("result", "结果"));
            events.forEach(panel::publish);
            try (var replay = connect(http, panel, null)) {
                for (int n = 0; n < events.size(); n++) {
                    assertThat(read(replay, n + 1).toString()).isEqualTo(events.get(n).toString());
                }
            }
        }
    }

    @Test
    void expiredCursorResetsAtTheStartOfAWholeTurn() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0)) {
            for (int turn = 1; turn <= 12; turn++) {
                panel.publish(event("turn_start", 0).put("turn", turn));
                panel.publish(event("request", turn * 2).put("turn", turn));
                panel.publish(event("response", turn * 2).put("turn", turn));
                panel.publish(event("request", turn * 2 + 1).put("turn", turn));
                panel.publish(event("response", turn * 2 + 1).put("turn", turn));
                panel.publish(event("done", turn * 2 + 1).put("turn", turn));
            }
            assertThat(panel.contains(5)).isFalse();
            assertThat(panel.contains(6)).isTrue();
            try (var resume = connect(http, panel, "1"); var refresh = connect(http, panel, null)) {
                assertThat(read(resume, 12).path("type").asString()).isEqualTo("reset");
                assertThat(read(resume, 13).path("turn").asInt()).isEqualTo(3);
                assertThat(read(refresh, 13).path("type").asString()).isEqualTo("turn_start");
            }
        }
    }

    @Test
    void expiredCursorReplaysAcrossGapsIncludingTheOlderActiveRequest() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0)) {
            panel.publish(event("request", 20));  // 1
            panel.publish(event("request", 21));  // 2
            panel.publish(event("delta", 20));    // 3
            panel.publish(event("response", 21)); // 4
            for (int i = 22; i <= 31; i++) {
                panel.publish(event("request", i));
                panel.publish(event("response", i));
            }
            assertThat(panel.contains(20)).isTrue();
            assertThat(panel.contains(21)).isFalse();
            panel.publish(event("tool_return", 21)); // 已被淘汰，不能写回
            try (var expired = connect(http, panel, "3"); var valid = connect(http, panel, "4");
                    var refresh = connect(http, panel, null)) {
                assertThat(read(expired, 0).path("type").asString()).isEqualTo("reset");
                assertThat(read(valid, 5).path("requestId").asLong()).isEqualTo(22);
                panel.publish(event("delta", 20).put("text", "后续片段"));
                for (var reader : List.of(expired, refresh)) {
                    assertThat(read(reader, 1).path("requestId").asLong()).isEqualTo(20);
                    assertThat(read(reader, 3).path("type").asString()).isEqualTo("delta");
                    for (int id = 5; id <= 24; id++) read(reader, id);
                    assertThat(read(reader, 25).path("text").asString()).isEqualTo("后续片段");
                }
            }
        }
    }

    @Test
    void stalledReaderAndByteLimitDoNotInterruptActiveRequest() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0);
                var stalled = connect(http, panel, null)) {
            panel.publish(event("request", 1));
            panel.publish(event("response", 1));
            panel.publish(event("request", 2));
            String text = "a".repeat(1024 * 1024);
            for (int i = 0; i < 8; i++) panel.publish(event("delta", 2).put("text", text));
            assertThat(panel.contains(1)).isFalse();
            assertThat(panel.contains(2)).isTrue();
            try (var active = connect(http, panel, null)) {
                assertThat(read(active, 3).path("requestId").asLong()).isEqualTo(2);
                for (int i = 4; i <= 11; i++) assertThat(read(active, i).path("text").asString()).isEqualTo(text);
                panel.publish(event("delta", 2).put("text", "继续"));
                assertThat(read(active, 12).path("text").asString()).isEqualTo("继续");
            }
            panel.publish(event("response", 2));
            assertThat(panel.contains(2)).isFalse();
            panel.close();
        }
    }

    @Test
    void observerCannotWriteAndInteractiveRequestsRequireOneExactLocalOriginAndSession() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0)) {
            URI url = panel.url();
            String chat = "{\"text\":\"任务\",\"revision\":0}";
            assertThat(state(http, url).path("enabled").asBoolean()).isFalse();
            for (String route : List.of("chat", "confirm", "stop")) {
                assertThat(status(http, post(url, route, chat))).isEqualTo(404);
            }

            var input = panel.enableInput(1, s -> s);
            assertThatThrownBy(() -> panel.enableInput(2, s -> s)).isInstanceOf(IllegalStateException.class);
            assertThat(state(http, url).path("lesson").asInt()).isEqualTo(1);
            for (String route : List.of("chat", "confirm", "stop")) {
                assertThat(status(http, HttpRequest.newBuilder(url.resolve(route)))).isEqualTo(405);
                assertThat(status(http, post(url, route, chat).setHeader("Origin", "http://example.org"))).isEqualTo(403);
                assertThat(status(http, post(url, route, chat).header("Origin", "http://example.org"))).isEqualTo(403);
                assertThat(status(http, post(url, route, chat).header("Sec-Fetch-Site", "cross-site"))).isEqualTo(403);
                var missing = HttpRequest.newBuilder(url.resolve(route)).POST(HttpRequest.BodyPublishers.ofString(chat))
                        .header("Content-Type", "application/json");
                assertThat(status(http, missing.copy().header("X-Nami-Inspector", "1"))).isEqualTo(403);
                assertThat(status(http, missing.header("Origin", "http://" + url.getAuthority()))).isEqualTo(403);
                assertThat(status(http, post(url, route, chat).setHeader("X-Nami-Inspector", "2"))).isEqualTo(403);
                assertThat(status(http, post(url, route, chat).setHeader("Content-Type", "text/plain"))).isEqualTo(415);
            }
            for (String route : List.of("/chat", "../chat", "chat/", "%63hat", "chat?text=x", "tool", "run_shell")) {
                assertThat(status(http, post(url, route, chat))).isEqualTo(404);
            }
            assertThat(status(http, post(url, "state", chat))).isEqualTo(405);
            // HttpClient 会自己指定 Host。用本机套接字发送另一个 Host，验证其余字段正确时仍会被拒绝。
            try (var socket = new Socket(url.getHost(), url.getPort())) {
                socket.setSoTimeout(2000);
                String raw = "POST " + url.getPath() + "chat HTTP/1.1\r\nHost: example.org\r\n"
                        + "Origin: http://" + url.getAuthority() + "\r\nX-Nami-Inspector: 1\r\nContent-Type: application/json\r\n"
                        + "Content-Length: " + chat.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + chat;
                socket.getOutputStream().write(raw.getBytes(StandardCharsets.UTF_8));
                var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                assertThat(reader.readLine()).contains(" 403 ");
            }
            assertThat(input.round()).isZero();
            assertThat(state(http, url).path("revision").asLong()).isZero();
        }
    }

    @Test
    void onlyOneStrictUtf8ObjectWithTheExpectedFieldsFitsTheBodyBudget() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(0)) {
            URI url = panel.url();
            var input = panel.enableInput(2, s -> s);
            String chat = "{\"text\":\"中文\\n  代码\",\"revision\":0}";
            for (String bad : List.of("", "{}", "[]", "null", "not JSON", chat + "{}", chat + "x",
                    "{\"text\":\" \u3000\u00a0\ufeff\",\"revision\":0}", "{\"text\":null,\"revision\":0}",
                    "{\"text\":3,\"revision\":0}", "{\"text\":\"任务\",\"revision\":0,\"tool\":\"run_shell\"}",
                    "{\"text\":\"任务\",\"text\":\"另一个任务\",\"revision\":0}",
                    "{\"text\":\"任务\",\"revision\":\"0\"}", "{\"text\":\"任务\",\"revision\":0.5}",
                    "{\"text\":\"任务\",\"revision\":18446744073709551616}")) {
                assertThat(status(http, post(url, "chat", bad))).as(bad).isEqualTo(400);
            }
            var invalidUtf8 = chat.getBytes(StandardCharsets.UTF_8);
            invalidUtf8[9] = (byte) 0xff;
            assertThat(status(http, post(url, "chat", "").POST(HttpRequest.BodyPublishers.ofByteArray(invalidUtf8))))
                    .isEqualTo(400);
            String exact = chat + " ".repeat(65_536 - chat.getBytes(StandardCharsets.UTF_8).length);
            assertThat(status(http, post(url, "chat", exact + " "))).isEqualTo(413);
            assertThat(input.round()).isZero();
            var result = http.send(post(url, "chat", exact).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(result.statusCode()).isEqualTo(202);
            assertThat(Json.parse(result.body()).path("revision").asLong()).isEqualTo(1);
            assertThat(input.next()).isEqualTo("中文\n  代码");
            assertThat(status(http, post(url, "chat", chat))).isEqualTo(409);
            assertThat(status(http, post(url, "stop", "{\"revision\":1}"))).isEqualTo(409);
            input.finish("完成", "");
            assertThat(status(http, post(url, "chat", chat))).isEqualTo(409);
            assertThat(input.round()).isEqualTo(1);
        }
    }

    @Test
    void snapshotIsSharedByGetAndSseAndDoesNotReplayAConsumedDecision() throws Exception {
        try (var http = HttpClient.newHttpClient(); var pool = Executors.newVirtualThreadPerTaskExecutor();
                var panel = new LiveInspector(0)) {
            URI url = panel.url();
            var input = panel.enableInput(3, s -> Json.parseObject(s.toString().replace("private-value", "[隐藏]")));
            try (var reader = connect(http, panel, null)) {
                assertThat(readState(reader)).isEqualTo(state(http, url));
                input.submit(0, "问题 private-value");
                assertThat(input.next()).isEqualTo("问题 private-value");
                assertThat(readState(reader).path("text").asString()).isEqualTo("问题 [隐藏]");
                panel.publish(event("request", 1));
                assertThat(read(reader, 1).path("type").asString()).isEqualTo("request");
                var decision = pool.submit(() -> input.ask("run_shell", "echo private-value", false));
                var snapshot = readState(reader);
                assertThat(snapshot).isEqualTo(state(http, url));
                var pending = snapshot.path("pending");
                assertThat(pending.path("detail").asString()).isEqualTo("echo [隐藏]");
                String id = pending.path("id").asString();
                try (var second = connect(http, panel, "1")) {
                    assertThat(readState(second)).isEqualTo(snapshot);
                    var reply = Json.mapper().createObjectNode().put("id", id).put("answer", "a");
                    assertThat(status(http, post(url, "confirm", reply.toString()))).isEqualTo(400);
                    reply.put("answer", "n").put("note", "理由");
                    assertThat(status(http, post(url, "confirm", reply.deepCopy().put("tool", "x").toString())))
                            .isEqualTo(400);
                    assertThat(state(http, url)).isEqualTo(snapshot);
                    assertThat(status(http, post(url, "confirm", reply.toString()))).isEqualTo(200);
                    assertThat(decision.get()).isEqualTo(new BrowserInput.Reply("n", "理由"));
                    assertThat(status(http, post(url, "confirm", reply.toString()))).isEqualTo(409);
                    assertThat(readState(reader).has("pending")).isFalse();
                    assertThat(readState(second).has("pending")).isFalse();
                }
                panel.publish(event("response", 1));
                assertThat(read(reader, 2).path("type").asString()).isEqualTo("response");
                assertThat(state(http, url).path("busy").asBoolean()).isTrue();
                input.finish("回答 private-value", "错误 private-value");
                var finished = readState(reader);
                assertThat(finished).isEqualTo(state(http, url));
                assertThat(finished.toString()).doesNotContain("private-value", id, "理由");
                for (int n = 2; n <= 11; n++) {
                    panel.publish(event("request", n));
                    panel.publish(event("response", n));
                }
                try (var expired = connect(http, panel, "1")) {
                    assertThat(readState(expired)).isEqualTo(finished);
                    assertThat(read(expired, 2).path("type").asString()).isEqualTo("reset");
                    assertThat(read(expired, 3).path("requestId").asLong()).isEqualTo(2);
                }
            }
        }
    }

    @Test
    void stopResponsePrecedesCourseExitAndNewSessionCannotBeStoppedByOldLink() throws Exception {
        try (var http = HttpClient.newHttpClient(); var pool = Executors.newVirtualThreadPerTaskExecutor();
                var panel = new LiveInspector(0)) {
            URI url = panel.url();
            var input = panel.enableInput(2, s -> s);
            var course = pool.submit(() -> {
                try (panel) {
                    return input.next();
                }
            });
            assertThat(status(http, post(url, "stop", "{\"revision\":1}"))).isEqualTo(409);
            assertThat(status(http, post(url, "stop", "{\"revision\":0,\"x\":1}"))).isEqualTo(400);
            var response = http.send(post(url, "stop", "{\"revision\":0}").build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(Json.parse(response.body()).path("ok").asBoolean()).isTrue();
            assertThat(course.get()).isNull();
            try (var fresh = new LiveInspector(url.getPort())) {
                fresh.enableInput(2, s -> s);
                assertThat(status(http, post(url, "stop", "{\"revision\":0}"))).isEqualTo(404);
                assertThat(status(http, post(url, "chat", "{\"text\":\"旧问题\",\"revision\":0}"))).isEqualTo(404);
                assertThat(state(http, fresh.url()).path("revision").asLong()).isZero();
            }
        }
    }

    private static HttpRequest.Builder post(URI url, String route, String json) {
        return HttpRequest.newBuilder(url.resolve(route)).header("Origin", "http://" + url.getAuthority())
                .header("Content-Type", "application/json; charset=utf-8").header("X-Nami-Inspector", "1")
                .POST(HttpRequest.BodyPublishers.ofString(json));
    }

    private static int status(HttpClient http, HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static JsonNode state(HttpClient http, URI url) throws Exception {
        var response = http.send(HttpRequest.newBuilder(url.resolve("state")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return Json.parse(response.body());
    }

    private static JsonNode readState(BufferedReader reader) throws IOException {
        assertThat(reader.readLine()).isEqualTo("event: state");
        String data = reader.readLine();
        assertThat(data).startsWith("data: ");
        assertThat(reader.readLine()).isEmpty();
        return Json.parse(data.substring(6));
    }

    private static ObjectNode event(String type, long requestId) {
        return Json.mapper().createObjectNode().put("type", type).put("requestId", requestId);
    }

    private BufferedReader connect(HttpClient http, LiveInspector panel, String lastId) throws Exception {
        var get = HttpRequest.newBuilder(panel.url().resolve("events"))
                .header("Origin", "http://" + panel.url().getAuthority());
        if (lastId != null) get.header("Last-Event-ID", lastId);
        var response = http.send(get.build(), HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        assertThat(reader.readLine()).isEqualTo(": connected");
        assertThat(reader.readLine()).isEmpty();
        return reader;
    }

    private JsonNode read(BufferedReader reader, int id) throws IOException {
        assertThat(reader.readLine()).isEqualTo("id: " + id);
        String data = reader.readLine();
        assertThat(data).startsWith("data: ");
        assertThat(reader.readLine()).isEmpty();
        return Json.parse(data.substring(6));
    }
}
