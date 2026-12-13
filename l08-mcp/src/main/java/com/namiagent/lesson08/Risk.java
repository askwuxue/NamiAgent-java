package com.namiagent.lesson08;

/**
 * 第 3 课引入的工具风险等级（第 4 课沿用，对应 lessons/lesson-04/permissions.py 的 Risk）。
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
