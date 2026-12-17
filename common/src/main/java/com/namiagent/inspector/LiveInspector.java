package com.namiagent.inspector;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.namiagent.common.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.UnaryOperator;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.node.ObjectNode;

/** 本机面板。默认只读，只有课程入口能在公布链接前开启交互。 */
public final class LiveInspector implements AutoCloseable {
    private static final int MAX_FINISHED = 10;
    private static final int HISTORY_BYTES = 8 * 1024 * 1024;
    private static final byte[] PING = ": ping\n\n".getBytes(UTF_8);

    private static final int MAX_BODY = 64 * 1024;
    private static final byte[] READ_ONLY = "{\"enabled\":false}".getBytes(UTF_8);
    private static final byte[] OK = "{\"ok\":true}".getBytes(UTF_8);
    private static final ObjectReader INPUT = Json.mapper().reader()
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final HttpServer server;
    private final ExecutorService workers;
    private final URI url;
    private final byte[] page;

    // 每组按轮次或单次请求保留。不同组的 SSE 序号可能交错，淘汰后留下空洞。
    private static final class Group {
        final long turn;
        final List<Long> requests = new ArrayList<>();
        final List<Long> ids = new ArrayList<>();
        boolean finished;

        Group(long turn) {
            this.turn = turn;
        }
    }

    private final Map<Long, Group> turns = new HashMap<>();
    private final Map<Long, Group> requests = new HashMap<>();
    private final ArrayDeque<Group> finished = new ArrayDeque<>();
    private final TreeMap<Long, byte[]> frames = new TreeMap<>();
    private long lastId;
    private long evictedThrough;
    private long bytes;
    private boolean closed;
    private volatile BrowserInput input;
    // 只保留最新脱敏快照。它不占用 SSE 历史序号，也不随历史回放。
    private volatile byte[] state;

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

    public synchronized BrowserInput enableInput(int lesson, UnaryOperator<ObjectNode> sanitize) {
        if (closed || input != null) throw new IllegalStateException("面板已关闭或输入已启用");
        input = new BrowserInput(lesson, 120_000, snapshot ->
                replaceState(Json.stringify(sanitize.apply(snapshot)).getBytes(UTF_8)));
        return input;
    }

    private synchronized void replaceState(byte[] snapshot) {
        if (closed) return;
        state = snapshot;
        notifyAll();
    }

    public synchronized boolean contains(long requestId) {
        return requests.containsKey(requestId);
    }

    public void publish(ObjectNode event) {
        append(event.path("type").asString(""), event.path("turn").asLong(0),
                event.path("requestId").asLong(0), Json.stringify(event));
    }

    private synchronized void append(String type, long turn, long requestId, String data) {
        if (closed) return;
        Group group;
        if (type.equals("turn_start")) {
            group = new Group(turn);
            turns.put(turn, group);
        } else if (turn > 0) {
            group = turns.get(turn);
        } else if (type.equals("request")) {
            group = new Group(0);
        } else {
            group = requests.get(requestId);
        }
        // 回传可能比请求晚很多。已淘汰的请求不再追加孤立记录。
        if (group == null || (group.finished && !type.equals("tool_return"))) return;
        if (type.equals("request")) {
            group.requests.add(requestId);
            requests.put(requestId, group);
        }
        long id = ++lastId;
        byte[] frame = frame(id, data);
        frames.put(id, frame);
        group.ids.add(id);
        bytes += frame.length;
        if (type.equals("error") || type.equals(turn > 0 ? "done" : "response")) {
            group.finished = true;
            finished.addLast(group);
        }
        // 进行中的组不入淘汰队列。到达终态后再按整组执行数量和字节上限。
        while (!finished.isEmpty() && (finished.size() > MAX_FINISHED || bytes > HISTORY_BYTES)) {
            Group expired = finished.removeFirst();
            if (expired.turn > 0) turns.remove(expired.turn);
            expired.requests.forEach(requests::remove);
            for (long expiredId : expired.ids) bytes -= frames.remove(expiredId).length;
            evictedThrough = Math.max(evictedThrough, expired.ids.getLast());
        }
        notifyAll();
    }

