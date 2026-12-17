package com.namiagent.inspector;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.namiagent.common.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.node.ObjectNode;

/** 本机只读面板。每个浏览器独立读取已经脱敏的观察事件。 */
public final class LiveInspector implements AutoCloseable {
    private static final int MAX_FINISHED = 10;
    private static final int HISTORY_BYTES = 8 * 1024 * 1024;
    private static final byte[] PING = ": ping\n\n".getBytes(UTF_8);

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
            String path = uri.getRawPath();
            var requestHeaders = exchange.getRequestHeaders();
            String origin = requestHeaders.getFirst("Origin");
            if (!url.getAuthority().equals(requestHeaders.getFirst("Host"))
                    || (origin != null && !origin.equals("http://" + url.getAuthority()))
                    || "cross-site".equals(requestHeaders.getFirst("Sec-Fetch-Site"))) {
                exchange.sendResponseHeaders(403, -1);
            } else if (!"GET".equals(exchange.getRequestMethod())) {
                headers.set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
            } else if (uri.isAbsolute() || uri.getRawQuery() != null) {
                exchange.sendResponseHeaders(404, -1);
            } else if (path.equals(url.getPath())) {
                headers.set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, page.length);
                exchange.getResponseBody().write(page);
            } else if (path.equals(url.getPath() + "events")) {
                stream(exchange);
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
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
        try {
            while (true) {
                Snapshot snapshot = after(cursor);
                if (snapshot == null) return;
                // 只在锁外执行网络 IO。慢浏览器不会挡住模型线程和其他读者。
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

    private record Snapshot(long lastId, List<byte[]> data) {}

    private synchronized Snapshot after(Long cursor) throws InterruptedException {
        if (cursor == null && frames.isEmpty()) cursor = lastId;
        if (!closed && cursor != null && cursor == lastId) wait(15_000);
        if (closed) return null;
        // 只复制帧引用，同时取得这批事件的末尾序号。重放中发布的新事件会在下一批送出。
        List<byte[]> data = new ArrayList<>();
        if (cursor != null && (cursor < evictedThrough || cursor > lastId)) {
            long beforeFirst = frames.isEmpty() ? lastId : frames.firstKey() - 1;
            data.add(frame(beforeFirst, "{\"type\":\"reset\"}"));
            cursor = null;
        }
        data.addAll(cursor == null ? frames.values() : frames.tailMap(cursor, false).values());
        if (data.isEmpty()) data.add(PING);
        return new Snapshot(lastId, data);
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
        workers.shutdownNow();
        server.stop(0);
    }
}
