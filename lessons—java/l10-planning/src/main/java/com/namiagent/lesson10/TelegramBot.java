package com.namiagent.lesson10;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.Env;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 常驻的 Agent：Telegram 入口（对应 lessons/lesson-10/bot.py）。
 *
 * <p>三个安全设计：
 * <ol>
 *   <li>TG_ALLOWED_USERS 白名单强校验——没配置直接拒绝启动，否则任何人都能操作你的电脑；</li>
 *   <li>/reset 删会话记录重新开始；</li>
 *   <li>某轮运行抛异常时回滚 messages 快照——半截对话里可能留着没有 tool 回应的
 *       assistant.tool_calls，直接存盘下一轮必报 400，所以整轮撤销。</li>
 * </ol>
 *
 * <p>运行（需 TG_BOT_TOKEN 与 TG_ALLOWED_USERS，还同终端版需要 API_KEY 等）：
 * <pre>  LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl :l10-planning -am compile exec:java -Dexec.mainClass=com.namiagent.lesson10.TelegramBot</pre>
 */
public final class TelegramBot {

    public static final long CONFIRM_WAIT = 120;
    /** 第 7 课：缩短轮询，给调度器留出检查的机会。 */
    public static final long POLL_TIMEOUT = 10;

    private final ChatChannel channel;
    private final LlmClient client;
    private final Set<Long> allowed;
    private final Path workspace;
    private final Path sessionDir;
    private final Map<Long, Session> sessions = new HashMap<>();

    public TelegramBot(ChatChannel channel, LlmClient client, Set<Long> allowed,
                       Path workspace, Path sessionDir) {
        this.channel = channel;
        this.client = client;
        this.allowed = allowed;
        this.workspace = workspace;
        this.sessionDir = sessionDir;
    }

    /** 解析 TG_ALLOWED_USERS（逗号分隔的 Telegram 用户 ID）。 */
    public static Set<Long> allowedFromEnv() {
        return parseAllowedUsers(Env.getOrDefault("TG_ALLOWED_USERS", ""));
    }

