package com.namiagent.lesson03;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.Json;
import com.namiagent.inspector.LiveInspector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

class BrowserPermissionTest {

    @Test
    void browserCanOnlyApproveWhatThisSessionAsks(@TempDir Path workspace) throws Exception {
        try (var http = HttpClient.newHttpClient();
             var pool = Executors.newVirtualThreadPerTaskExecutor();
             var panel = new LiveInspector(0)) {
            var pending = new LinkedBlockingQueue<JsonNode>();
            var browser = panel.enableInput(3, state -> {
                if (state.has("pending")) pending.add(state.path("pending"));
                return state;
            });
            URI url = panel.url();
            assertThat(post(http, url, "chat", Map.of("revision", 0, "text", "测试"))).isEqualTo(202);
            assertThat(browser.next()).isEqualTo("测试");
            var ask = Agent.browserAsk(browser);
            var perms = new PermissionManager(workspace, ask);
            var file = Json.parseObject("{\"path\":\"a.txt\",\"content\":\"正文\"}");
            var command = Json.parseObject("{\"command\":\"echo test\"}");
            var result = pool.submit(() -> {
                assertThat(perms.check("read_file", file).allowed()).isTrue();
                assertThat(perms.check("run_shell", Json.parseObject("{\"command\":\"sudo ls\"}")).allowed())
                        .isFalse();
                assertThat(perms.check("write_file", file).allowed()).isTrue();  // 本次允许
                assertThat(perms.check("write_file", file).allowed()).isTrue();  // 记住本会话
                assertThat(perms.check("write_file", file).allowed()).isTrue();  // 不再问
                assertThat(perms.check("write_file", Json.parseObject("{\"path\":\"../x\"}")).allowed())
                        .isFalse();
                var shell = perms.check("run_shell", command);
                assertThat(shell.allowed()).isFalse();
                assertThat(shell.reason()).contains("只读练习");
                return new PermissionManager(workspace, ask).check("write_file", file);
            });
            for (String answer : new String[]{"y", "a", "n", "n"}) {
                JsonNode item = pending.poll(5, TimeUnit.SECONDS);
                assertThat(item).isNotNull();
                String id = item.path("id").asString();
                if (item.path("name").asString().equals("run_shell")) {
                    assertThat(item.path("detail").asString()).contains("echo test");
                    assertThat(item.path("rememberable").asBoolean()).isFalse();
                    assertThat(post(http, url, "confirm", Map.of("id", id, "answer", "a"))).isEqualTo(400);
                } else {
                    assertThat(item.path("detail").asString()).contains("a.txt", "正文");
                    assertThat(item.path("rememberable").asBoolean()).isTrue();
                }
                assertThat(post(http, url, "confirm", Map.of("id", id, "answer", answer,
                        "note", answer.equals("n") ? "只读练习" : ""))).isEqualTo(200);
            }
            assertThat(result.get(5, TimeUnit.SECONDS).allowed()).isFalse();
        }
    }

    private static int post(HttpClient http, URI url, String path, Map<String, ?> data) throws Exception {
        var request = HttpRequest.newBuilder(url.resolve(path))
                .header("Origin", "http://" + url.getAuthority())
                .header("Content-Type", "application/json")
                .header("X-Nami-Inspector", "1")
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(data))).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
