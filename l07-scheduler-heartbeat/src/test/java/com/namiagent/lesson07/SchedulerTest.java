package com.namiagent.lesson07;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import com.namiagent.lesson07.TelegramBotTest.FakeChannel;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 7 课 Scheduler 的单元测试：5 个用例 1:1 移植自 lessons/lesson-07/tests/test_scheduler.py
 * （可控假时钟、临时任务文件、内存 FakeChannel，零网络）。
 */
class SchedulerTest {

    @TempDir
    Path tempDir;      // 任务文件所在目录

    @TempDir
    Path workspace;

    @TempDir
    Path sessionDir;

    @AfterEach
    void resetStatics() {
        Scheduler.SCHED = null;
        Scheduler.setCurrentChatId(null);
    }

    private static ObjectNode args(String json) {
        return Json.parseObject(json);
    }

    private static ObjectNode command(String cmd) {
        ObjectNode args = Json.mapper().createObjectNode();
        args.put("command", cmd);
        return args;
    }

    // ---------- 时间规则 ----------

    @Test
    void nextRun() {
        LocalDateTime t = LocalDateTime.of(2026, 10, 28, 10, 0);
        assertThat(Scheduler.nextRun("every 30m", t)).isEqualTo(t.plusMinutes(30));
        assertThat(Scheduler.nextRun("every 2h", t)).isEqualTo(t.plusHours(2));
        assertThat(Scheduler.nextRun("daily 09:00", t)).isEqualTo(LocalDateTime.of(2026, 10, 29, 9, 0));
        assertThat(Scheduler.nextRun("daily 11:30", t)).isEqualTo(LocalDateTime.of(2026, 10, 28, 11, 30));
        for (String bad : List.of("every 1m", "daily 25:00", "每天九点")) {
            assertThatThrownBy(() -> Scheduler.nextRun(bad, t))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ---------- 到期、不补跑与持久化 ----------

    @Test
    void noCatchUpAndPreauth() throws IOException {
        LocalDateTime[] now = {LocalDateTime.of(2026, 10, 28, 8, 0)};
        Scheduler s = new Scheduler(tempDir.resolve("t.json"), () -> now[0]);
        Scheduler.Task task = s.add("every 1h", "看看", 1, Set.of("fetch_url"), "task");
        // run_shell 不能预授权
        assertThatThrownBy(() -> s.add("every 1h", "x", 1, Set.of("run_shell"), "task"))
                .isInstanceOf(IllegalArgumentException.class);

        now[0] = LocalDateTime.of(2026, 10, 28, 13, 5);   // 停机 5 小时
        assertThat(s.due()).hasSize(1);
        Scheduler.Task started = s.markStarted(task);    // 从“现在”算下一次，不补跑
        assertThat(s.due()).isEmpty();
        assertThat(started.nextRun()).isEqualTo("2026-10-28T14:05:00");
        // 落盘后重新构造能读回
        assertThat(new Scheduler(tempDir.resolve("t.json"), () -> now[0]).tasks().get(0).id())
                .isEqualTo(task.id());
    }

    // ---------- 无人值守预授权 ----------

    @Test
    void taskCannotScheduleTasksOrShell() {
        PermissionManager.AskHandler ask = Scheduler.makeTaskAsk(new Scheduler.Task(
                "id", "spec", "prompt", 1, List.of("fetch_url"), "task", "2026-01-01T00:00:00"));
        PermissionManager pm = new PermissionManager(workspace, ask);
        assertThat(pm.check("fetch_url", args("{\"url\":\"https://x\"}")).allowed()).isTrue();
        assertThat(pm.check("run_shell", command("ls")).allowed()).isFalse();
        assertThat(pm.check("schedule_task", args("{\"spec\":\"every 5m\",\"prompt\":\"x\"}")).allowed()).isFalse();
        assertThat(pm.check("read_file", args("{\"path\":\"a.txt\"}")).allowed()).isTrue();   // SAFE 不需要确认
    }

    // ---------- 心跳静默 ----------

    @Test
    void approvedChatHeartbeatChecksAtDueTimeAndReportsOnlyChanges() throws Exception {
        LocalDateTime[] now = {LocalDateTime.of(2026, 10, 28, 8, 0)};
        Scheduler.SCHED = new Scheduler(tempDir.resolve("tasks.json"), () -> now[0]);
        FakeChannel chat = new FakeChannel(new ChatChannel.Incoming(7, 7, "y"));
        ToolCall schedule = ToolCall.function("c1", "schedule_task",
                "{\"spec\":\"every 5m\",\"prompt\":\"检查目录\",\"kind\":\"heartbeat\"}");
        Deque<ChatMessage> replies = new ArrayDeque<>(List.of(
                ChatMessage.assistant(null, null, List.of(schedule)),
                ChatMessage.assistant("已安排"),
                ChatMessage.assistant(" HEARTBEAT_OK\n"),
                ChatMessage.assistant("有新文件")));
        LlmClient client = request -> new ChatResponse(replies.removeFirst(), new Usage(100, 10));
        TelegramBot bot = new TelegramBot(chat, client, Set.of(7L), workspace, sessionDir);
        bot.handleMessage(7, 7, "每五分钟检查目录");
        assertThat(chat.sent.getFirst().text()).contains("schedule_task");
        assertThat(Scheduler.SCHED.tasks()).extracting(Scheduler.Task::chatId).containsExactly(7L);
        assertThat(Scheduler.currentChatId()).isNull();
        chat.sent.clear();

        now[0] = now[0].plusMinutes(5);
        bot.runDueTasks(client);
        assertThat(chat.sent).isEmpty();
        now[0] = now[0].plusMinutes(5);
        bot.runDueTasks(client);
        assertThat(chat.sent).hasSize(1);
        assertThat(chat.sent.getFirst().chatId()).isEqualTo(7L);
        assertThat(chat.sent.getFirst().text()).contains("有新文件");
    }

    @Test
    void heartbeatSilent() {
        Scheduler s = new Scheduler(tempDir.resolve("h.json"), () -> LocalDateTime.of(2026, 1, 1, 0, 0));
        Scheduler.SCHED = s;
        s.add("every 30m", "看 inbox", 1, Set.of(), "heartbeat");
        s.add("every 30m", "报个时", 1, Set.of(), "task");
        for (int i = 0; i < s.tasks().size(); i++) {
            s.tasks().set(i, s.tasks().get(i).withNextRun("2000-01-01T00:00:00"));
        }

        FakeChannel ch = new FakeChannel();
        Deque<ChatMessage> script = new ArrayDeque<>(List.of(
                ChatMessage.assistant(Scheduler.HEARTBEAT_OK, null, null),
                ChatMessage.assistant("现在是早上", null, null)));
        LlmClient client = req -> new ChatResponse(script.removeFirst(), new Usage(100, 10));

        new TelegramBot(ch, client, Set.of(1L), workspace, sessionDir).runDueTasks(client);

        // 心跳无事静默，只有“报个时”发了一条
        assertThat(ch.sent).hasSize(1);
        assertThat(ch.sent.get(0).text()).contains("现在是早上");
        assertThat(ch.sent.get(0).chatId()).isEqualTo(1L);
    }

    // ---------- 工具入口 ----------

    @Test
    void scheduleArgumentsRejectEmptyStringsButPreserveWhitespace() {
        ToolRegistry registry = new ToolRegistry();
        Scheduler.registerTools(registry);
        for (String invalid : List.of("{}", "{\"spec\":42}", "{\"spec\":\"\"}")) {
            assertThat(registry.execute("schedule_task", args(invalid)))
                    .isEqualTo("Error: IllegalArgumentException: 缺少字符串参数 'spec'");
        }
        assertThat(registry.execute("schedule_task", args("{\"spec\":\"every 5m\",\"prompt\":\"\"}")))
                .isEqualTo("Error: IllegalArgumentException: 缺少字符串参数 'prompt'");
        assertThat(registry.execute("cancel_task", args("{\"task_id\":false}")))
                .isEqualTo("Error: IllegalArgumentException: 缺少字符串参数 'task_id'");
        assertThat(registry.execute("schedule_task", args("{\"spec\":\"every 5m\",\"prompt\":\"  \"}")))
                .isEqualTo("Error: 只能在消息渠道里创建定时任务");
    }

    @Test
    void scheduleToolNeedsChat() {
        Scheduler.SCHED = new Scheduler(tempDir.resolve("x.json"), LocalDateTime::now);
        ToolRegistry registry = new ToolRegistry();
        Scheduler.registerTools(registry);
        assertThat(registry.getToolNames()).contains("schedule_task", "list_tasks", "cancel_task");

        // 没有渠道上下文（终端 REPL）时不能创建任务
        assertThat(registry.execute("schedule_task", args("{\"spec\":\"every 1h\",\"prompt\":\"x\"}")))
                .startsWith("Error");

        Scheduler.setCurrentChatId(5L);
        try {
            assertThat(registry.execute("schedule_task",
                    args("{\"spec\":\"daily 09:00\",\"prompt\":\"早报\",\"allow\":\"fetch_url\"}")))
                    .contains("已创建任务");
            assertThat(registry.execute("list_tasks", args("{}"))).contains("早报");
            assertThat(registry.execute("schedule_task",
                    args("{\"spec\":\"every 1h\",\"prompt\":\"x\",\"allow\":\"run_shell\"}")))
                    .startsWith("Error");
        } finally {
            Scheduler.setCurrentChatId(null);
        }
    }
}
