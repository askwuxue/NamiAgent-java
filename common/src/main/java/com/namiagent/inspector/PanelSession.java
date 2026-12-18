package com.namiagent.inspector;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.namiagent.common.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 一个课程实例的输入、快照及近期 SSE 事件。独立入口和统一入口共用，不创建监听器。 */
public class PanelSession implements AutoCloseable {
    private static final int MAX_FINISHED = 10;
    private static final int HISTORY_BYTES = 8 * 1024 * 1024;
    private static final byte[] PING = ": ping\n\n".getBytes(UTF_8);

    private static final byte[] READ_ONLY = "{\"enabled\":false}".getBytes(UTF_8);
    private static final byte[] OK = "{\"ok\":true}".getBytes(UTF_8);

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
    private volatile boolean closed;
    private volatile BrowserInput input;
    // 只保留最新脱敏快照。它不占用 SSE 历史序号，也不随历史回放。
    private volatile byte[] state;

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

    public byte[] state() {
        byte[] snapshot = state;
        return (snapshot == null ? READ_ONLY : snapshot).clone();
    }

    public boolean idle(long revision) {
        return !closed && input != null && input.idle(revision);
    }

    BrowserInput input() {
        return input;
    }

    public record Reply(int statusCode, byte[] body) {}

    /** 仅处理课程交互。退出属于外层入口，不能经由课程路由触发。 */
    public Reply post(String route, JsonNode body) {
        if (input == null) return new Reply(404, new byte[0]);
        if (closed) return new Reply(409, new byte[0]);
        try {
            if (!body.isObject()) throw new IllegalArgumentException();
            switch (route) {
                case "chat" -> {
                    if (body.size() != 2 || !body.path("text").isString()) throw new IllegalArgumentException();
                    long version = input.submit(PanelHttp.number(body, "revision"), body.path("text").asString());
                    if (version >= 0) return new Reply(202, ("{\"revision\":" + version + "}").getBytes(UTF_8));
                }
                case "confirm" -> {
                    if (body.size() != (body.has("note") ? 3 : 2)
                            || !body.path("id").isString() || !body.path("answer").isString()
                            || (body.has("note") && !body.path("note").isString())) throw new IllegalArgumentException();
                    if (input.confirm(body.path("id").asString(), body.path("answer").asString(),
                            body.path("note").asString(""))) return new Reply(200, OK.clone());
                }
                default -> { return new Reply(404, new byte[0]); }
            }
            return new Reply(409, new byte[0]);
        } catch (IllegalArgumentException invalid) {
            return new Reply(400, new byte[0]);
        }
    }

    public Subscription subscribe(String lastEventId) {
        try {
            return new Subscription(lastEventId == null ? null : Long.valueOf(lastEventId));
        } catch (NumberFormatException ignored) {
            return new Subscription(-1L); // 无效游标也要先重置视图。
        }
    }

    /** 每个浏览器连接独享游标。切课时只取消订阅，保留本课的输入和历史。 */
    public final class Subscription implements AutoCloseable {
        private Long cursor;
        private volatile boolean cancelled;

        private Subscription(Long cursor) {
            this.cursor = cursor;
        }

        public void stream(OutputStream out) throws IOException {
            if (cancelled || closed) return;
            out.write(": connected\n\n".getBytes(UTF_8));
            out.flush();
            byte[] seen = null;
            try {
                while (true) {
                    Snapshot snapshot = after(this, cursor, seen);
                    if (snapshot == null) return;
                    // 只在锁外执行网络 IO。慢浏览器不会挡住模型线程和其他读者。
                    if (snapshot.state() != seen) {
                        seen = snapshot.state();
                        out.write("event: state\ndata: ".getBytes(UTF_8));
                        out.write(seen);
                        out.write("\n\n".getBytes(UTF_8));
                    }
                    for (byte[] frame : snapshot.data()) {
                        if (cancelled || closed) return;
                        out.write(frame);
                    }
                    out.flush();
                    cursor = snapshot.lastId();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void close() {
            synchronized (PanelSession.this) {
                cancelled = true;
                PanelSession.this.notifyAll();
            }
        }
    }

    private record Snapshot(long lastId, List<byte[]> data, byte[] state) {}

    private synchronized Snapshot after(Subscription reader, Long cursor, byte[] seen)
            throws InterruptedException {
        if (cursor == null && frames.isEmpty()) cursor = lastId;
        // 其他订阅被取消也会唤醒这里。重新检查条件，不向仍在等待的页面额外发送帧。
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!closed && !reader.cancelled && cursor != null && cursor == lastId && seen == state) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        if (closed || reader.cancelled) return null;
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
    }
}
