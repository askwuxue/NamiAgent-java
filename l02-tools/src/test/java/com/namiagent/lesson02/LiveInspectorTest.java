package com.namiagent.lesson02;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;

@Timeout(10)
class LiveInspectorTest {
    private static final String KEY = "local-test-credential";

    @Test
    void onlyServesTheSessionPageAndReadOnlyStreamOnLoopback() throws IOException, InterruptedException {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(KEY)) {
            URI url = panel.url();
            assertThat(url.getHost()).isEqualTo("127.0.0.1");
            var page = http.send(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(page.statusCode()).isEqualTo(200);
            assertThat(page.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(page.body()).contains("EventSource", "messages", "tools").doesNotContain(KEY);
            var forbidden = HttpRequest.newBuilder(url.resolve("events")).header("Origin", "https://example.org");
            var post = HttpRequest.newBuilder(url).POST(HttpRequest.BodyPublishers.noBody());
            assertThat(http.send(forbidden.build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
            assertThat(http.send(post.build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(405);
            for (String other : new String[]{"/", "/events", "other"}) {
                var get = HttpRequest.newBuilder(url.resolve(other)).build();
                assertThat(http.send(get, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
            }
        }
    }

    @Test
    void twoLiveReadersReconnectOrRefreshWithoutRepeatingTheLastEvent() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(KEY)) {
            try (var first = connect(http, panel, null); var second = connect(http, panel, null)) {
                panel.publish(LiveOutput.event("turn_start").put("text", "问题\n" + KEY));
                assertThat(read(first, 1).path("text").asString()).isEqualTo("问题\n[REDACTED]");
                assertThat(read(second, 1).path("type").asString()).isEqualTo("turn_start");
                panel.publish(LiveOutput.event("delta").put("text", "回答"));
                assertThat(read(first, 2).path("text").asString()).isEqualTo("回答");
            }
            try (var resume = connect(http, panel, "1"); var refresh = connect(http, panel, null)) {
                assertThat(read(resume, 2).path("text").asString()).isEqualTo("回答");
                assertThat(read(refresh, 1).path("type").asString()).isEqualTo("turn_start");
                assertThat(read(refresh, 2).path("text").asString()).isEqualTo("回答");
                panel.publish(LiveOutput.event("done").put("text", "回答"));
                assertThat(read(resume, 3).path("type").asString()).isEqualTo("done");
            }
        }
    }

    @Test
    void shortPlaceholderKeyDoesNotCorruptNumbersInEvents() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector("1")) {
            panel.publish(LiveOutput.event("turn_start").put("turn", 1).put("text", "第 1 次"));
            try (var connection = connect(http, panel, null)) {
                JsonNode question = read(connection, 1);
                assertThat(question.path("turn").asInt()).isEqualTo(1);
                assertThat(question.path("text").asString()).isEqualTo("第 1 次");
            }
        }
    }

    @Test
    void expiredCursorResetsAtTheStartOfAWholeTurn() throws Exception {
        try (var http = HttpClient.newHttpClient(); var panel = new LiveInspector(KEY)) {
            for (int turn = 1; turn <= 12; turn++) {
                panel.publish(LiveOutput.event("turn_start").put("turn", turn));
                panel.publish(LiveOutput.event("done").put("turn", turn));
            }
            try (var resume = connect(http, panel, "1"); var refresh = connect(http, panel, null)) {
                assertThat(read(resume, 4).path("type").asString()).isEqualTo("reset");
                assertThat(read(resume, 5).path("turn").asInt()).isEqualTo(3);
                assertThat(read(refresh, 5).path("type").asString()).isEqualTo("turn_start");
            }
        }
    }

    private BufferedReader connect(HttpClient http, LiveInspector panel, String lastId) throws Exception {
        var get = HttpRequest.newBuilder(panel.url().resolve("events"));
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
        assertThat(data).startsWith("data: ").doesNotContain(KEY);
        assertThat(reader.readLine()).isEmpty();
        return Json.parse(data.substring(6));
    }
}