    static Set<Long> parseAllowedUsers(String raw) {
        return Stream.of(raw.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .map(Long::parseLong)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 测试与外部入口需要查看会话表（每个 chatId 一个 Session）。 */
    public Map<Long, Session> sessions() {
        return sessions;
    }

    /**
     * 聊天内限时确认（对应原版 make_chat_ask）：把要执行的真实内容发到对话里等 y/n/a。
     * 等待期间收到的其他消息压进 pending 不丢；超时视为拒绝。
     */
    public static PermissionManager.AskHandler makeChatAsk(
            ChatChannel channel, long chatId, long waitSeconds) {
        return (name, args) -> {
            String opts = "y 允许 / n 拒绝（可附原因，如：n 先列出来给我看）";
            if (PermissionManager.REMEMBERABLE.contains(name)) {
                opts += " / a 本会话一直允许";
            }
            sendQuietly(channel, chatId, "⚠️ Agent 想执行：" + name + "\n"
                    + PermissionManager.renderCall(name, args)
                    + "\n\n回复 " + opts + "\n" + waitSeconds + " 秒内不回复视为拒绝。");

            long deadlineNanos = System.nanoTime() + waitSeconds * 1_000_000_000L;
            while (System.nanoTime() < deadlineNanos) {
                long leftSeconds = Math.max(1, (deadlineNanos - System.nanoTime()) / 1_000_000_000L);
                for (ChatChannel.Incoming m : fetchQuietly(channel, Math.min(20, leftSeconds))) {
                    String text = m.text() != null ? m.text().strip() : "";
                    int space = text.indexOf(' ');
                    String ans = (space < 0 ? text : text.substring(0, space)).toLowerCase(Locale.ROOT);
                    String note = space < 0 ? "" : text.substring(space + 1).strip();
                    if (m.chatId() == chatId && isConfirmAnswer(ans)) {
                        return new PermissionManager.AskReply(ans, note);
                    }
                    channel.buffer(m);   // 等待确认期间收到的别的消息，稍后处理
                }
            }
            return new PermissionManager.AskReply("n", "确认超时");
        };
    }

    private static boolean isConfirmAnswer(String ans) {
        return ans.equals("y") || ans.equals("n") || ans.equals("a");
    }

    /** 渠道异常不打断确认流程，向上冒泡成运行时异常，由 handleMessage 统一回滚。 */
    private static void sendQuietly(ChatChannel channel, long chatId, String text) {
        try {
            channel.send(chatId, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("发送确认消息被中断", e);
        }
    }

    private static List<ChatChannel.Incoming> fetchQuietly(ChatChannel channel, long timeoutSeconds) {
        try {
            return channel.fetch(timeoutSeconds);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待确认回复被中断", e);
        }
    }

    /** 处理一条私聊消息：白名单 → /reset → 取/建会话 → 跑一轮 → 落盘 → 回复。 */
    public void handleMessage(long chatId, long userId, String text)
            throws IOException, InterruptedException {
        if (!allowed.contains(userId)) {
            System.out.println("[忽略] 非白名单用户 " + userId);
            return;
        }
        String cmd = text.strip();
        if (cmd.equals("/tasks")) {
            List<Scheduler.Task> mine = Scheduler.scheduler().tasks().stream()
                    .filter(t -> t.chatId() == chatId)
                    .collect(java.util.stream.Collectors.toList());
            channel.send(chatId, Scheduler.formatTasks(mine));
            return;
        }
        if (cmd.equals("/reset")) {
            sessions.remove(chatId);
            Files.deleteIfExists(sessionDir.resolve("tg-" + chatId + ".json"));
            channel.send(chatId, "会话已重置。");
            return;
        }

        Session s = sessions.get(chatId);
        if (s == null) {
            s = new Session("tg-" + chatId, workspace, sessionDir,
                    makeChatAsk(channel, chatId, CONFIRM_WAIT), true);
            sessions.put(chatId, s);
        }
        if (cmd.startsWith("/plan ")) {                      // 第 10 课
            text = Planning.enterPlanMode(s, cmd.substring("/plan ".length()));
        }

        // 快照：run 中途抛异常时整轮撤销，避免留下没有配对的 tool_calls
        List<ChatMessage> backup = List.copyOf(s.messages());
        // 定时任务工具靠它知道任务属于哪个聊天（对应原版 scheduler.CURRENT）
        Scheduler.setCurrentChatId(chatId);
        String reply;
        try {
            reply = AgentRunner.run(s, text, client);
        } catch (Exception e) {
            s.messages().clear();
            s.messages().addAll(backup);
            String detail = e.getMessage() != null ? e.getMessage() : e.toString();
            reply = "[出错，本轮已撤销] " + e.getClass().getSimpleName() + ": " + detail;
        } finally {
            Scheduler.setCurrentChatId(null);
        }
        s.save();
        channel.send(chatId, reply);
    }

    /**
     * 到期任务执行（第 7 课）：先记下一次再执行（任务崩了也不会反复重跑）；
     * 心跳任务模型只回 HEARTBEAT_OK 时静默；出错不抛出，转成文本发回任务所属聊天。
     */
    public void runDueTasks(LlmClient client) {
        for (Scheduler.Task task : Scheduler.scheduler().due()) {
            Scheduler.Task started = Scheduler.scheduler().markStarted(task);   // 先记下一次，再执行
            Session s;
            try {
                s = new Session("task-" + task.id(), workspace, sessionDir,
                        Scheduler.makeTaskAsk(started), false);
            } catch (IOException e) {
                System.out.println("[定时任务出错] IOException: " + e.getMessage());
                continue;
            }
            String reply;
            try {
                reply = AgentRunner.run(s, Scheduler.taskInput(started), client);
            } catch (Exception e) {
                String detail = e.getMessage() != null ? e.getMessage() : e.toString();
                reply = "[定时任务出错] " + e.getClass().getSimpleName() + ": " + detail;
            }
            if ("heartbeat".equals(started.kind()) && reply.strip().equals(Scheduler.HEARTBEAT_OK)) {
                System.out.println("[心跳] " + started.id() + " 无事");
                continue;
            }
            try {
                channel.send(started.chatId(), "⏰ 任务 " + started.id() + "\n" + reply);
            } catch (IOException | InterruptedException e) {
                System.out.println("[发送失败] 任务 " + started.id() + ": " + e);
            }
        }
    }

    /** 常驻主循环：轮询出错 5 秒后重试；处理消息时抛出的异常会终止进程（对齐原版）。 */
    public void runForever() throws IOException, InterruptedException {
        while (true) {
            List<ChatChannel.Incoming> batch;
            try {
                batch = channel.poll(null);
            } catch (Exception e) {
                System.out.println("[轮询出错] " + e + "，5 秒后重试");
                Thread.sleep(5000);
                continue;
            }
            for (ChatChannel.Incoming m : batch) {
                handleMessage(m.chatId(), m.userId(), m.text());
            }
            runDueTasks(client);   // 轮询间隙检查到期任务（第 7 课）
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        Set<Long> allowed = allowedFromEnv();
        if (allowed.isEmpty()) {
            System.err.println("必须设置 TG_ALLOWED_USERS（逗号分隔的 Telegram 用户 ID），"
                    + "否则任何人都能操作你的电脑。");
            System.exit(1);
        }
        ChatChannel channel = new TelegramChannel(Env.require("TG_BOT_TOKEN"), POLL_TIMEOUT);
        LlmClient client = OpenAiCompatibleClient.fromEnv();
        McpManager.loadServers();   // 第 8 课：收第一条消息前就把 MCP 服务器拉起来
        TelegramBot bot = new TelegramBot(channel, client, allowed,
                PermissionManager.workspaceFromEnv(), Context.sessionDirFromEnv());
        System.out.println("nami-agent 已启动");
        bot.runForever();
    }
}
