package com.namiagent.lesson10;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 10 课计划模式的单元测试：6 个用例 1:1 移植自 lessons/lesson-10/tests/test_planning.py。
 */
class PlanningTest {

    @TempDir
    Path tempDir;      // 工作区

    @TempDir
    Path sessionDir;

    private static final PermissionManager.AskHandler NO =
            (name, args) -> new PermissionManager.AskReply("n", "");

    @AfterEach
    void resetContext() {
        RunContext.CURRENT.remove();
    }

    private Session session(String name) throws IOException {
        return new Session(name, tempDir, sessionDir, NO, false);
    }

    private static ObjectNode args(String json) {
        return Json.parseObject(json);
    }

    /** 一台“照剧本演”的假模型：按顺序吐出 script 里的回复，并记录收到的请求。 */
    private static LlmClient scripted(List<ChatMessage> script, List<ChatRequest> captured) {
        Deque<ChatMessage> deque = new ArrayDeque<>(script);
        return req -> {
            if (captured != null) {
                captured.add(req);
            }
            return new ChatResponse(deque.removeFirst(), new Usage(120, 30));
        };
    }

    // ---------- 计划模式硬拦截 ----------

    @Test
    void planModeBlocksWritesEvenIfUserSaysYes() throws IOException {
        PermissionManager pm = new PermissionManager(tempDir,
                (n, a) -> new PermissionManager.AskReply("a", ""));
        pm.check("write_file", args("{\"path\":\"x.txt\",\"content\":\"\"}"));   // 先“一直允许”写文件
        pm.setMode("plan");
        assertThat(pm.check("write_file", args("{\"path\":\"x.txt\",\"content\":\"\"}")).allowed()).isFalse();
        assertThat(pm.check("run_shell", args("{\"command\":\"ls\"}")).allowed()).isFalse();
        assertThat(pm.check("read_file", args("{\"path\":\"x.txt\"}")).allowed()).isTrue();      // 读照常
        assertThat(pm.check("submit_plan", args("{\"plan\":\"1. ...\"}")).allowed()).isTrue();   // 提交计划要问人
    }

    // ---------- 批准解锁 ----------

    @Test
    void approvedPlanUnlocksWrites() throws IOException {
        LlmClient client = scripted(List.of(
                ChatMessage.assistant(null, null, List.of(ToolCall.function("c1", "write_file",
                        "{\"path\":\"plan-test.txt\",\"content\":\"x\"}"))),   // 计划模式下想写
                ChatMessage.assistant(null, null, List.of(ToolCall.function("c2", "submit_plan",
                        "{\"plan\":\"1. 写 plan-test.txt\"}"))),
                ChatMessage.assistant(null, null, List.of(ToolCall.function("c3", "write_file",
                        "{\"path\":\"plan-test.txt\",\"content\":\"x\"}"))),
                ChatMessage.assistant("完成", null, null)), null);

        List<String> asked = new ArrayList<>();
        Session s = new Session("p1", tempDir, sessionDir, (n, a) -> {
            asked.add(n);
            return new PermissionManager.AskReply("y", "");
        }, false);
        AgentRunner.run(s, Planning.enterPlanMode(s, "建个文件"), client, "fake-model", msg -> {
        }, null);

        List<String> tools = s.messages().stream()
                .filter(m -> "tool".equals(m.role()))
                .map(ChatMessage::content)
                .toList();
        assertThat(tools.get(0)).startsWith("[权限拒绝] 当前是计划模式");
        assertThat(tools.get(1)).contains("用户批准了计划");
        assertThat(tools.get(2)).startsWith("已写入");
        assertThat(asked).containsExactly("submit_plan", "write_file");   // 计划模式下的写入根本没问人
        assertThat(s.perms().mode()).isEqualTo("normal");
        assertThat(tempDir.resolve("plan-test.txt")).exists();
    }

    // ---------- 拒绝保持锁定 ----------

    @Test
    void rejectedPlanStaysInPlanMode() throws IOException {
        LlmClient client = scripted(List.of(
                ChatMessage.assistant(null, null, List.of(ToolCall.function("c1", "submit_plan",
                        "{\"plan\":\"删库\"}"))),
                ChatMessage.assistant("好的，我改计划", null, null)), null);
        Session s = new Session("p2", tempDir, sessionDir,
                (n, a) -> new PermissionManager.AskReply("n", "别删库"), false);
        AgentRunner.run(s, Planning.enterPlanMode(s, "清理"), client, "fake-model", msg -> {
        }, null);
        assertThat(s.messages().get(3).content()).contains("别删库");
        assertThat(s.perms().mode()).isEqualTo("plan");
    }

    // ---------- 只留最新一版计划 ----------

    @Test
    void updatePlanKeepsOnlyLatest() throws IOException {
        String steps1 = "[{\"step\":\"读代码\",\"status\":\"in_progress\"},{\"step\":\"改代码\",\"status\":\"pending\"}]";
        String steps2 = "[{\"step\":\"读代码\",\"status\":\"completed\"},{\"step\":\"改代码\",\"status\":\"in_progress\"}]";
        LlmClient client = scripted(List.of(
                ChatMessage.assistant(null, null, List.of(ToolCall.function("c1", "update_plan",
                        "{\"steps\":" + steps1 + "}"))),
                ChatMessage.assistant(null, null, List.of(ToolCall.function("c2", "update_plan",
                        "{\"steps\":" + steps2 + "}"))),
                ChatMessage.assistant("ok", null, null)), null);
        Session s = session("p3");
        AgentRunner.run(s, "做事", client, "fake-model", msg -> {
        }, null);

        List<String> tools = s.messages().stream()
                .filter(m -> "tool".equals(m.role()))
                .map(ChatMessage::content)
                .toList();
        assertThat(tools.get(0)).isEqualTo(Planning.OLD_PLAN);
        assertThat(tools.get(1)).startsWith("[plan] 当前计划（1/2 完成）").contains("[→] 改代码");
        assertThat(s.plan()).containsExactly(
                new Planning.Step("读代码", "completed"),
                new Planning.Step("改代码", "in_progress"));
    }

