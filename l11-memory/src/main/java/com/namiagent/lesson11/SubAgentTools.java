package com.namiagent.lesson11;

import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 9 课：子 Agent（对应 lessons/lesson-11/subagent.py）。
 *
 * <p>子 Agent 就是一个新的 {@link Session}：自己的 messages、自己的工具清单、自己的步数上限。
 * 父 Agent 只拿回它最后的一段文字，中间读了多少文件、试错了多少次，都不进父 Agent 的上下文。
 *
 * <p>两种角色：
 * <ul>
 *   <li>explore：只拿 {@code Risk.SAFE} 的只读工具（查资料、读代码、找文件）；</li>
 *   <li>worker：除了派生和定时之外的全部工具，共用父 {@link PermissionManager} 的确认回调——
 *       每个有副作用的操作照样要用户点头。</li>
 * </ul>
 *
 * <p>并行派发用 {@code Executors.newVirtualThreadPerTaskExecutor()}（Java 21 虚拟线程），
 * 每个子 Agent 一个线程，Java 21 的虚拟线程足够廉价，正好对应 Python 的 ThreadPoolExecutor。
 */
public final class SubAgentTools {

    public static final int MAX_DEPTH = 1;        // 只允许一层：子 Agent 不能再派子 Agent
    public static final int SUB_MAX_STEPS = 15;
    public static final int MAX_PARALLEL = 3;
    /** 子 Agent 交回来的结论最多这么长。 */
    public static final int RESULT_LIMIT = 3000;

    /** 这些工具子 Agent 永远拿不到：派生、定时任务都只能由主 Agent 做。 */
    public static final Set<String> NEVER_FOR_SUB = Set.of(
            "delegate", "delegate_parallel", "schedule_task", "cancel_task", "list_tasks",
            "submit_plan",   // 第 10 课：计划只能由主 Agent 提交
            "remember");     // 第 11 课：记忆只能由主 Agent 提议

    public static final String SUB_SYSTEM =
            "你是一个子 Agent，被主 Agent 派来完成一件具体的事。"
                    + "你看不到主 Agent 和用户之前的对话，只能根据下面的任务说明行动。"
                    + "完成后用简洁的文字汇报结论，写清楚依据（读了哪些文件、看到了什么），"
                    + "不要贴大段原文。做不到就直接说明原因。";

    private SubAgentTools() {
    }

    /** 注册 delegate / delegate_parallel（对应原版 import subagent 的注册副作用）。 */
    public static void registerTools(ToolRegistry registry) {
        ObjectNode delegateParams = Json.mapper().createObjectNode();
        delegateParams.put("type", "object");
        ObjectNode props = delegateParams.putObject("properties");
        props.putObject("task").put("type", "string").put("description", "完整的任务说明");
        ObjectNode kindProp = props.putObject("kind");
        kindProp.put("type", "string");
        kindProp.putArray("enum").add("explore").add("worker");
        delegateParams.putArray("required").add("task");

        registry.register(
                "delegate",
                "把一件边界清楚的子任务交给一个子 Agent。它有独立的上下文，看不到当前对话，"
                        + "所以 task 里要写清目标、范围和希望交回的格式。"
                        + "kind=explore 只能读（查资料、读代码、找文件），kind=worker 还能写文件和执行命令，"
                        + "每个有副作用的操作照样需要用户确认。适合：要读很多内容但只需要结论的任务。",
                delegateParams,
                args -> delegate(
                        stringArg(args, "task"),
                        args.path("kind").isString() ? args.path("kind").asString() : "explore"));

        ObjectNode parallelParams = Json.mapper().createObjectNode();
        parallelParams.put("type", "object");
        parallelParams.putObject("properties")
                .putObject("tasks")
                .put("type", "array")
                .put("description", "任务说明的列表")
                .putObject("items").put("type", "string");
        parallelParams.putArray("required").add("tasks");

        registry.register(
                "delegate_parallel",
                "同时派出多个只读子 Agent（最多 " + MAX_PARALLEL + " 个），各自完成一件互不依赖的调查，"
                        + "返回所有结论。tasks 是任务说明的列表。只能读，不能写。",
                parallelParams,
                args -> delegateParallel(stringList(args.path("tasks"))));
    }

