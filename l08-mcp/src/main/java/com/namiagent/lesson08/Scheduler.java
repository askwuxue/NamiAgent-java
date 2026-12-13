package com.namiagent.lesson08;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.namiagent.common.Env;
import com.namiagent.common.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 7 课新增：定时任务与心跳（对应 lessons/lesson-08/scheduler.py）。
 *
 * <p>无人值守安全模型：定时任务到期后没人在线确认，所以只放行「创建任务时预授权过」的工具，
 * 且 {@link #PREAUTHORIZABLE} 限定 fetch_url / write_file——run_shell 永远不能预授权。
 * 停机错过的任务不补跑（markStarted 从"现在"算下一次，而不是从原定时间算）。
 *
 * <p>任务文件存在 STATE_DIR/tasks.json（工作区之外，Agent 的文件工具碰不到），
 * 保存时先写 .tmp 再原子替换，写一半崩溃也不会留下坏文件。
 */
public final class Scheduler {

    public static final Duration MIN_INTERVAL = Duration.ofMinutes(5);
    public static final int MAX_TASKS = 20;
    /** 只有这些工具可以被预授权；run_shell 严禁。 */
    public static final Set<String> PREAUTHORIZABLE = Set.of("fetch_url", "write_file");
    public static final String HEARTBEAT_OK = "HEARTBEAT_OK";

    /** next_run 的落盘格式，与 Python isoformat(timespec="seconds") 一致。 */
    static final DateTimeFormatter NEXT_RUN_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private static final Pattern EVERY = Pattern.compile("every\\s+(\\d+)\\s*([mh])");
    private static final Pattern DAILY = Pattern.compile("daily\\s+(\\d{1,2}):(\\d{2})");

    /** 全局调度器（对应原版 get_scheduler 的懒加载单例）。测试可直接替换该字段注入临时文件与假时钟。 */
    public static Scheduler SCHED;

    /** 当前正在对话的 chatId，由 TelegramBot 设置；schedule_task 等工具据此归属任务。 */
    private static volatile Long currentChatId;

    private final Path tasksFile;
    private final Supplier<LocalDateTime> clock;
    private List<Task> tasks;

    public Scheduler(Path tasksFile, Supplier<LocalDateTime> clock) {
        this.tasksFile = tasksFile;
        this.clock = clock;
        this.tasks = load(tasksFile);
    }

    /** 环境默认构造：STATE_DIR/tasks.json + 真实时钟。 */
    public static Scheduler scheduler() {
        if (SCHED == null) {
            SCHED = new Scheduler(
                    Context.stateDirFromEnv().resolve("tasks.json"), LocalDateTime::now);
        }
        return SCHED;
    }

    /** 当前正在对话的 chatId（没有渠道上下文时为 null）。 */
    public static Long currentChatId() {
        return currentChatId;
    }

    public static void setCurrentChatId(Long chatId) {
        currentChatId = chatId;
    }

    /** 一个定时任务（落盘字段与原版 dict 一致：id / spec / prompt / chat_id / allow / kind / next_run）。 */
    public record Task(
            String id,
            String spec,
            String prompt,
            @JsonProperty("chat_id") long chatId,
            List<String> allow,
            String kind,
            @JsonProperty("next_run") String nextRun) {

        public Task {
            allow = allow != null ? List.copyOf(allow) : List.of();
        }

        public Task withNextRun(String newNextRun) {
            return new Task(id, spec, prompt, chatId, allow, kind, newNextRun);
        }
    }

    private static List<Task> load(Path file) {
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            return new ArrayList<>(Json.mapper().readValue(json, new TypeReference<List<Task>>() {}));
        } catch (IOException e) {
            throw new IllegalStateException("读取任务文件失败: " + file, e);
        }
    }

    public List<Task> tasks() {
        return tasks;
    }

    /** 先写 .tmp 再原子替换：写一半崩溃也只会留下完整的新文件或完整的旧文件。 */
    private void save() {
        try {
            Files.createDirectories(tasksFile.getParent());
            Path tmp = tasksFile.resolveSibling(
                    tasksFile.getFileName().toString().replaceAll("\\.json$", "") + ".tmp");
            Files.writeString(tmp, Json.prettyStringify(tasks), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, tasksFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, tasksFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("保存任务文件失败: " + tasksFile, e);
        }
    }

    // ---------- 时间规则 ----------

    /**
     * 支持两种写法：every 30m / every 2h / daily 09:00。
     * 间隔小于 5 分钟或时间不合法都抛 IllegalArgumentException。
     */
    public static LocalDateTime nextRun(String spec, LocalDateTime after) {
        String s = spec.strip().toLowerCase(java.util.Locale.ROOT);
        var every = EVERY.matcher(s);
        if (every.matches()) {
            long n = Long.parseLong(every.group(1));
            Duration delta = every.group(2).equals("m") ? Duration.ofMinutes(n) : Duration.ofHours(n);
            if (delta.compareTo(MIN_INTERVAL) < 0) {
                throw new IllegalArgumentException("间隔不能小于 5 分钟");
            }
            return after.plus(delta);
        }
        var daily = DAILY.matcher(s);
        if (daily.matches()) {
            int h = Integer.parseInt(daily.group(1));
            int mi = Integer.parseInt(daily.group(2));
            if (h > 23 || mi > 59) {
                throw new IllegalArgumentException("时间不合法");
            }
            LocalDateTime t = after.withHour(h).withMinute(mi).withSecond(0).withNano(0);
            return t.isAfter(after) ? t : t.plusDays(1);
        }
        throw new IllegalArgumentException("看不懂的时间规则：'" + s + "'，支持 every 30m / every 2h / daily 09:00");
    }

    // ---------- 任务管理 ----------

    public Task add(String spec, String prompt, long chatId, Set<String> allow, String kind) {
        if (tasks.size() >= MAX_TASKS) {
            throw new IllegalArgumentException("最多 " + MAX_TASKS + " 个任务");
        }
        Set<String> bad = allow.stream().filter(a -> !PREAUTHORIZABLE.contains(a))
                .collect(Collectors.toSet());
        if (!bad.isEmpty()) {
            throw new IllegalArgumentException("这些工具不能预授权：" + String.join(", ", bad.stream().sorted().toList()));
        }
        Task task = new Task(
                UUID.randomUUID().toString().replace("-", "").substring(0, 6),
                spec, prompt, chatId,
                allow.stream().sorted().toList(),
                kind != null ? kind : "task",
                NEXT_RUN_FORMAT.format(nextRun(spec, clock.get())));
        tasks.add(task);
        save();
        return task;
    }

    /** 删除任务（chatId 限定只删当前聊天的）；返回是否真的删掉了。 */
    public boolean remove(String taskId, Long chatId) {
        int before = tasks.size();
        tasks = tasks.stream()
                .filter(t -> !(t.id().equals(taskId) && (chatId == null || t.chatId() == chatId)))
                .collect(Collectors.toCollection(ArrayList::new));
        save();
        return tasks.size() < before;
    }

    /** 到期了的任务（next_run &lt;= now）。 */
    public List<Task> due() {
        LocalDateTime now = clock.get();
        return tasks.stream()
                .filter(t -> LocalDateTime.parse(t.nextRun()).compareTo(now) <= 0)
                .collect(Collectors.toList());
    }

    /** 从"现在"算下一次，而不是从原定时间算：停机期间错过的不补跑。返回更新后的任务对象。 */
    public Task markStarted(Task task) {
        Task updated = task.withNextRun(NEXT_RUN_FORMAT.format(nextRun(task.spec(), clock.get())));
        tasks.set(tasks.indexOf(task), updated);
        save();
        return updated;
    }

    // ---------- 无人值守的确认回调 ----------

    /** 无人值守：只放行创建任务时预授权过的工具，其它一律拒绝并说明原因。 */
    public static PermissionManager.AskHandler makeTaskAsk(Task task) {
        Set<String> allowed = Set.copyOf(task.allow());
        return (name, args) -> allowed.contains(name)
                ? new PermissionManager.AskReply("y", "")
                : new PermissionManager.AskReply("n", "这是无人值守的定时任务，该操作没有被预授权");
    }

    public static final String HEARTBEAT_PROMPT =
            "这是一次例行检查。按下面的要求检查；如果没有任何需要告诉用户的内容，"
                    + "只回复 " + HEARTBEAT_OK + "，不要回复其他任何文字。\n要求：";

    /** 定时任务的输入：头部说明无人值守，心跳任务附带"无事只回 HEARTBEAT_OK"的指令。 */
    public static String taskInput(Task task) {
        String head = "[定时任务 " + task.id() + "，无人值守，需要确认的操作会被拒绝]\n";
        if ("heartbeat".equals(task.kind())) {
            return head + HEARTBEAT_PROMPT + task.prompt();
        }
        return head + task.prompt();
    }

    /** /tasks 命令的展示格式。 */
    public static String formatTasks(List<Task> tasks) {
        if (tasks.isEmpty()) {
            return "当前没有定时任务。";
        }
        List<String> lines = new ArrayList<>();
        for (Task t : tasks) {
            String line = t.id() + "  " + t.spec() + "  下次 " + t.nextRun() + "  "
                    + ("heartbeat".equals(t.kind()) ? "[心跳] " : "")
                    + t.prompt().substring(0, Math.min(40, t.prompt().length()));
            if (!t.allow().isEmpty()) {
                line += "  预授权：" + String.join(",", t.allow());
            }
            lines.add(line);
        }
        return String.join("\n", lines);
    }

    // ---------- 三个工具（对应原版 @tool 注册） ----------

    /** 注册 schedule_task / list_tasks / cancel_task（对应原版 import scheduler 的注册副作用）。 */
    public static void registerTools(ToolRegistry registry) {
        // schedule_task 的 schema：kind 是枚举，required 只有 spec / prompt（kind、allow 可选）
        ObjectNode scheduleParams = Json.mapper().createObjectNode();
        scheduleParams.put("type", "object");
        ObjectNode scheduleProps = scheduleParams.putObject("properties");
        scheduleProps.putObject("spec").put("type", "string");
        scheduleProps.putObject("prompt").put("type", "string");
        ObjectNode kindProp = scheduleProps.putObject("kind");
        kindProp.put("type", "string");
        kindProp.putArray("enum").add("task").add("heartbeat");
        scheduleProps.putObject("allow").put("type", "string");
        scheduleParams.putArray("required").add("spec").add("prompt");

        registry.register(
                "schedule_task",
                "创建一个定时任务，到时间后 Agent 会在无人值守的情况下执行 prompt，并把结果发给用户。"
                        + "spec 写法：every 30m / every 2h / daily 09:00。"
                        + "kind=heartbeat 表示例行检查，没有需要汇报的内容时不打扰用户。"
                        + "allow 是逗号分隔的预授权工具，只能从 fetch_url、write_file 中选，可以为空。",
                scheduleParams,
                args -> scheduleTask(
                        requireNonEmpty(args, "spec"),
                        requireNonEmpty(args, "prompt"),
                        args.path("kind").isString() ? args.path("kind").asString() : "task",
                        args.path("allow").isString() ? args.path("allow").asString() : ""));

        // list_tasks：无参数无必填
        ObjectNode listParams = Json.mapper().createObjectNode();
        listParams.put("type", "object");
        listParams.putObject("properties");

        registry.register(
                "list_tasks",
                "列出当前聊天的所有定时任务。",
                listParams,
                args -> formatTasks(tasksOfCurrentChat()));

        ObjectNode cancelParams = Json.mapper().createObjectNode();
        cancelParams.put("type", "object");
        cancelParams.putObject("properties").putObject("task_id").put("type", "string");
        cancelParams.putArray("required").add("task_id");

        registry.register(
                "cancel_task",
                "取消一个定时任务。",
                cancelParams,
                args -> {
                    String taskId = requireNonEmpty(args, "task_id");
                    return scheduler().remove(taskId, currentChatId())
                            ? "已取消 " + taskId
                            : "Error: 没有找到任务 " + taskId;
                });
    }

    /** 当前聊天的任务（没有渠道上下文时空列表，对应原版 chat_id=None 匹配不到任何任务）。 */
    private static List<Task> tasksOfCurrentChat() {
        Long chat = currentChatId();
        if (chat == null) {
            return List.of();
        }
        return scheduler().tasks().stream()
                .filter(t -> t.chatId() == chat)
                .collect(Collectors.toList());
    }

    static String scheduleTask(String spec, String prompt, String kind, String allow) {
        if (currentChatId() == null) {
            return "Error: 只能在消息渠道里创建定时任务";
        }
        Set<String> allowSet = java.util.Arrays.stream(allow.split(","))
                .map(String::strip)
                .filter(a -> !a.isEmpty())
                .collect(Collectors.toSet());
        try {
            Task t = scheduler().add(spec, prompt, currentChatId(), allowSet, kind);
            return "已创建任务 " + t.id() + "，下次执行：" + t.nextRun();
        } catch (IllegalArgumentException e) {
            return "Error: " + e.getMessage();
        }
    }

    private static String requireNonEmpty(ObjectNode args, String field) {
        var node = args.path(field);
        if (!node.isString() || node.asString().isEmpty()) {
            throw new IllegalArgumentException("缺少字符串参数 '" + field + "'");
        }
        return node.asString();
    }
}