    private static byte[] frame(long id, String data) {
        return ("id: " + id + "\ndata: " + data + "\n\n").getBytes(UTF_8);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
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
                return;
            }
            if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !uri.getRawPath().startsWith(url.getPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            String route = uri.getRawPath().substring(url.getPath().length());
            BrowserInput browser = input;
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
                stream(exchange);
            } else if (route.equals("state")) {
                respond(exchange, 200, browser == null ? READ_ONLY : state);
            } else {
                headers.set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, page.length);
                exchange.getResponseBody().write(page);
            }
        }
    }

    private void handleInput(HttpExchange exchange, BrowserInput browser, String route) throws IOException {
        var headers = exchange.getRequestHeaders();
        // handle 已匹配 Host 和所有提供的 Origin。写请求还必须有 Origin 与页面专用头。
        if (!headers.containsKey("Origin") || !List.of("1").equals(headers.get("X-Nami-Inspector"))) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }
        var types = headers.get("Content-Type");
        if (types == null || types.size() != 1 || headers.containsKey("Content-Encoding")
                || !types.getFirst().matches("(?i)application/json(?:\\s*;\\s*charset=utf-8)?")) {
            exchange.sendResponseHeaders(415, -1);
            return;
        }
        byte[] content = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (content.length > MAX_BODY) {
            exchange.sendResponseHeaders(413, -1);
            return;
        }
        try {
            JsonNode body = INPUT.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString());
            if (body == null || !body.isObject()) throw new IllegalArgumentException();
            switch (route) {
                case "chat" -> {
                    if (body.size() != 2 || !body.path("text").isString()) throw new IllegalArgumentException();
                    long version = browser.submit(revision(body), body.path("text").asString());
                    if (version >= 0) {
                        respond(exchange, 202, ("{\"revision\":" + version + "}").getBytes(UTF_8));
                        return;
                    }
                }
                case "confirm" -> {
                    if (body.size() != (body.has("note") ? 3 : 2)
                            || !body.path("id").isString() || !body.path("answer").isString()
                            || (body.has("note") && !body.path("note").isString())) throw new IllegalArgumentException();
                    if (browser.confirm(body.path("id").asString(), body.path("answer").asString(),
                            body.path("note").asString(""))) {
                        respond(exchange, 200, OK);
                        return;
                    }
                }
                case "stop" -> {
                    if (body.size() != 1) throw new IllegalArgumentException();
                    if (browser.beginStop(revision(body))) {
                        try {
                            respond(exchange, 200, OK);
                        } finally {
                            browser.close();
                        }
                        return;
                    }
                }
            }
            exchange.sendResponseHeaders(409, -1);
        } catch (CharacterCodingException | JacksonException | IllegalArgumentException invalid) {
            exchange.sendResponseHeaders(400, -1);
        }
    }

    private static long revision(JsonNode body) {
        var value = body.path("revision");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new IllegalArgumentException();
        }
        return value.asLong();
    }

    private static void respond(HttpExchange exchange, int code, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void stream(HttpExchange exchange) throws IOException {
        String last = exchange.getRequestHeaders().getFirst("Last-Event-ID");
        Long cursor = null;
        if (last != null) {
            try {
                cursor = Long.parseLong(last);
            } catch (NumberFormatException ignored) {
                cursor = -1L; // 无效游标也需先清空旧视图。
            }
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.sendResponseHeaders(200, 0);
        var out = exchange.getResponseBody();
        out.write(": connected\n\n".getBytes(UTF_8));
        out.flush();
        byte[] seen = null;
        try {
            while (true) {
                Snapshot snapshot = after(cursor, seen);
                if (snapshot == null) return;
                // 只在锁外执行网络 IO。慢浏览器不会挡住模型线程和其他读者。
                if (snapshot.state() != seen) {
                    seen = snapshot.state();
                    out.write("event: state\ndata: ".getBytes(UTF_8));
                    out.write(seen);
                    out.write("\n\n".getBytes(UTF_8));
                }
                for (byte[] frame : snapshot.data()) out.write(frame);
                out.flush();
                cursor = snapshot.lastId();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException disconnected) {
            // 页面关闭不影响终端或其他页面。
        }
    }

    private record Snapshot(long lastId, List<byte[]> data, byte[] state) {}

    private synchronized Snapshot after(Long cursor, byte[] seen) throws InterruptedException {
        if (cursor == null && frames.isEmpty()) cursor = lastId;
        if (!closed && cursor != null && cursor == lastId && seen == state) wait(15_000);
        if (closed) return null;
        // 只复制帧引用，同时取得这批事件的末尾序号。重放中发布的新事件会在下一批送出。
        List<byte[]> data = new ArrayList<>();
        if (cursor != null && (cursor < evictedThrough || cursor > lastId)) {
            long beforeFirst = frames.isEmpty() ? lastId : frames.firstKey() - 1;
            data.add(frame(beforeFirst, "{\"type\":\"reset\"}"));
            cursor = null;
        }
        data.addAll(cursor == null ? frames.values() : frames.tailMap(cursor, false).values());
        if (data.isEmpty() && seen == state) data.add(PING);
        return new Snapshot(lastId, data, state);
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            turns.clear();
            requests.clear();
            frames.clear();
            finished.clear();
            notifyAll();
        }
        // 不持有面板锁时再获取输入锁，避免与 publishState 的加锁顺序相反。
        if (input != null) input.close();
        workers.shutdownNow();
        server.stop(0);
    }
}
