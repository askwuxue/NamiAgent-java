package com.namiagent.inspector;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;

/** 独立运行课程时使用的本机 HTTP 入口。默认只读，仅由课程入口开启交互。 */
public final class LiveInspector extends PanelSession {
    private final HttpServer server;
    private final ExecutorService workers;
    private final URI url;
    private final byte[] page;

    public LiveInspector(int port) throws IOException {
        this(port, "/inspector/inspector.html");
    }

    LiveInspector(int port, String resource) throws IOException {
        try (var input = LiveInspector.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("缺少面板资源 inspector.html");
            page = input.readAllBytes();
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/" + UUID.randomUUID() + "/");
        server.createContext("/", this::handle);
        workers = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(workers);
        server.start();
    }

    public URI url() {
        return url;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String route = PanelHttp.route(exchange, url);
            if (route == null) return;
            var headers = exchange.getResponseHeaders();
            BrowserInput browser = input();
            boolean write = browser != null && List.of("chat", "confirm", "stop").contains(route);
            String method = write ? "POST" : "GET";
            if (!write && !List.of("", "events", "state").contains(route)) {
                exchange.sendResponseHeaders(404, -1);
            } else if (!method.equals(exchange.getRequestMethod())) {
                headers.set("Allow", method);
                exchange.sendResponseHeaders(405, -1);
            } else if (write) {
                handleInput(exchange, browser, route);
            } else if (route.equals("events")) {
                headers.set("Content-Type", "text/event-stream; charset=utf-8");
                exchange.sendResponseHeaders(200, 0);
                try (var events = subscribe(exchange.getRequestHeaders().getFirst("Last-Event-ID"))) {
                    events.stream(exchange.getResponseBody());
                }
            } else if (route.equals("state")) {
                respond(exchange, 200, state());
            } else {
                headers.set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, page.length);
                exchange.getResponseBody().write(page);
            }
        }
    }

    private void handleInput(HttpExchange exchange, BrowserInput browser, String route) throws IOException {
        JsonNode body = PanelHttp.body(exchange);
        if (body == null) return;
        if (!route.equals("stop")) {
            var result = post(route, body);
            respond(exchange, result.statusCode(), result.body());
            return;
        }
        try {
            if (body.size() != 1) throw new IllegalArgumentException();
            if (!browser.beginStop(PanelHttp.number(body, "revision"))) {
                exchange.sendResponseHeaders(409, -1);
                return;
            }
            try {
                respond(exchange, 200, "{\"ok\":true}".getBytes(UTF_8));
            } finally {
                browser.close();
            }
        } catch (IllegalArgumentException invalid) {
            exchange.sendResponseHeaders(400, -1);
        }
    }

    private static void respond(HttpExchange exchange, int code, byte[] bytes) throws IOException {
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(code, -1);
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        super.close();
        workers.shutdownNow();
        server.stop(0);
    }
}
