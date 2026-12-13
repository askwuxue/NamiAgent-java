package com.namiagent.lesson11;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 10 课：待办清单与计划模式（对应 lessons/lesson-11/planning.py）。
 *
 * <p>两样东西，解决两个不同的问题：
 * <ul>
 *   <li>update_plan：长任务做到一半忘了还剩什么。让模型把步骤写下来，每做完一步就更新；
 *       旧版本的计划在上下文里已经没用了，原地换成一句话，只留最新一版；</li>
 *   <li>计划模式：动手之前先让人看一眼方案。只读由权限层强制（见 PermissionManager 的
 *       mode 判断），计划经用户批准（submit_plan 是 CONFIRM 级）才放行修改。</li>
 * </ul>
 *
 * <p>进不进计划模式由人决定（终端 / 任务输入 {@code /plan <任务>}），绝不交给模型自进——
 * 所以 {@link #enterPlanMode} 不是工具，只是入口处的一次改写。
 */
public final class Planning {

    /** 步骤状态 → 渲染符号（LinkedHashMap 保序：报错文案里枚举顺序稳定）。 */
    public static final Map<String, String> STATUS = createStatus();

    private static Map<String, String> createStatus() {
        Map<String, String> status = new LinkedHashMap<>();
        status.put("pending", "[ ]");
        status.put("in_progress", "[→]");
        status.put("completed", "[x]");
        return status;
    }

    public static final String PLAN_MARK = "[plan]";
    public static final String OLD_PLAN = "[plan] 这是旧版计划，已被后面的版本取代";

    public static final String PLAN_MODE_PREFIX =
            "[计划模式] 先调查，不要修改任何东西（有副作用的工具会被拒绝）。"
                    + "想清楚之后调用 submit_plan 提交一份分步骤的计划，等用户批准后再执行。\n任务：";

    /** 一个计划步骤（step 文字 + status 状态）。 */
    public record Step(String step, String status) {
    }

    private Planning() {
    }

    /** 注册 update_plan / submit_plan（对应原版模块加载时的 @tool 注册）。 */
    public static void registerTools(ToolRegistry registry) {
        ObjectNode updateParams = Json.mapper().createObjectNode();
        updateParams.put("type", "object");
        ObjectNode stepsProp = updateParams.putObject("properties").putObject("steps");
        stepsProp.put("type", "array");
        ObjectNode item = stepsProp.putObject("items");
        item.put("type", "object");
        ObjectNode itemProps = item.putObject("properties");
        itemProps.putObject("step").put("type", "string");
        ObjectNode statusProp = itemProps.putObject("status");
        statusProp.put("type", "string");
        statusProp.putArray("enum").add("pending").add("in_progress").add("completed");
        item.putArray("required").add("step").add("status");
        updateParams.putArray("required").add("steps");

        registry.register(
                "update_plan",
                "记录或更新当前任务的分步计划。步骤超过 3 步的任务，开始前先写计划；"
                        + "每完成一步就再调用一次，把状态改掉。同一时间最多一个步骤是 in_progress。"
                        + "每次都传完整的步骤列表。",
                updateParams,
                args -> updatePlan(args.path("steps")));

        ObjectNode submitParams = Json.mapper().createObjectNode();
        submitParams.put("type", "object");
        submitParams.putObject("properties")
                .putObject("plan")
                .put("type", "string")
                .put("description", "分步骤的完整计划，写清要改哪些文件、怎么验证");
        submitParams.putArray("required").add("plan");

        registry.register(
                "submit_plan",
                "计划模式下使用：提交完整的执行计划给用户审批。批准后退出计划模式，可以开始修改。",
                submitParams,
                args -> submitPlan(stringArg(args, "plan")));
    }

    // ---------- 工具实现（公开给测试直调） ----------

    /** update_plan 工具：校验并记录最新计划，折叠上下文里的旧版计划。 */
    public static String updatePlan(JsonNode stepsNode) {
        if (!stepsNode.isArray() || stepsNode.isEmpty()) {
            return "Error: steps 不能为空";
        }
        List<Step> steps = new ArrayList<>();
        JsonNode bad = null;
        for (JsonNode item : stepsNode) {
            String step = item.path("step").isString() ? item.path("step").asString() : null;
            String status = item.path("status").isString() ? item.path("status").asString() : null;
            if (step == null || step.isEmpty() || !STATUS.containsKey(status)) {
                bad = item;
                break;
            }
            steps.add(new Step(step, status));
        }
        if (bad != null) {
            return "Error: 步骤格式不对：" + Json.stringify(bad)
                    + "，status 只能是 " + String.join(", ", STATUS.keySet());
        }
        long inProgress = steps.stream().filter(s -> s.status().equals("in_progress")).count();
        if (inProgress > 1) {
            return "Error: 同一时间最多一个步骤是 in_progress";
        }

        Session session = currentSession();
        session.setPlan(steps);
        // 旧版本的计划在上下文里已经没用了，换成一句话，只留最新一版
        List<ChatMessage> messages = session.messages();
        for (int i = 0; i < messages.size(); i++) {
            ChatMessage m = messages.get(i);
            if ("tool".equals(m.role()) && m.content() != null && m.content().startsWith(PLAN_MARK)) {
                messages.set(i, m.withContent(OLD_PLAN));
            }
        }
        long done = steps.stream().filter(s -> s.status().equals("completed")).count();
        return PLAN_MARK + " 当前计划（" + done + "/" + steps.size() + " 完成）\n" + render(steps);
    }

    /** submit_plan 工具：能走到这里说明用户已在确认界面按过 y；切回 normal 放行后续修改。 */
    public static String submitPlan(String plan) {
        Session session = currentSession();
        if (!"plan".equals(session.perms().mode())) {
            return "Error: 当前不在计划模式，直接执行即可";
        }
        session.perms().setMode("normal");
        return "用户批准了计划。已退出计划模式，现在按计划执行；执行中如果需要偏离计划，先说明原因。";
    }

    /** 由用户触发（终端 / 聊天里输入 /plan 任务）：进不进计划模式，由人决定。 */
    public static String enterPlanMode(Session session, String task) {
        session.perms().setMode("plan");
        return PLAN_MODE_PREFIX + task;
    }

    // ---------- 内部 ----------

    private static Session currentSession() {
        RunContext.Ctx cur = RunContext.CURRENT.get();
        if (cur == null) {
            throw new IllegalStateException("只能在 Agent 运行时调用");
        }
        return cur.session();
    }

    private static String render(List<Step> steps) {
        List<String> lines = new ArrayList<>();
        for (Step s : steps) {
            lines.add(STATUS.get(s.status()) + " " + s.step());
        }
        return String.join("\n", lines);
    }

    private static String stringArg(ObjectNode args, String field) {
        JsonNode node = args.path(field);
        if (!node.isString() || node.asString().isEmpty()) {
            throw new IllegalArgumentException("缺少字符串参数 '" + field + "'");
        }
        return node.asString();
    }
}
