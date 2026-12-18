package com.namiagent.lesson10;

import com.namiagent.common.CourseTools;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 第 5 课新增：技能——按需加载的能力说明书（对应 lessons/lesson-10/skills.py）。
 *
 * <p>两级注入 system prompt：
 * <ol>
 *   <li>项目说明：工作区根目录的 AGENTS.md（截前 3000 字）每次都常驻；</li>
 *   <li>技能目录：workspace/skills/&lt;name&gt;/SKILL.md 只把「- 名字：描述」的摘要目录拼进 prompt，
 *       正文等模型判断任务匹配后用 load_skill 工具按需读取（渐进式披露）。</li>
 * </ol>
 *
 * <p>对应原版模块级函数 parse_skill / discover / skills_section / project_notes / load_skill；
 * Python 靠「import 即注册」把 load_skill 挂进工具表，Java 在 main 里显式调
 * {@link #registerTool(ToolRegistry)}（台账 #42 讲过两种注册方式的差别）。
 */
public final class SkillsManager {

    /** 技能正文的标记前缀：Context 第 2 层清理会跳过以它开头的工具结果。 */
    public static final String SKILL_MARK = "[skill]";

    /** AGENTS.md 最多拼进 system prompt 的字符数。 */
    public static final int MAX_NOTES_CHARS = 3000;

    private final Path workspace;

    public SkillsManager(Path workspace) {
        this.workspace = PermissionManager.realPath(workspace);
    }

    /** 对应原版 SKILLS_DIR = WORKSPACE / "skills"。 */
    public Path skillsDir() {
        return workspace.resolve("skills");
    }

    /** 一个被发现的技能：frontmatter 里的名字与描述 + SKILL.md 的路径。 */
    public record Skill(String name, String description, Path path) {
    }

    /** frontmatter 解析结果：键值对 + 去掉头尾空白后的正文。 */
    public record ParsedSkill(Map<String, String> meta, String body) {
    }

    /**
     * 拆出 frontmatter（两行 --- 之间的 key: value）和正文。
     * 没有开头 ---、或没有闭合 --- 时，当作没有 frontmatter，整段都是正文。
     */
    public static ParsedSkill parseSkill(String text) {
        List<String> lines = List.of(text.split("\\R", -1));
        if (lines.isEmpty() || !lines.get(0).strip().equals("---")) {
            return new ParsedSkill(Map.of(), text.strip());
        }
        Map<String, String> meta = new LinkedHashMap<>();
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.strip().equals("---")) {
                String body = String.join("\n", lines.subList(i + 1, lines.size())).strip();
                return new ParsedSkill(Map.copyOf(meta), body);
            }
            // partition(":") 只认第一个冒号：值里还可以有冒号
            int colon = line.indexOf(':');
            if (colon >= 0) {
                meta.put(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
            }
        }
        return new ParsedSkill(Map.of(), text.strip());   // 没有闭合的 ---
    }

    /**
     * 扫描 skills 目录下每个子目录里的 SKILL.md。
     * frontmatter 缺 description 的跳过（打印提示）；名字缺省用目录名。
     * 每次调用都重新扫描，技能文件变化后不需要重启。
     */
    public Map<String, Skill> discover() throws IOException {
        return discover(skillsDir());
    }

    public Map<String, Skill> discover(Path skillsDir) throws IOException {
        Map<String, Skill> found = new LinkedHashMap<>();
        if (!Files.isDirectory(skillsDir)) {
            return found;
        }
        List<Path> skillFiles;
        try (Stream<Path> dirs = Files.list(skillsDir)) {
            // 目录遍历流必须用 try-with-resources 及时关闭（打开着文件描述符）
            skillFiles = dirs.filter(Files::isDirectory)
                    .map(dir -> dir.resolve("SKILL.md"))
                    .filter(Files::isRegularFile)
                    .sorted()
                    .toList();
        }
        for (Path file : skillFiles) {
            ParsedSkill parsed = parseSkill(Files.readString(file, StandardCharsets.UTF_8));
            String dirName = file.getParent().getFileName().toString();
            String name = parsed.meta().getOrDefault("name", "").isEmpty()
                    ? dirName
                    : parsed.meta().get("name");
            if (parsed.meta().getOrDefault("description", "").isEmpty()) {
                CourseTools.log("[skills] 跳过 " + file + "：缺少 description");
                continue;
            }
            found.put(name, new Skill(name, parsed.meta().get("description"), file));
        }
        return found;
    }

    /** 技能摘要目录（拼进 system prompt 的部分）。没有技能时返回空串。 */
    public String skillsSection() throws IOException {
        return skillsSection(discover());
    }

    public String skillsSection(Map<String, Skill> found) {
        if (found.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        lines.add("");
        lines.add("## 可用技能");
        lines.add("下面只列出技能的名字和用途。当任务和某个技能的用途匹配时，"
                + "先调用 load_skill 读取完整说明，再按说明执行。");
        found.forEach((name, skill) -> lines.add("- " + name + "：" + skill.description()));
        return String.join("\n", lines);
    }

    /** 项目级说明：工作区根目录的 AGENTS.md，每次都放进 system prompt（没有返回空串）。 */
    public String projectNotes() throws IOException {
        Path p = workspace.resolve("AGENTS.md");
        if (!Files.isRegularFile(p)) {
            return "";
        }
        String text = Files.readString(p, StandardCharsets.UTF_8);
        if (text.length() > MAX_NOTES_CHARS) {
            text = text.substring(0, MAX_NOTES_CHARS);
        }
        return "\n\n## 项目说明（来自 AGENTS.md）\n" + text;
    }

    /** 把 load_skill 注册进工具表（对应原版 import skills 的注册副作用）。 */
    public void registerTool(ToolRegistry registry) {
        registry.register(
                "load_skill",
                "读取一个技能的完整说明。任务和「可用技能」列表里某个技能的用途匹配时调用。",
                ToolRegistry.stringParams("name", "技能名"),
                args -> loadSkill(args.path("name").isString() ? args.path("name").asString() : ""));
    }

    /** load_skill 工具本体：返回技能正文，前缀带 [skill] 标记（清理层会保留它）。 */
    public String loadSkill(String name) throws IOException {
        Map<String, Skill> found = discover();
        Skill skill = found.get(name);
        if (skill == null) {
            String available = found.isEmpty() ? "无" : String.join(", ", found.keySet());
            return "Error: 没有名为 '" + name + "' 的技能，可用：" + available;
        }
        Path path = skill.path();
        String body = parseSkill(Files.readString(path, StandardCharsets.UTF_8)).body();

        // 同目录里除 SKILL.md 外的辅助脚本 / 参考文件，提示模型它们的存在
        List<String> extras;
        try (Stream<Path> siblings = Files.list(path.getParent())) {
            extras = siblings.map(p -> p.getFileName().toString())
                    .filter(n -> !n.equals("SKILL.md"))
                    .sorted()
                    .toList();
        }
        Path rel = workspace.relativize(path.getParent());
        String note = extras.isEmpty()
                ? ""
                : "\n\n（技能目录 " + rel + "/ 下还有：" + String.join(", ", extras) + "）";
        return SKILL_MARK + " " + name + "\n" + body + note;
    }
}
