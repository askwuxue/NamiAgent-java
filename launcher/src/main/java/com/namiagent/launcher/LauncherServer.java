package com.namiagent.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.namiagent.common.Json;
import com.namiagent.inspector.PanelHttp;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** 唯一对浏览器开放的本机入口。课程面板直接通过内存访问。 */
final class LauncherServer implements AutoCloseable {
    private static final Pattern COURSE = Pattern.compile(
            "course/([1-9][0-9]{0,18})/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})/(state|events|chat|confirm)");
    private final CourseHub hub;
    private final HttpServer server;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final CountDownLatch quit = new CountDownLatch(1);
    private final URI url;
    private final byte[] page;
    private boolean closed;

    LauncherServer(int port, CourseHub hub) throws IOException {
        this.hub = hub;
        try (var file = LauncherServer.class.getResourceAsStream("/inspector/inspector.html")) {
            if (file == null) throw new IOException("面板资源缺失");
            page = new String(file.readAllBytes(), UTF_8)
                    .replace("data-launcher=\"false\"", "data-launcher=\"true\"").getBytes(UTF_8);
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/" + UUID.randomUUID() + "/");
        server.createContext("/", this::handle);
        server.setExecutor(workers);
        server.start();
    }

    URI url() { return url; }

    void awaitStop() throws InterruptedException { quit.await(); }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                String route = PanelHttp.route(exchange, url);
                if (route == null) return;
                route(exchange, route);
            } catch (CourseHub.Conflict stale) {
                exchange.sendResponseHeaders(409, -1);
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                exchange.sendResponseHeaders(400, -1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException unavailable) {
                // 已发出的 SSE 连接断开只结束本次订阅。内部错误不得带出路径或配置原文。
                if (exchange.getResponseCode() == -1) exchange.sendResponseHeaders(503, -1);
            }
        }
    }

    private void route(HttpExchange exchange, String route) throws IOException, InterruptedException {
        var match = COURSE.matcher(route);
        String action = match.matches() ? match.group(3) : route;
        String method = switch (action) {
            case "", "catalog", "changes" -> "GET";
            case "select", "stop" -> "POST";
            case "state", "events" -> match.matches() ? "GET" : null;
            case "chat", "confirm" -> match.matches() ? "POST" : null;
            default -> null;
        };
        if (method == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        if (!exchange.getRequestMethod().equals(method)) {
            exchange.getResponseHeaders().set("Allow", method);
            exchange.sendResponseHeaders(405, -1);
            return;
        }
        JsonNode body = null;
        if (method.equals("POST")) {
            body = PanelHttp.body(exchange);
            if (body == null) return;
        }
        switch (action) {
            case "" -> reply(exchange, 200, "text/html", page);
            case "catalog" -> json(exchange, hub.catalog());
            case "changes" -> changes(exchange);
            case "select", "stop" -> change(exchange, action, body);
            default -> {
                var expected = new CourseHub.Selection(Long.parseLong(match.group(1)), match.group(2));
                switch (action) {
                    case "state" -> reply(exchange, 200, "application/json", hub.state(expected));
                    case "events" -> events(exchange, expected);
                    case "chat", "confirm" -> {
                        var result = hub.submit(expected, action, body);
                        reply(exchange, result.statusCode(), "application/json", result.body());
                    }
                }
            }
        }
    }

    private void change(HttpExchange exchange, String action, JsonNode body) throws IOException {
        boolean stop = action.equals("stop");
        if (body.size() != (stop ? 3 : 4) || !body.path("instance").isString()) throw new IllegalArgumentException();
        var expected = new CourseHub.Selection(PanelHttp.number(body, "version"), body.path("instance").asString());
        long revision = PanelHttp.number(body, "revision");
        if (stop) {
            hub.beginStop(expected, revision);
            try {
                json(exchange, "{\"ok\":true}");
            } finally {
                quit.countDown();
            }
        } else {
            int lesson = Math.toIntExact(PanelHttp.number(body, "lesson"));
            json(exchange, hub.select(expected, revision, Course.of(lesson)));
        }
    }

    private static void json(HttpExchange exchange, String text) throws IOException {
        reply(exchange, 200, "application/json", text.getBytes(UTF_8));
    }

    private static void reply(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (var out = exchange.getResponseBody()) { out.write(body); }
        }
    }

    private static void stream(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.sendResponseHeaders(200, 0);
    }

    private void changes(HttpExchange exchange) throws IOException, InterruptedException {
        stream(exchange);
        String previous = null;
        var out = exchange.getResponseBody();
        while (quit.getCount() > 0) {
            String next = hub.after(previous);
            out.write((next == previous ? ": ping\n\n" : "data: " + next + "\n\n").getBytes(UTF_8));
            out.flush();
            previous = next;
        }
    }

    private void events(HttpExchange exchange, CourseHub.Selection expected) throws IOException {
        var events = hub.subscribe(expected, exchange.getRequestHeaders().getFirst("Last-Event-ID"));
        try (events) {
            stream(exchange);
            events.stream(exchange.getResponseBody());
        } finally {
            hub.unsubscribe(events);
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        quit.countDown();
        server.stop(0);
        workers.shutdownNow();
        try {
            workers.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            hub.close();
        }
    }
}
