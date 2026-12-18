package com.namiagent.common;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** 两种接收方式共用同一套地址、鉴权和请求配置。观察事件只拿到请求体。 */
final class ModelHttp {
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(120);

    final HttpClient client;
    final URI endpoint;
    final Duration timeout;
    private final String apiKey;

    ModelHttp(String apiKey, String baseUrl, Duration timeout) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey 不能为空");
        }
        String base = baseUrl == null || baseUrl.isBlank() ? OpenAiCompatibleClient.DEFAULT_BASE_URL : baseUrl.strip();
        try {
            endpoint = URI.create(base.replaceFirst("/+$", "") + "/chat/completions");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("BASE_URL 格式不正确");
        }
        this.apiKey = apiKey;
        this.timeout = timeout;
        CourseRuntime owner = CourseRuntime.current();
        client = owner == null ? newClient() : owner.modelClient();
    }

    static HttpClient newClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    HttpRequest post(String body) {
        return HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
    }
}
