package com.namiagent.lesson11;

import com.namiagent.common.ChatMessage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.node.ObjectNode;

/**
 * 一个会话 = 一份 messages + 一个权限管理器 + 工具表 + 上一次的 token 数（对应 lessons/lesson-11/agent.py 的 Session）。
 *
 * <p>第 6 课的核心重构：把「会话状态」从模块级全局变量收拢成一个对象，
 * 终端 REPL 和 Telegram 机器人两个入口各自创建自己的 Session，共用同一个无状态的 AgentRunner。
 * persist=false 时完全读写内存（测试用），true 时每轮结束 save() 落盘到 STATE_DIR/sessions/&lt;name&gt;.json。
 */
public final class Session {

    private final String name;
    private final boolean persist;
    private final Path sessionDir;
    private final List<ChatMessage> messages;
    private final PermissionManager perms;
    private final ToolRegistry registry;
    private int promptTokens;
    /** 第 9 课：能用哪些工具（null 表示全部）。模型只能看见这份清单里的 schema，越界请求会被 handleCall 拒绝。 */
    private final Set<String> allowedTools;
    /** 第 9 课：自定义 system prompt（子 Agent 用，null 用默认）。 */
    private final String system;
    /** 第 9 课：派生层级（主 Agent 0，子 Agent 1，防套娃）。 */
    private final int depth;
    /** 第 10 课：最新一版待办清单（内存中，不落盘，对应原版 Session.plan）。 */
    private List<Planning.Step> plan = new ArrayList<>();

    /**
     * @param ask 权限确认回调（终端 REPL 传共享 stdin 的终端确认，Telegram 传聊天内确认）
     */
    public Session(String name, Path workspace, Path sessionDir,
                   PermissionManager.AskHandler ask, boolean persist) throws IOException {
        this(name, workspace, sessionDir, ask, persist, null, null, 0);
    }

    /**
     * 第 9 课新增：allowedTools 限定能用的工具（null 表示全部），system 可整体替换，depth 记录派生层级。
     * 子 Agent 就是一个这样的 Session：自己的工具清单、自己的 system、自己的深度。
     */
    public Session(String name, Path workspace, Path sessionDir, PermissionManager.AskHandler ask,
                   boolean persist, Set<String> allowedTools, String system, int depth) throws IOException {
        this.name = name;
        this.persist = persist;
        this.sessionDir = sessionDir;
        this.allowedTools = allowedTools != null ? Set.copyOf(allowedTools) : null;
        this.system = system;
        this.depth = depth;

        List<ChatMessage> saved = persist ? Context.loadSession(sessionDir, name).orElse(null) : null;
        this.messages = saved != null ? saved : placeholderSession();

        // 工具表 + 技能（对应原版模块级 TOOLS 与 import skills）
        SkillsManager skills = new SkillsManager(workspace);
        this.registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, workspace);
        skills.registerTool(registry);
        Scheduler.registerTools(registry);   // 第 7 课：import scheduler 注册定时任务工具
        McpManager.attach(registry);         // 第 8 课：接入 STATE_DIR/mcp.json 里配置的 MCP 服务器
        SubAgentTools.registerTools(registry); // 第 9 课：import subagent 注册 delegate
        Planning.registerTools(registry);       // 第 10 课：import planning 注册计划工具
        Memory.registerTools(registry);         // 第 11 课：import memory 注册记忆工具

        // system 每次启动都现拼：项目说明 + 技能目录可能变了（子 Agent 传入自己的 system）
        String systemPrompt = system != null && !system.isEmpty()
                ? system
                : AgentRunner.buildSystem(skills);
        this.messages.set(0, ChatMessage.system(systemPrompt));
        this.perms = new PermissionManager(workspace, ask);
    }

    private static List<ChatMessage> placeholderSession() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(""));   // 占位，构造时立刻被 buildSystem 覆盖
        return messages;
    }

    public String name() {
        return name;
    }

    /** 会话消息本体（可变列表）：AgentRunner 直接往里追加，bot 回滚时整体替换。 */
    public List<ChatMessage> messages() {
        return messages;
    }

    public PermissionManager perms() {
        return perms;
    }

    public ToolRegistry registry() {
        return registry;
    }

    /** 第 9 课：能用哪些工具（null 表示全部）。 */
    public Set<String> allowedTools() {
        return allowedTools;
    }

    /** 第 9 课：派生层级。 */
    public int depth() {
        return depth;
    }

    /** 会话文件目录（子 Agent 复用父的；persist=false 时用不到）。 */
    public Path sessionDir() {
        return sessionDir;
    }

    /** 第 10 课：当前计划（最新一版）。 */
    public List<Planning.Step> plan() {
        return plan;
    }

    public void setPlan(List<Planning.Step> steps) {
        this.plan = steps;
    }

    /** 第 9 课：发给模型的工具 schema，按 allowedTools 过滤（null = 全部，对应原版 Session.schemas）。 */
    public List<ObjectNode> schemas() {
        List<ObjectNode> all = registry.getSchemas();
        if (allowedTools == null) {
            return all;
        }
        return all.stream()
                .filter(s -> allowedTools.contains(s.path("function").path("name").asString()))
                .toList();
    }

    /** 上一次调用模型返回的真实 prompt token 数（驱动第 2、3 层治理）。 */
    public int promptTokens() {
        return promptTokens;
    }

    public void setPromptTokens(int value) {
        promptTokens = value;
    }

    /** 每轮对话结束调用；persist=false 时是空操作（测试不落盘）。 */
    public void save() throws IOException {
        if (persist) {
            Context.saveSession(sessionDir, name, messages);
        }
    }
}
