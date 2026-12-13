package com.namiagent.lesson03;

/**
 * 第 3 课：工具风险等级（对应 lessons/lesson-03/permissions.py 的 Risk）。
 * 没登记在 {@link PermissionManager#TOOL_RISK} 里的工具一律按 {@link #CONFIRM} 处理。
 */
public enum Risk {
    /** 只读：直接放行 */
    SAFE,
    /** 有副作用：问人 */
    CONFIRM,
    /** 永远不允许 */
    DENY
}
