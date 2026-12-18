package com.namiagent.lesson07;

import java.io.IOException;
import java.util.List;

/**
 * 聊天渠道的抽象（第 6 课）：终端、Telegram、测试用的假渠道各自实现，
 * TelegramBot 只依赖这个接口（对应原版 telegram.Telegram 与 tests/fake.py 的 FakeChannel 的公共形状）。
 *
 * <p>一次收到的消息是 (chatId, userId, text) 三元组；确认等待期间收到的“别的消息”
 * 用 {@link #buffer} 压进渠道自己的积压队列，{@link #poll} 会优先交出积压。
 */
public interface ChatChannel {

    /** 一条收到的消息：chatId（对话）、userId（发消息的人）、text（私聊文本）。 */
    record Incoming(long chatId, long userId, String text) {
    }

    /** 只拉新消息（不交积压）。timeoutSeconds 为 null 时用渠道自己的默认值。 */
    List<Incoming> fetch(Long timeoutSeconds) throws IOException, InterruptedException;

    /** 先交出积压的消息，没有积压再去拉新的。 */
    List<Incoming> poll(Long timeoutSeconds) throws IOException, InterruptedException;

    /** 发送文本（超长由实现自行分段）。 */
    void send(long chatId, String text) throws IOException, InterruptedException;

    /** 等待确认期间收到的“别的消息”先积压，稍后处理，不丢。 */
    void buffer(Incoming message);
}
