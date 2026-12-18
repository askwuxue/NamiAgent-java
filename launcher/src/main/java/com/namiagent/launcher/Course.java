package com.namiagent.launcher;

import java.util.List;
import java.util.Locale;

/** 浏览器只传课号。模块和 main 类始终来自这张表。 */
record Course(int number, String name, String module, String mainClass) {
    static final List<Course> ALL = List.of(
            course(1, "最小循环", "l01-minimal-loop", "MinimalAgent"),
            course(2, "工具注册表", "l02-tools", "Agent"),
            course(3, "权限", "l03-permissions", "Agent"),
            course(4, "上下文", "l04-context", "Agent"),
            course(5, "技能", "l05-skills", "Agent"),
            course(6, "聊天渠道", "l06-chat-apps", "AgentRunner"),
            course(7, "定时任务与心跳", "l07-scheduler-heartbeat", "AgentRunner"),
            course(8, "MCP", "l08-mcp", "AgentRunner"),
            course(9, "子 Agent", "l09-subagents", "AgentRunner"),
            course(10, "计划", "l10-planning", "AgentRunner"),
            course(11, "长期记忆", "l11-memory", "AgentRunner"));

    private static Course course(int number, String name, String module, String main) {
        return new Course(number, name, module, String.format(Locale.ROOT, "com.namiagent.lesson%02d.%s", number, main));
    }

    static Course of(int number) {
        if (number < 1 || number > ALL.size()) throw new IllegalArgumentException("未知课号");
        return ALL.get(number - 1);
    }
}
