package com.namiagent.inspector;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.namiagent.common.Json;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;

/** 统一入口和单课面板共用同一套本机请求限制。拒绝请求时已返回状态码。 */
public final class PanelHttp {
    private PanelHttp() {}

    private static final int MAX_BODY = 64 * 1024;
    private static final ObjectReader INPUT = Json.mapper().reader()
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public static String route(HttpExchange exchange, URI url) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Cache-Control", "no-store");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; "
                + "style-src 'unsafe-inline'; img-src data:; connect-src 'self'; frame-ancestors 'none'");
        URI uri = exchange.getRequestURI();
        var requestHeaders = exchange.getRequestHeaders();
        String origin = "http://" + url.getAuthority();
        if (!List.of(url.getAuthority()).equals(requestHeaders.get("Host"))
                || (requestHeaders.containsKey("Origin") && !List.of(origin).equals(requestHeaders.get("Origin")))
                || "cross-site".equals(requestHeaders.getFirst("Sec-Fetch-Site"))) {
            exchange.sendResponseHeaders(403, -1);
            return null;
        }
        if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || !uri.getRawPath().startsWith(url.getPath())) {
            exchange.sendResponseHeaders(404, -1);
            return null;
        }
        return uri.getRawPath().substring(url.getPath().length());
    }

    public static JsonNode body(HttpExchange exchange) throws IOException {
        var headers = exchange.getRequestHeaders();
        // route 已匹配 Host 和所有提供的 Origin。写请求还必须有 Origin 与页面专用头。
        if (!headers.containsKey("Origin") || !List.of("1").equals(headers.get("X-Nami-Inspector"))) {
            exchange.sendResponseHeaders(403, -1);
            return null;
        }
        var types = headers.get("Content-Type");
        if (types == null || types.size() != 1 || headers.containsKey("Content-Encoding")
                || !types.getFirst().matches("(?i)application/json(?:\\s*;\\s*charset=utf-8)?")) {
            exchange.sendResponseHeaders(415, -1);
            return null;
        }
        byte[] content = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (content.length > MAX_BODY) {
            exchange.sendResponseHeaders(413, -1);
            return null;
        }
        try {
            JsonNode body = INPUT.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString());
            if (body == null || !body.isObject()) throw new IllegalArgumentException();
            return body;
        } catch (CharacterCodingException | JacksonException | IllegalArgumentException invalid) {
            exchange.sendResponseHeaders(400, -1);
            return null;
        }
    }

    public static long number(JsonNode body, String field) {
        var value = body.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new IllegalArgumentException();
        }
        return value.asLong();
    }
}
