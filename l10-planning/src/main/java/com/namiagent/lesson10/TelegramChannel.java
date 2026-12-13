package com.namiagent.lesson10;

import com.namiagent.common.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Telegram 渠道（对应 lessons/lesson-10/telegram.py 的 Telegram 类）：
 * getUpdates 长轮询收消息（不需要公网 IP），sendMessage 发消息（超 4000 字自动分段）。
 *
 * <p>长轮询：请求里带上 timeout=N，服务端会挂住连接直到有新消息或 N 秒到期，
 * 比自己每隔一秒问一次“有了吗”省请求也省延迟。offset 记录“已读位置”，
 * 每收到一条 update 就 offset = update_id + 1 确认，下次服务端不再重复下发。
 */
public final class TelegramChannel implements ChatChannel {

    /** Telegram 单条上限 4096，留点余量。 */
    public static final int MAX_LEN = 4000;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private final String base;
    private final long timeoutSeconds;
    private long offset;
    /** 等待确认期间收到的“别的消息”，稍后处理。 */
    private final Deque<Incoming> pending = new ArrayDeque<>();

    public TelegramChannel(String token) {
        this(token, 30);
    }

    public TelegramChannel(String token, long timeoutSeconds) {
        this.base = "https://api.telegram.org/bot" + token + "/";
        this.timeoutSeconds = timeoutSeconds;
    }

    /** 对应原版 _call：POST JSON，检查 ok 字段，返回 result。 */
    private JsonNode call(String method, ObjectNode params) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + method))
                .timeout(Duration.ofSeconds(timeoutSeconds + 10))   // 比轮询长 10 秒，防止客户端先掐断
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(params), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode body = Json.parse(response.body());
        if (response.statusCode() < 200 || response.statusCode() >= 300
                || !body.path("ok").asBoolean(false)) {
            throw new IOException("Telegram API 错误 (HTTP " + response.statusCode() + ")："
                    + truncate(body.toString(), 300));
        }
        return body.path("result");
    }

    @Override
    public List<Incoming> fetch(Long timeoutSeconds) throws IOException, InterruptedException {
        long timeout = timeoutSeconds != null ? timeoutSeconds : this.timeoutSeconds;
        ObjectNode params = Json.mapper().createObjectNode();
        params.put("offset", offset);
        params.put("timeout", timeout);
        JsonNode updates = call("getUpdates", params);

        List<Incoming> out = new ArrayList<>();
        for (JsonNode u : updates) {
            offset = u.path("update_id").asLong() + 1;   // 确认已收到，下次不再返回
            JsonNode m = u.path("message");
            if (m.isObject() && m.path("text").isString()
                    && "private".equals(m.path("chat").path("type").asString())) {
                out.add(new Incoming(
                        m.path("chat").path("id").asLong(),
                        m.path("from").path("id").asLong(),
                        m.path("text").asString()));
            }
        }
        return out;
    }

    @Override
    public List<Incoming> poll(Long timeoutSeconds) throws IOException, InterruptedException {
        if (!pending.isEmpty()) {
            List<Incoming> out = new ArrayList<>(pending);
            pending.clear();
            return out;
        }
        return fetch(timeoutSeconds);
    }

    @Override
    public void buffer(Incoming message) {
        pending.add(message);
    }

    @Override
    public void send(long chatId, String text) throws IOException, InterruptedException {
        if (text == null || text.isEmpty()) {
            text = "（空回复）";
        }
        for (int i = 0; i < text.length(); i += MAX_LEN) {
            ObjectNode params = Json.mapper().createObjectNode();
            params.put("chat_id", chatId);
            params.put("text", text.substring(i, Math.min(text.length(), i + MAX_LEN)));
            call("sendMessage", params);
        }
    }

    private static String truncate(String text, int limit) {
        return text.length() <= limit ? text : text.substring(0, limit);
    }
}
