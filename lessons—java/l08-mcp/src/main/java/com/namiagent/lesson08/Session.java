package com.namiagent.lesson08;

import com.namiagent.common.ChatMessage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 一个会话 = 一份 messages + 一个权限管理器 + 工具表 + 上一次的 token 数（对应 lessons/lesson-08/agent.py 的 Session）。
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

    /**
     * @param ask 权限确认回调（终端 REPL 传共享 stdin 的终端确认，Telegram 传聊天内确认）
     */
    public Session(String name, Path workspace, Path sessionDir,
                   PermissionManager.AskHandler ask, boolean persist) throws IOException {
        this.name = name;
        this.persist = persist;
        this.sessionDir = sessionDir;

        List<ChatMessage> saved = persist ? Context.loadSession(sessionDir, name).orElse(null) : null;
        this.messages = saved != null ? saved : placeholderSession();

        // 工具表 + 技能（对应原版模块级 TOOLS 与 import skills）
        SkillsManager skills = new SkillsManager(workspace);
        this.registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, workspace);
        skills.registerTool(registry);
        Scheduler.registerTools(registry);   // 第 7 课：import scheduler 注册定时任务工具
        McpManager.attach(registry);         // 第 8 课：接入 STATE_DIR/mcp.json 里配置的 MCP 服务器

        // system 每次启动都现拼：项目说明 + 技能目录可能变了
        this.messages.set(0, ChatMessage.system(AgentRunner.buildSystem(skills)));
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