    // ---------- 入参校验 ----------

    @Test
    void planSchemasMatchValidationOrderAndRequirePlanText() {
        ToolRegistry registry = new ToolRegistry();
        Planning.registerTools(registry);
        var schemas = registry.getSchemas();
        var update = schemas.getFirst().path("function");
        assertThat(update.path("name").asString()).isEqualTo("update_plan");
        var statuses = update.path("parameters").path("properties").path("steps")
                .path("items").path("properties").path("status").path("enum");
        assertThat(statuses).isEqualTo(Json.parse("[\"pending\",\"in_progress\",\"completed\"]"));
        assertThat(Planning.updatePlan(Json.parse("[{\"step\":\"a\",\"status\":\"done\"}]")))
                .endsWith("status 只能是 pending, in_progress, completed");

        var submit = schemas.getLast().path("function");
        assertThat(submit.path("name").asString()).isEqualTo("submit_plan");
        assertThat(submit.path("parameters")).isEqualTo(Json.parse("""
                {"type":"object","properties":{"plan":{"type":"string",
                "description":"分步骤的完整计划，写清要改哪些文件、怎么验证"}},"required":["plan"]}
                """));
        assertThat(registry.execute("submit_plan", args("{\"plan\":\"\"}")))
                .isEqualTo("Error: IllegalArgumentException: 缺少字符串参数 'plan'");
    }

    @Test
    void updatePlanValidation() throws IOException {
        Session s = session("p4");
        RunContext.CURRENT.set(new RunContext.Ctx(s, null, "m", msg -> {
        }));
        try {
            String two = "[{\"step\":\"a\",\"status\":\"in_progress\"},{\"step\":\"b\",\"status\":\"in_progress\"}]";
            assertThat(Planning.updatePlan(Json.parse(two))).startsWith("Error");
        } finally {
            RunContext.CURRENT.remove();
        }
    }

    // ---------- 子 Agent 继承计划模式 ----------

    @Test
    void subagentInheritsPlanMode() throws IOException {
        Session helper = session("helper");
        assertThat(SubAgentTools.toolset(helper.registry(), "worker")).doesNotContain("submit_plan");

        LlmClient client = scripted(List.of(
                ChatMessage.assistant(null, null, List.of(ToolCall.function("p", "delegate",
                        "{\"task\":\"写文件\",\"kind\":\"worker\"}"))),
                ChatMessage.assistant(null, null, List.of(ToolCall.function("s", "write_file",
                        "{\"path\":\"sub-plan.txt\",\"content\":\"x\"}"))),
                ChatMessage.assistant("被拒了", null, null),
                ChatMessage.assistant("子 Agent 写不了", null, null)), null);
        Session s = new Session("p5", tempDir, sessionDir,
                (n, a) -> new PermissionManager.AskReply("y", ""), false);
        s.perms().setMode("plan");
        AgentRunner.run(s, "试试", client, "fake-model", msg -> {
        }, null);
        assertThat(tempDir.resolve("sub-plan.txt")).doesNotExist();
    }

    @Test
    void browserPlanRequiresFullReviewThenSeparateWriteApproval() throws IOException {
        String plan = "第一行\n" + "核对".repeat(500) + "\n计划末尾";
        ToolCall submit = ToolCall.function("submit", "submit_plan",
                Json.stringify(Json.mapper().createObjectNode().put("plan", plan)));
        ToolCall write = ToolCall.function("write", "write_file", "{\"path\":\"plan.txt\",\"content\":\"x\"}");
        List<String> asked = new ArrayList<>();
        Session session = new Session("default", tempDir, sessionDir, (name, args) -> {
            asked.add(name);
            if (name.equals("submit_plan")) {
                assertThat(PermissionManager.renderCall(name, args))
                        .contains("第一行", "核对".repeat(500), "计划末尾");
            }
            return new PermissionManager.AskReply(asked.size() == 2 ? "y" : "n", "只审阅");
        }, false);
        var client = scripted(List.of(
                ChatMessage.assistant(null, null, List.of(submit, write)),
                ChatMessage.assistant("仍然只读"),
                ChatMessage.assistant(null, null, List.of(submit, write)),
                ChatMessage.assistant("已审阅")), null);
        assertThat(AgentRunner.runBrowserTurn(session, "  /plan 调查 \n", client)).isEqualTo("仍然只读");
        assertThat(session.messages().get(1).content()).isEqualTo(Planning.PLAN_MODE_PREFIX + "调查");
        assertThat(session.perms().mode()).isEqualTo("plan");
        assertThat(asked).containsExactly("submit_plan");
        String followup = "  再提交\n    先确认  ";
        assertThat(AgentRunner.runBrowserTurn(session, followup, client)).isEqualTo("已审阅");
        assertThat(session.messages()).contains(ChatMessage.user(followup));
        assertThat(session.perms().mode()).isEqualTo("normal");
        assertThat(asked).containsExactly("submit_plan", "submit_plan", "write_file");
        assertThat(tempDir.resolve("plan.txt")).doesNotExist();
    }
}
