package com.namiagent.lesson11;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.Json;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 11 课记忆的单元测试：7 个用例 1:1 移植自 lessons/lesson-11/tests/test_memory.py。
 */
class MemoryTest {

    @TempDir
    Path stateDir;     // 记忆文件所在目录（工作区之外）

    @TempDir
    Path sessionDir;   // 会话文件目录

    @TempDir
    Path workspace;

    private static final PermissionManager.AskHandler NO =
            (name, args) -> new PermissionManager.AskReply("n", "");

    @BeforeEach
    void useTempDirs() {
        Memory.MEMORY_FILE = stateDir.resolve("MEMORY.md");
        Memory.SESSIONS_DIR = sessionDir;
    }

    private Session session(String name) throws IOException {
        return new Session(name, workspace, sessionDir, NO, false);
    }

    private static ObjectNode args(String json) {
        return Json.parseObject(json);
    }

    // ---------- add / replace / remove / 上限 ----------

    @Test
    void addReplaceRemoveAndLimit() throws IOException {
        assertThat(Memory.remember("add", "用户喜欢简短的回答", "")).contains("已更新");
        assertThat(Memory.remember("add", "项目用 pnpm，不用 npm", "")).contains("已更新");
        assertThat(Memory.remember("replace", "项目用 pnpm（不是 npm）", "pnpm")).startsWith("已更新");
        assertThat(Memory.loadEntries())
                .containsExactly("用户喜欢简短的回答", "项目用 pnpm（不是 npm）");
        assertThat(Memory.remember("remove", "", "用户")).startsWith("已更新");
        assertThat(Memory.remember("remove", "", "不存在")).startsWith("Error");
        assertThat(Memory.remember("add", "x".repeat(3000), "")).startsWith("Error: 记忆会超过");
        assertThat(Memory.loadEntries()).containsExactly("项目用 pnpm（不是 npm）");   // 超限的没写进去
    }

    // ---------- 文件位置 ----------

    @Test
    void memoryFileOutsideWorkspace() {
        // 记忆在状态目录（工作区外）：Agent 的文件工具碰不到它，只能走 remember 工具
        assertThat(Memory.MEMORY_FILE.startsWith(workspace)).isFalse();
    }

    // ---------- 会话开始时的快照 ----------

    @Test
    void snapshotAtSessionStart() throws IOException {
        Memory.remember("add", "回答用中文", "");
        Session s = session("m1");
        assertThat(s.messages().get(0).content()).contains("回答用中文");
        Memory.remember("add", "新记的一条", "");
        assertThat(s.messages().get(0).content()).doesNotContain("新记的一条");   // 本会话不变
        assertThat(session("m2").messages().get(0).content()).contains("新记的一条");
    }

    // ---------- 每一条都要确认 ----------

    @Test
    void rememberNeedsConfirmationAndShowsText() {
        List<String> seen = new ArrayList<>();
        PermissionManager pm = new PermissionManager(workspace, (n, a) -> {
            seen.add(n);
            return new PermissionManager.AskReply("n", "不用记");
        });
        Decision d = pm.check("remember", args("{\"action\":\"add\",\"text\":\"用户住在上海\"}"));
        assertThat(d.allowed()).isFalse();
        assertThat(seen.get(0)).isEqualTo("remember");
    }

    @Test
    void unattendedTaskCannotWriteMemory() {
        PermissionManager pm = new PermissionManager(workspace, Scheduler.makeTaskAsk(new Scheduler.Task(
                "id", "spec", "prompt", 1, List.of("fetch_url", "write_file"), "task",
                "2026-01-01T00:00:00")));
        assertThat(pm.check("remember", args("{\"action\":\"add\",\"text\":\"x\"}")).allowed()).isFalse();
    }

    @Test
    void subagentCannotRemember() throws IOException {
        Session helper = session("helper");
        assertThat(SubAgentTools.toolset(helper.registry(), "worker")).doesNotContain("remember");
    }

    // ---------- 会话检索 ----------

    @Test
    void searchSessions() throws IOException {
        Context.saveSession(sessionDir, "old-chat", List.of(
                ChatMessage.system("s"),
                ChatMessage.user("上次那个 Redis 连接池超时的问题怎么解决的"),
                ChatMessage.assistant("把连接池上限从 10 调到 50，超时就消失了", null, null)));
        String out = Memory.searchSessions("连接池 超时");
        assertThat(out).contains("old-chat · assistant", "50");
        assertThat(Memory.searchSessions("完全无关的词")).startsWith("没有找到");
    }
}
