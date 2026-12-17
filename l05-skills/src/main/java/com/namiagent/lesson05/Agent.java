package com.namiagent.lesson05;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Env;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.ToolCall;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.node.ObjectNode;

/**
 * NamiAgent 第 5 课：system prompt = 基础说明 + AGENTS.md + 技能目录（对应 lessons/lesson-05/agent.py）。
 *
 * <p>相比第 4 课：
 * <ol>
 *   <li>system prompt 不再是固定一段，而是每次启动用
 *       {@link #buildSystem(SkillsManager)} 现拼（项目说明常驻 + 技能摘要目录渐进式披露）；</li>
 *   <li>多了一个只读工具 load_skill（模型按需把技能正文读进上下文）；</li>
 *   <li>技能正文以 [skill] 开头，第 2 层清理不会把它换掉；技能目录对 write_file 只读。</li>
 * </ol>
 *
 * <p>运行方式（工作区默认是启动目录，可用环境变量 NAMI_WORKSPACE 指定；技能放
 * 工作区 skills/&lt;名字&gt;/SKILL.md，项目说明放工作区 AGENTS.md；会话存
 * NAMI_STATE_DIR，默认 ~/.nami-agent）：
 * <pre>  LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl l05-skills -am compile exec:java</pre>
 */
public final class Agent {

    public static final String MODEL = Env.getOrDefault("MODEL", OpenAiCompatibleClient.DEFAULT_MODEL);
    public static final int MAX_STEPS = 20;
    public static final int SOFT_LIMIT = 16000;
    public static final int HARD_LIMIT = 24000;

    public static final String BASE_SYSTEM =
            "你是一个能使用工具的助手，在用户的工作区内完成任务。必要时调用工具，完成后用简洁的语言汇报结果。";

    private Agent() {
    }

    /**
     * 上一次调用的真实 token 数（第 6 课会收进 Session）。
     * Python 原版用模块级字典当“跨函数共享的可变状态”，Java 用这个小类当“装着 int 的可变盒子”。
     */
    public static final class TokenUsage {
        private int promptTokens;

        public int promptTokens() {
            return promptTokens;
        }

        public void setPromptTokens(int value) {
            promptTokens = value;
        }
    }

    public static void main(String[] args) throws IOException {
        LlmClient client = OpenAiCompatibleClient.fromEnv();

        // 整个会话共用一个权限管理器："一直允许"记在它身上
        Path workspace = PermissionManager.workspaceFromEnv();
        // REPL 和权限确认必须共用同一个读取器（两边各自缓冲会吞掉对方的输入行）；也不要 close 它
        BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PermissionManager perms = new PermissionManager(
                workspace, (name, toolArgs) -> PermissionManager.askTerminal(stdin, System.out, name, toolArgs));

        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, perms.workspace());
        // 对应原版 import skills：把 load_skill 显式注册进工具表
        SkillsManager skills = new SkillsManager(perms.workspace());
        skills.registerTool(registry);

        runRepl(stdin, System.out, client, MODEL, registry, perms, Context.sessionDirFromEnv(), skills);
    }

    /** system prompt = 基础说明 + AGENTS.md 项目说明 + 技能摘要目录。 */
    public static String buildSystem(SkillsManager skills) throws IOException {
        return BASE_SYSTEM + skills.projectNotes() + skills.skillsSection();
    }

    public static void runRepl(
            BufferedReader in,
            PrintStream out,
            LlmClient client,
            String model,
            ToolRegistry registry,
            PermissionManager perms,
            Path sessionDir,
            SkillsManager skills) throws IOException {
        List<ChatMessage> messages = Context.loadSession(sessionDir, "default").orElseGet(Agent::newSession);
        messages.set(0, ChatMessage.system(buildSystem(skills)));   // 每次用最新的技能列表
        TokenUsage usage = new TokenUsage();   // 进程内跨轮共享；重开会话后从 0 重新积累
        while (true) {
            out.print("你> ");
            out.flush();
            String line = in.readLine();
            if (line == null) {
                out.println();
                break;
            }
            String q = line.strip();
            if (q.isEmpty()) {
                continue;
            }
            if (q.equals("exit") || q.equals("quit")) {
                break;
            }
            String answer = run(q, messages, client, model, registry, perms, usage);
            out.println("\n" + answer + "\n");
            Context.saveSession(sessionDir, "default", messages);
        }
    }

    /** 新会话的占位 system 消息：装载/新建后马上被 buildSystem 的结果覆盖。 */
    public static List<ChatMessage> newSession() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(""));
        return messages;
    }

    public static String run(
            String userInput,
            List<ChatMessage> messages,
            LlmClient client,
            ToolRegistry registry,
            PermissionManager perms,
            TokenUsage usage) {
        return run(userInput, messages, client, MODEL, registry, perms, usage);
    }

    public static String run(
            String userInput,
            List<ChatMessage> messages,
            LlmClient client,
            String model,
            ToolRegistry registry,
            PermissionManager perms,
            TokenUsage usage) {
        messages.add(ChatMessage.user(userInput));
        List<ObjectNode> schemas = registry.getSchemas();

        for (int step = 0; step < MAX_STEPS; step++) {
            // 用上一次调用的真实 token 数，决定这一轮要不要处理
            if (usage.promptTokens() > HARD_LIMIT) {
                List<ChatMessage> compacted = Context.compact(client, model, messages);
                // 对应原版 messages[:] = compact(...)；没有可压缩内容时 compact 原样返回
                // 同一个列表对象，此时不能 clear（会把它自己也清空），直接跳过原地替换
                if (compacted != messages) {
                    messages.clear();
                    messages.addAll(compacted);
                }
            } else if (usage.promptTokens() > SOFT_LIMIT) {
                Context.clearOldToolResults(messages);
            }

            ChatResponse resp = client.create(ChatRequest.of(model, messages, schemas));
            usage.setPromptTokens(resp.promptTokens());
            ChatMessage msg = resp.message();
            messages.add(msg);

            // 没有工具调用，说明模型给出了最终回答
            if (!msg.hasToolCalls()) {
                return msg.content() != null ? msg.content() : "";
            }

            // 模型可能一轮里请求多个工具，每个都必须回应：先过权限检查，通过了才执行
            for (ToolCall call : msg.toolCalls()) {
                String rawArgs = call.arguments();
                String preview = rawArgs.length() > 80 ? rawArgs.substring(0, 80) : rawArgs;
                System.out.println("🔧 " + call.name() + "(" + preview + ")");
                String result = handleCall(call, perms, registry);
                messages.add(ChatMessage.tool(call.id(), Context.truncateToolResult(result)));
            }
        }

        return "（达到最大步数，已停止）";
    }

    /** 解析参数 → 权限检查 → 执行。永远返回字符串。 */
    public static String handleCall(ToolCall call, PermissionManager perms, ToolRegistry registry) {
        String name = call.name();
        ObjectNode args;
        try {
            args = Json.parseObject(call.arguments());
        } catch (Exception e) {
            return "Error: 参数不是合法的 JSON";
        }

        Decision decision = perms.check(name, args);
        if (!decision.allowed()) {
            return "[权限拒绝] " + decision.reason();   // 拒绝也要回传，让模型换条路
        }
        return registry.execute(name, args);
    }
}
