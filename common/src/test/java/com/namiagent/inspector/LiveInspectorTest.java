package com.namiagent.inspector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.common.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
            assertThat(page.body()).contains("EventSource", "messages", "tools");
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
