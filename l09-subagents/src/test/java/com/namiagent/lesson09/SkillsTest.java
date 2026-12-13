package com.namiagent.lesson09;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 第 5 课 SkillsManager 的单元测试：5 个用例 1:1 移植自 lessons/lesson-09/tests/test_skills.py。
 */
class SkillsTest {

    @TempDir
    Path workspace;

    private SkillsManager skills;

    // @TempDir 在实例构造之后才注入，字段初始化器里拿到的是 null，必须在 @BeforeEach 里构造
    @BeforeEach
    void setUp() {
        skills = new SkillsManager(workspace);
    }

    private Path writeSkill(String name, String text) throws IOException {
        Path dir = workspace.resolve("skills").resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), text, StandardCharsets.UTF_8);
        return dir;
    }

    @Test
    void parseSkill() {
        SkillsManager.ParsedSkill parsed = SkillsManager.parseSkill(
                "---\nname: a\ndescription: 做 A: 带冒号\n---\n正文");
        assertThat(parsed.meta()).isEqualTo(Map.of("name", "a", "description", "做 A: 带冒号"));
        assertThat(parsed.body()).isEqualTo("正文");
        // 无 frontmatter、或没有闭合 ---，都当作没有 frontmatter
        assertThat(SkillsManager.parseSkill("无 frontmatter").meta()).isEmpty();
        assertThat(SkillsManager.parseSkill("---\nname: a\n没闭合").meta()).isEmpty();
        assertThat(SkillsManager.parseSkill("---\nname: a\n没闭合").body()).isEqualTo("---\nname: a\n没闭合");
    }

    @Test
    void discoverAndLoad() throws IOException {
        Path dir = writeSkill("git-commit", "---\nname: git-commit\ndescription: 写提交信息\n---\n规则正文");
        writeSkill("broken", "---\nname: broken\n---\n没有描述");
        Files.writeString(dir.resolve("template.txt"), "x", StandardCharsets.UTF_8);

        Map<String, SkillsManager.Skill> found = skills.discover();
        assertThat(found).containsKey("git-commit");
        assertThat(found).doesNotContainKey("broken");   // 缺 description 的跳过

        assertThat(skills.skillsSection(found)).contains("git-commit：写提交信息");

        String out = skills.loadSkill("git-commit");
        assertThat(out).startsWith("[skill] git-commit");
        assertThat(out).contains("规则正文").contains("template.txt");
        assertThat(skills.loadSkill("nope")).startsWith("Error");
    }

    @Test
    void skillDirReadonlyEvenIfUserSaysYes() {
        PermissionManager pm = new PermissionManager(workspace,
                (name, args) -> new PermissionManager.AskReply("y", ""));
        assertThat(pm.check("write_file", com.namiagent.common.Json.parseObject(
                "{\"path\":\"skills/x/SKILL.md\",\"content\":\"\"}")).allowed()).isFalse();
        assertThat(pm.check("write_file", com.namiagent.common.Json.parseObject(
                "{\"path\":\"notes.txt\",\"content\":\"\"}")).allowed()).isTrue();
    }

    @Test
    void clearKeepsSkill() {
        List<ChatMessage> msgs = new ArrayList<>();
        msgs.add(ChatMessage.system(""));
        msgs.add(ChatMessage.tool("s", "[skill] x\n正文"));
        for (int i = 0; i < 5; i++) {
            msgs.add(ChatMessage.tool(String.valueOf(i), "r" + i));
        }
        Context.clearOldToolResults(msgs, 1);
        // 技能内容不清理
        assertThat(msgs.get(1).content()).startsWith("[skill]");
        // 其余 5 条里保留最近 1 条，前 4 条换占位符
        List<String> rest = msgs.subList(2, msgs.size()).stream().map(ChatMessage::content).toList();
        assertThat(rest).containsExactly(
                Context.PLACEHOLDER, Context.PLACEHOLDER, Context.PLACEHOLDER, Context.PLACEHOLDER, "r4");
    }

    @Test
    void agentsMdInNotes() throws IOException {
        Files.writeString(workspace.resolve("AGENTS.md"), "测试命令是 pytest -q", StandardCharsets.UTF_8);
        assertThat(skills.projectNotes()).contains("pytest -q");
        assertThat(skills.projectNotes()).startsWith("\n\n## 项目说明（来自 AGENTS.md）\n");
    }
}
