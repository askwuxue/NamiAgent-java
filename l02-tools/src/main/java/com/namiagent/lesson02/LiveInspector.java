package com.namiagent.lesson02;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.namiagent.common.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.node.ObjectNode;

/** 第 2 课的只读面板。每个浏览器单独读取事件，Agent 线程不等待浏览器或网络写入。 */
final class LiveInspector implements AutoCloseable {
    private static final int MAX_TURNS = 10;
    private static final int HISTORY_BYTES = 8 * 1024 * 1024;
    private static final byte[] PING = ": ping\n\n".getBytes(UTF_8);

    private final HttpServer server;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final URI url;
    private final byte[] page;
    private final String apiKey;

    // 同一个事件只保存一份。浏览器用 SSE 的 Last-Event-ID 从自己的位置继续读。
    private final List<byte[]> frames = new ArrayList<>();
    private final ArrayDeque<Long> starts = new ArrayDeque<>();
    private long firstId = 1;
    private long bytes;
    private boolean closed;

    LiveInspector(String apiKey) throws IOException {
        this.apiKey = apiKey;
        try (var input = LiveInspector.class.getResourceAsStream("/lesson02/inspector.html")) {
            if (input == null) throw new IOException("缺少面板资源 inspector.html");
            page = input.readAllBytes();
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/" + UUID.randomUUID() + "/");
        server.createContext("/", this::handle);
        server.setExecutor(workers);
        server.start();
    }

    URI url() {
        return url;
    }

    void publish(ObjectNode event) {
        // 不记录请求头。工具输出或错误信息中若包含当前密钥，也不把它原样放进浏览器。
        String data = Json.stringify(event);
        // 本地兼容端常用 "x" 或 "1" 作为占位密钥，直接全局替换会损坏 JSON 的键或数字。
        if (apiKey.length() >= 12) data = data.replace(apiKey, "[REDACTED]");
        append(data, "turn_start".equals(event.path("type").asString("")));
    }

    private synchronized void append(String data, boolean newTurn) {
        long id = firstId + frames.size();
        if (newTurn) starts.addLast(id);
        byte[] frame = ("id: " + id + "\ndata: " + data + "\n\n").getBytes(UTF_8);
        frames.add(frame);
        bytes += frame.length;

        // 始终保留完整的当前轮，避免刷新后收到没有对应请求的半截回答。
        while (starts.size() > 1 && (starts.size() > MAX_TURNS || bytes > HISTORY_BYTES)) {
            starts.removeFirst();
            int count = (int) (starts.getFirst() - firstId);
            List<byte[]> expired = frames.subList(0, count);
            for (byte[] item : expired) bytes -= item.length;
            expired.clear();
            firstId += count;
        }
        notifyAll();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; "
                    + "style-src 'unsafe-inline'; img-src data:; connect-src 'self'; frame-ancestors 'none'");
            String path = exchange.getRequestURI().getRawPath();
            String origin = exchange.getRequestHeaders().getFirst("Origin");
            if (!url.getAuthority().equals(exchange.getRequestHeaders().getFirst("Host"))
                    || (origin != null && !origin.equals("http://" + url.getAuthority()))) {
                exchange.sendResponseHeaders(403, -1);
            } else if (!"GET".equals(exchange.getRequestMethod())) {
                headers.set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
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
        long cursor = 0;
        if (last != null) {
            try {
                cursor = Long.parseLong(last);
            } catch (NumberFormatException ignored) {
                // 无效游标按首次访问处理。
            }
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.sendResponseHeaders(200, 0);
        var out = exchange.getResponseBody();
        out.write(": connected\n\n".getBytes(UTF_8));
        out.flush();
        try {
            while (true) {
                Frame next = after(cursor);
                if (next == null) return;
                out.write(next.data());
                out.flush();
                cursor = next.id();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException disconnected) {
            // 页面关闭不影响终端或其它页面。
        }
    }

    private record Frame(long id, byte[] data) {}

    private synchronized Frame after(long cursor) throws InterruptedException {
        if (cursor == 0) cursor = firstId - 1;
        if (!closed && cursor == firstId + frames.size() - 1) wait(15_000);
        if (closed) return null;
        long index = cursor + 1 - firstId;
        if (index < 0 || index > frames.size()) {
            // 离线太久，缓存已滚动。先清空旧视图，再从仍保留的整轮开始。
            long id = firstId - 1;
            return new Frame(id, ("id: " + id + "\ndata: {\"type\":\"reset\"}\n\n").getBytes(UTF_8));
        }
        if (index == frames.size()) return new Frame(cursor, PING);
        return new Frame(cursor + 1, frames.get((int) index));
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            notifyAll();
        }
        server.stop(0);
        workers.shutdownNow();
    }
}
