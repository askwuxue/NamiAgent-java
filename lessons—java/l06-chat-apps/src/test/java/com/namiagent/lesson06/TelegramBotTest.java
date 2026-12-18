package com.namiagent.lesson06;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 6 课 TelegramBot 的单元测试：前三个用例 1:1 移植自 lessons/lesson-06/tests/test_bot.py
 * （FakeChannel + 假模型，零网络）；/reset 是规格要求补的用例。
 */
class TelegramBotTest {

    @TempDir
    Path tempDir;      // 工作区

    @TempDir
    Path sessionDir;

    /** 对应原版 tests/fake.py 的 FakeChannel：按序吐 incoming，记下 sent 与积压。 */
    static final class FakeChannel implements ChatChannel {
        final Deque<Incoming> incoming = new ArrayDeque<>();
        final List<Incoming> pending = new ArrayList<>();
        final List<Send> sent = new ArrayList<>();

        record Send(long chatId, String text) {
        }

        FakeChannel(Incoming... incoming) {
            this.incoming.addAll(List.of(incoming));
        }

        @Override
        public List<Incoming> fetch(Long timeoutSeconds) {
            return incoming.isEmpty() ? List.of() : List.of(incoming.removeFirst());
        }

        @Override
        public List<Incoming> poll(Long timeoutSeconds) {
            if (!pending.isEmpty()) {
                List<Incoming> out = new ArrayList<>(pending);
                pending.clear();
                return out;
            }
            return fetch(timeoutSeconds);
        }

        @Override
        public void send(long chatId, String text) {
            sent.add(new Send(chatId, text));
        }

        @Override
        public void buffer(Incoming message) {
            pending.add(message);
        }
    }

    private static ObjectNode args(String json) {
        return Json.parseObject(json);
    }

    // ---------- 聊天内确认（1:1 移植 test_bot.py） ----------

    @Test
    void chatAskWithReasonAndBuffer() {
        FakeChannel ch = new FakeChannel(
                new ChatChannel.Incoming(1, 1, "顺便问个问题"),
                new ChatChannel.Incoming(2, 2, "别的人"),
                new ChatChannel.Incoming(1, 1, "n 先列出来"));
        PermissionManager.AskHandler ask = TelegramBot.makeChatAsk(ch, 1, 5);

        assertThat(ask.ask("run_shell", args("{\"command\": \"rm a\"}")))
                .isEqualTo(new PermissionManager.AskReply("n", "先列出来"));
        // 等待确认期间收到的别的消息进积压，不丢
        assertThat(ch.pending).containsExactly(
                new ChatChannel.Incoming(1, 1, "顺便问个问题"),
                new ChatChannel.Incoming(2, 2, "别的人"));
        // run_shell 不提供 a 选项
        assertThat(ch.sent.get(0).text()).doesNotContain("a 本会话一直允许");
    }

    @Test
    void chatAskTimeout() {
        PermissionManager.AskHandler ask = TelegramBot.makeChatAsk(new FakeChannel(), 1, 1);
        assertThat(ask.ask("run_shell", args("{\"command\": \"ls\"}")))
                .isEqualTo(new PermissionManager.AskReply("n", "确认超时"));
    }

    // ---------- 白名单与回滚（1:1 移植 test_bot.py） ----------

    @Test
    void allowlistAndRollback() throws IOException, InterruptedException {
        FakeChannel ch = new FakeChannel();
        TelegramBot bot = new TelegramBot(ch, req -> {
            throw new IllegalStateException("不会被调用");
        }, Set.of(7L), tempDir, sessionDir);

        // 非白名单用户：忽略，不建会话
        bot.handleMessage(9, 9, "hi");
        assertThat(ch.sent).isEmpty();
        assertThat(bot.sessions()).isEmpty();

        // 模型先回一次工具调用，第二次调用断网：整轮撤销
        Deque<ChatMessage> script = new ArrayDeque<>(List.of(
                ChatMessage.assistant(null, null, List.of(
                        ToolCall.function("c1", "list_dir", "{\"path\":\".\"}")))));
        LlmClient boom = req -> {
            if (script.isEmpty()) {
                throw new RuntimeException("断网");
            }
            return new ChatResponse(script.removeFirst(), new Usage(100, 10));
        };
        TelegramBot crashing = new TelegramBot(ch, boom, Set.of(7L), tempDir, sessionDir);
        crashing.handleMessage(7, 7, "列目录");

        assertThat(ch.sent.get(ch.sent.size() - 1).text()).contains("已撤销");
        assertThat(crashing.sessions().get(7L).messages().stream().map(ChatMessage::role))
                .containsExactly("system");   // 回滚到只剩 system
    }

    @Test
    void eachChatKeepsItsOwnHistoryAcrossMessages() throws IOException, InterruptedException {
        FakeChannel channel = new FakeChannel();
        TelegramBot bot = new TelegramBot(channel,
                request -> new ChatResponse(ChatMessage.assistant("收到"), new Usage(100, 10)),
                Set.of(7L, 8L), tempDir, sessionDir);

        bot.handleMessage(7, 7, "我选蓝色");
        bot.handleMessage(8, 8, "我选红色");
        bot.handleMessage(7, 7, "我选了什么？");

        assertThat(bot.sessions().get(7L).messages()).extracting(ChatMessage::content)
                .containsSubsequence("我选蓝色", "收到", "我选了什么？").doesNotContain("我选红色");
        assertThat(Context.loadSession(sessionDir, "tg-8").orElseThrow()).extracting(ChatMessage::content)
                .contains("我选红色").doesNotContain("我选蓝色", "我选了什么？");
    }

    // ---------- /reset（规格要求补充） ----------

    @Test
    void resetClearsSessionAndFile() throws IOException, InterruptedException {
        Files.writeString(tempDir.resolve("a.txt"), "hello", StandardCharsets.UTF_8);
        FakeChannel ch = new FakeChannel();

        List<ChatRequest> captured = new ArrayList<>();
        Deque<ChatMessage> script = new ArrayDeque<>(List.of(
                ChatMessage.assistant(null, null, List.of(
                        ToolCall.function("c1", "read_file", "{\"path\":\"a.txt\"}"))),
                ChatMessage.assistant("第一轮回复", null, null),
                ChatMessage.assistant("第二轮回复", null, null)));
        LlmClient client = req -> {
            captured.add(req);
            return new ChatResponse(script.removeFirst(), new Usage(100, 10));
        };

        TelegramBot bot = new TelegramBot(ch, client, Set.of(7L), tempDir, sessionDir);
        bot.handleMessage(7, 7, "读一下 a.txt");
        assertThat(Files.exists(sessionDir.resolve("tg-7.json"))).isTrue();
        int beforeReset = bot.sessions().get(7L).messages().size();

        // /reset：会话从内存移除、文件删除、收到确认回复
        bot.handleMessage(7, 7, "/reset");
        assertThat(ch.sent.get(ch.sent.size() - 1).text()).isEqualTo("会话已重置。");
        assertThat(Files.exists(sessionDir.resolve("tg-7.json"))).isFalse();

        // 再来一轮：全新会话，第一条请求只有 system + user（历史确实清干净了）
        bot.handleMessage(7, 7, "再来一轮");
        List<ChatMessage> fresh = captured.get(captured.size() - 1).messages();
        assertThat(fresh).hasSize(2);
        assertThat(fresh.get(0).role()).isEqualTo("system");
        assertThat(bot.sessions().get(7L).messages().size()).isLessThan(beforeReset + 3);
    }
}