    /**
     * 子 Agent 的工具清单（对应原版 toolset）。
     * explore：只拿只读工具；worker：除了派生和定时之外的全部工具。
     *
     * @param registry 父会话的工具注册表（工具全集的来源）
     */
    public static Set<String> toolset(ToolRegistry registry, String kind) {
        Set<String> names = new HashSet<>(registry.getToolNames());
        names.removeAll(NEVER_FOR_SUB);
        if ("explore".equals(kind)) {
            names.removeIf(n -> PermissionManager.TOOL_RISK.get(n) != Risk.SAFE);
        }
        return names;
    }

    // ---------- 工具实现（公开给测试直调） ----------

    /** delegate 工具：派一个子 Agent（explore 只读 / worker 可写）。 */
    public static String delegate(String task, String kind) {
        RunContext.Ctx cur;
        try {
            cur = current();
        } catch (IllegalStateException e) {
            return "Error: " + e.getMessage();
        }
        return spawn(task, kind, cur.session(), cur.client(), cur.model(), cur.log(), null);
    }

    /** delegate_parallel 工具：最多 MAX_PARALLEL 个只读子 Agent 并行，按顺序汇总结论。 */
    public static String delegateParallel(List<String> tasks) {
        RunContext.Ctx cur;
        try {
            cur = current();
        } catch (IllegalStateException e) {
            return "Error: " + e.getMessage();
        }
        if (tasks == null || tasks.isEmpty()) {
            return "Error: tasks 不能为空";
        }
        if (tasks.size() > MAX_PARALLEL) {
            return "Error: 一次最多 " + MAX_PARALLEL + " 个子 Agent，你给了 " + tasks.size() + " 个";
        }
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < tasks.size(); i++) {
                String task = tasks.get(i);
                int idx = i + 1;
                futures.add(pool.submit(
                        () -> spawn(task, "explore", cur.session(), cur.client(), cur.model(), cur.log(), idx)));
            }
            List<String> parts = new ArrayList<>();
            for (Future<String> f : futures) {
                parts.add(f.get());   // 顺序与提交一致
            }
            return String.join("\n\n", parts);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Error: 并行子 Agent 被中断";
        } catch (ExecutionException e) {   // spawn 内部已兜住异常，理论上到不了这里
            return "Error: " + e.getCause();
        }
    }

    // ---------- 内部 ----------

    /** 读当前运行上下文；套娃与裸调（不在 run 里）都在这里拦下。 */
    private static RunContext.Ctx current() {
        RunContext.Ctx cur = RunContext.CURRENT.get();
        if (cur == null) {
            throw new IllegalStateException("只能在 Agent 运行时调用");
        }
        if (cur.session().depth() >= MAX_DEPTH) {
            throw new IllegalStateException("子 Agent 不能再派生子 Agent");
        }
        return cur;
    }

    /** 派出一个子 Agent 跑完整任务并交回结论（中间过程不进父上下文）。 */
    private static String spawn(String task, String kind, Session parent, LlmClient client,
                                String model, Consumer<String> log, Integer idx) {
        String tag = "子Agent" + (idx == null ? "" : String.valueOf(idx));
        Session sub;
        try {
            sub = new Session(parent.name() + "/" + tag, parent.perms().workspace(), parent.sessionDir(),
                    parent.perms().ask(), false, toolset(parent.registry(), kind), SUB_SYSTEM,
                    parent.depth() + 1);
        } catch (IOException e) {
            return "[" + tag + " 出错] IOException: " + e.getMessage();
        }
        sub.perms().setMode(parent.perms().mode());   // 第 10 课：计划模式下派出去的子 Agent 也只能读
        String result;
        try {
            result = AgentRunner.run(sub, task, client, model,
                    m -> log.accept("  [" + tag + "] " + m), null, SUB_MAX_STEPS);
        } catch (Exception e) {
            String detail = e.getMessage() != null ? e.getMessage() : e.toString();
            return "[" + tag + " 出错] " + e.getClass().getSimpleName() + ": " + detail;
        }
        if (result.length() > RESULT_LIMIT) {
            result = result.substring(0, RESULT_LIMIT) + "\n...（子 Agent 的结论过长，已截断）";
        }
        return "[" + tag + " 的结论]\n" + result;
    }

    private static String stringArg(ObjectNode args, String field) {
        JsonNode node = args.path(field);
        if (!node.isString() || node.asString().isEmpty()) {
            throw new IllegalArgumentException("缺少字符串参数 '" + field + "'");
        }
        return node.asString();
    }

    private static List<String> stringList(JsonNode node) {
        if (!node.isArray()) {
            return List.of();   // 形状不对，交给「tasks 不能为空」的报错路径
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (item.isString()) {
                result.add(item.asString());
            }
        }
        return result;
    }
}
