package com.namiagent.inspector;

import com.namiagent.common.Json;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/**
 * 一次本机课程的输入。锁只保护当前轮次和决定。HTTP 线程提交，课程线程取走后在锁外运行。
 * 每次状态变化向面板交付一份新快照，面板只唤醒读者，不在这里写网络。
 */
public final class BrowserInput {
    public record Reply(String answer, String note) {}

    private static final class Pending {
        final String id = UUID.randomUUID().toString();
        final String name;
        final String detail;
        final boolean rememberable;
        final long expiresAt;
        final long deadline;
        Reply reply;

        Pending(String name, String detail, boolean rememberable, long timeoutMillis) {
            this.name = name;
            this.detail = detail;
            this.rememberable = rememberable;
            // 页面显示绝对时间，实际等待按单调时钟计时，刷新或修改系统时间不能续期。
            expiresAt = System.currentTimeMillis() + timeoutMillis;
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        }
    }

    private final int lesson;
    private final long timeoutMillis;
    private final Consumer<ObjectNode> publish;
    private long revision;
    private long round;
    private String text = "";
    private String answer = "";
    private String error = "";
    private boolean unread;
    private boolean busy;
    private boolean stopping;
    private boolean closed;
    private Pending pending;

    BrowserInput(int lesson, long timeoutMillis, Consumer<ObjectNode> publish) {
        this.lesson = lesson;
        this.timeoutMillis = timeoutMillis;
        this.publish = publish;
        publishState();
    }

    public synchronized long round() {
        return round;
    }

    synchronized boolean idle(long expected) {
        return !closed && !stopping && !busy && pending == null && revision == expected;
    }

    /** 返回本次受理的版本，-1 表示状态已变化。问题不排队。 */
    synchronized long submit(long expected, String question) {
        // 浏览器 trim 也把不换行空格和 BOM 视为空白。仅用于校验，原文仍整段传给课程。
        if (question.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || c == 0xfeff)) {
            throw new IllegalArgumentException();
        }
        if (!idle(expected)) return -1;
        text = question;
        answer = error = "";
        round++;
        busy = unread = true;
        changed();
        return revision;
    }

    /** 只交给课程一次。收到退出响应并结束服务时返回 null。 */
    public synchronized String next() throws InterruptedException {
        while (!closed && !unread) wait();
        if (closed) return null;
        unread = false;
        return text;
    }

    /** 仅课程主循环可结束本轮，调用方先完成保存或记录保存失败。 */
    public synchronized void finish(String answer, String error) {
        if (closed || !busy || unread) return;
        this.answer = answer == null ? "" : answer;
        this.error = error == null ? "" : error;
        busy = false;
        pending = null;
        changed();
    }

    /** 即使有并发子任务，也只能有一个待确认项。每个等待者只读取自己那一项的决定。 */
    public synchronized Reply ask(String name, String detail, boolean rememberable) {
        long currentRound = round;
        Pending mine = null;
        try {
            while (pending != null && round == currentRound && !closed) wait();
            if (closed || !busy || unread || round != currentRound || Thread.currentThread().isInterrupted()) {
                return new Reply("n", "当前操作已取消");
            }
            mine = new Pending(name, detail, rememberable, timeoutMillis);
            pending = mine;
            changed();
            while (pending == mine) {
                long remaining = mine.deadline - System.nanoTime();
                if (remaining <= 0) return new Reply("n", "等待确认超时");
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            if (closed || !busy || round != currentRound || Thread.currentThread().isInterrupted()) {
                return new Reply("n", "当前操作已取消");
            }
            return mine.reply;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Reply("n", "等待确认被中断");
        } finally {
            if (mine != null && pending == mine) {
                pending = null;
                changed();
            }
        }
    }

    synchronized boolean confirm(String id, String choice, String note) {
        if (pending == null || !pending.id.equals(id) || pending.deadline - System.nanoTime() <= 0) return false;
        if (!(choice.equals("y") || choice.equals("n") || (choice.equals("a") && pending.rememberable))) {
            throw new IllegalArgumentException();
        }
        pending.reply = new Reply(choice, choice.equals("n") && lesson != 1 ? note : "");
        pending = null;
        changed();
        return true;
    }

    /** 先封住新提交。HTTP 响应发完才由 close 唤醒 next，避免入口线程提前关掉连接。 */
    synchronized boolean beginStop(long expected) {
        if (!idle(expected)) return false;
        stopping = true;
        return true;
    }

    synchronized void close() {
        closed = true;
        pending = null;
        notifyAll();
    }

    private void changed() {
        revision++;
        publishState();
        notifyAll();
    }

    private void publishState() {
        ObjectNode state = Json.mapper().createObjectNode().put("enabled", true).put("lesson", lesson)
                .put("revision", revision).put("round", round).put("busy", busy)
                .put("text", text).put("answer", answer).put("error", error);
        if (pending != null) {
            state.putObject("pending").put("id", pending.id).put("name", pending.name)
                    .put("detail", pending.detail).put("rememberable", pending.rememberable)
                    .put("expiresAt", pending.expiresAt);
        }
        publish.accept(state);
    }
}
