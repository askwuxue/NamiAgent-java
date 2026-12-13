package com.namiagent.lesson11;

import com.namiagent.common.Env;
import com.namiagent.common.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 权限与安全边界（第 3 课建立，第 4 课沿用，第 5 课起技能目录只读，对应 lessons/lesson-11/permissions.py）。
 *
 * 每次工具调用都要过三关：
 * 1. 硬规则：路径不许逃出工作区、命令不许命中危险模式——人也无法放行；
 * 2. 风险分级：只读工具直接放行，本次会话里已经“一直允许”的工具不再问；
 * 3. 人工确认：把将要执行的真实内容给人看，由人决定。
 */
public final class PermissionManager {

    /** 确认回复：answer 取 "y"（允许）、"n"（拒绝）、"a"（本次会话一直允许）；note 是拒绝原因，没有就是空串。 */
    public record AskReply(String answer, String note) {
    }

    /** 确认回调：终端、聊天渠道、无人值守、网页端各自实现，PermissionManager 本身不关心界面。 */
    @FunctionalInterface
    public interface AskHandler {
        AskReply ask(String toolName, ObjectNode args);
    }

    /**
     * 工具风险登记表。没登记的工具一律按 CONFIRM 处理。
     * 第 8 课起改为可变表：MCP 工具在运行期接入，safe_tools 里点名的要动态登记为 SAFE。
     */
    public static final Map<String, Risk> TOOL_RISK = createToolRisk();

    private static Map<String, Risk> createToolRisk() {
        Map<String, Risk> risk = new LinkedHashMap<>();
        risk.put("list_dir", Risk.SAFE);
        risk.put("read_file", Risk.SAFE);
        risk.put("load_skill", Risk.SAFE);       // 第 5 课：只读技能说明
        risk.put("list_tasks", Risk.SAFE);       // 第 7 课：只读任务列表
        risk.put("write_file", Risk.CONFIRM);
        risk.put("run_shell", Risk.CONFIRM);
        risk.put("fetch_url", Risk.CONFIRM);
        risk.put("schedule_task", Risk.CONFIRM); // 第 7 课
        risk.put("cancel_task", Risk.CONFIRM);   // 第 7 课
        risk.put("delegate", Risk.SAFE);          // 第 9 课：子 Agent 自己的每个操作照样过权限检查
        risk.put("delegate_parallel", Risk.SAFE);
        risk.put("update_plan", Risk.SAFE);       // 第 10 课：只是记一份待办清单
        risk.put("submit_plan", Risk.CONFIRM);    // 第 10 课：计划要你批准，确认界面展示完整计划
        risk.put("remember", Risk.CONFIRM);      // 第 11 课：每一条记忆都要你点头
        risk.put("search_sessions", Risk.SAFE);  // 第 11 课：只读
        return risk;
    }

    /** 允许“本次会话一直允许”的工具。run_shell 不在里面：每条命令都要过目。 */
    public static final Set<String> REMEMBERABLE = Set.of("write_file");

    /** 第 10 课：运行模式。"plan" 时只能读，由代码强制；"normal" 正常。 */
    private String mode = "normal";

    /** 明显的灾难性命令。注意：这是安全带，不是边界。 */
    public static final List<Pattern> SHELL_DENY_PATTERNS = List.of(
            Pattern.compile("\\brm\\s+(-[a-zA-Z]*[rf][a-zA-Z]*\\s+)+(/|~|\\*)"),  // rm -rf / ~ *
            Pattern.compile("\\bsudo\\b"),
            Pattern.compile("\\bmkfs\\b"),
            Pattern.compile("\\bdd\\s+if="),
            Pattern.compile(":\\(\\)\\s*\\{"),                                    // fork bomb
            Pattern.compile("(curl|wget)\\b.*\\|\\s*(sh|bash)\\b"),               // curl ... | sh
            Pattern.compile(">\\s*/dev/sd"));

    private static final int PREVIEW_MAX_CHARS = 400;

    /** Agent 只允许碰这个目录（已解析成真实路径）。默认是启动时的当前目录，可用环境变量 NAMI_WORKSPACE 覆盖。 */
    private final Path workspace;

    /** 本次会话里回答过“一直允许”的工具。 */
    private final Set<String> alwaysAllowed = new HashSet<>();

    private final AskHandler ask;

    public PermissionManager(Path workspace, AskHandler ask) {
        this.workspace = realPath(workspace);
        this.ask = Objects.requireNonNull(ask, "ask");
    }

    public Path workspace() {
        return workspace;
    }

    /** 第 10 课：当前运行模式（plan / normal）。 */
    public String mode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    /** 第 9 课：子 Agent 与父共用同一个确认回调（对应原版 ask=parent.perms.ask）。 */
    public AskHandler ask() {
        return ask;
    }

    /** 工作区取环境变量 NAMI_WORKSPACE，没有就用启动目录（对应原版模块级常量 WORKSPACE）。 */
    public static Path workspaceFromEnv() {
        return realPath(Path.of(Env.getOrDefault("NAMI_WORKSPACE", System.getProperty("user.dir"))));
    }

    /** Agent 的技能目录（workspace/skills，第 5 课起只读）。 */
    public Path skillsDir() {
        return realPath(workspace.resolve("skills"));
    }

    // ---------- 对外入口 ----------
    public Decision check(String name, ObjectNode args) {
        String tool = name != null ? name : "";
        ObjectNode safeArgs = args != null ? args : Json.mapper().createObjectNode();

        // 第 1 关：硬规则，人也无法放行
        String reason = hardLimits(tool, safeArgs);
        if (reason != null) {
            return new Decision(false, reason);
        }

        // 第 2 关：风险分级
        Risk risk = TOOL_RISK.getOrDefault(tool, Risk.CONFIRM);
        if (risk == Risk.DENY) {
            return new Decision(false, "工具 " + tool + " 被策略禁用。");
        }
        // 第 10 课：计划模式下，除了提交计划，一切有副作用的操作都拒绝，问都不问
        if ("plan".equals(mode) && risk != Risk.SAFE && !tool.equals("submit_plan")) {
            return new Decision(false, "当前是计划模式，只能读和调查。想好后调用 submit_plan 提交计划，批准后才能动手。");
        }
        if (risk == Risk.SAFE || alwaysAllowed.contains(tool)) {
            return Decision.allow();
        }

        // 第 3 关：人工确认
        return confirm(tool, safeArgs);
    }

    // ---------- 第 1 关 ----------
    private String hardLimits(String tool, ObjectNode args) {
        if (tool.equals("read_file") || tool.equals("write_file") || tool.equals("list_dir")) {
            JsonNode pathNode = args.path("path");
            // path 不是字符串时这里不判，类型问题交给工具层报错
            if (pathNode.isString() || pathNode.isMissingNode() || pathNode.isNull()) {
                String path = pathNode.isString() ? pathNode.asString() : ".";
                Optional<Path> resolved = resolveInWorkspace(workspace, path);
                if (resolved.isEmpty()) {
                    return "路径 '" + path + "' 在工作区 " + workspace + " 之外，禁止访问。";
                }
                // 第 5 课：技能目录只读，Agent 不能篡改自己的技能
                if (tool.equals("write_file") && resolved.get().startsWith(skillsDir())) {
                    return "技能目录是只读的，Agent 不能修改自己的技能。";
                }
            }
        }
        if (tool.equals("run_shell")) {
            JsonNode commandNode = args.path("command");
            String command = commandNode.isString() ? commandNode.asString() : "";
            for (Pattern pattern : SHELL_DENY_PATTERNS) {
                if (pattern.matcher(command).find()) {
                    return "命令命中危险模式，已被策略拦截：'" + command + "'";
                }
            }
        }
        return null;
    }

    // ---------- 第 3 关 ----------
    private Decision confirm(String tool, ObjectNode args) {
        AskReply reply = ask.ask(tool, args);
        String answer = reply != null && reply.answer() != null ? reply.answer() : "";

        if ("a".equals(answer) && REMEMBERABLE.contains(tool)) {
            alwaysAllowed.add(tool);
            return Decision.allow();
        }
        if ("y".equals(answer) || "a".equals(answer)) {
            return Decision.allow();
        }

        String msg = "用户拒绝了这次操作。";
        String note = reply != null ? reply.note() : null;
        if (note != null && !note.isEmpty()) {
            msg += "原因：" + note + "。";
        }
        msg += "不要重试同一操作；请换一种方式，或向用户说明你想做什么、为什么。";
        return new Decision(false, msg);
    }

    /** 终端确认（默认界面）：非交互终端（没有人可以回答）直接拒绝。 */
    public static AskReply askTerminal(BufferedReader in, PrintStream out, String toolName, ObjectNode args) {
        return askTerminal(in, out, toolName, args, System.console() != null);
    }

    static AskReply askTerminal(
            BufferedReader in, PrintStream out, String toolName, ObjectNode args, boolean interactive) {
        if (!interactive) {
            // 非交互环境（管道、脚本）没有人可以确认，默认拒绝
            return new AskReply("n", "当前是非交互环境，无法确认");
        }

        out.println("\n\u26A0\uFE0F  Agent 想执行：" + toolName);
        out.println(renderCall(toolName, args));
        boolean rememberable = REMEMBERABLE.contains(toolName);
        String options = "[y]允许 / [n]拒绝" + (rememberable ? " / [a]本次会话一直允许" : "");

        // 无效输入会一直重新提问，直到得到合法答案或输入结束
        String answer;
        do {
            String line = readAnswer(in, out, options + " > ");
            answer = line != null ? line.toLowerCase(Locale.ROOT) : null;
        } while (answer != null && !isValidAnswer(answer, rememberable));
        if (answer == null) {
            return new AskReply("n", "没有读到确认输入，默认拒绝");
        }

        String note = answer.equals("n") ? readAnswer(in, out, "拒绝原因（可选，回车跳过）> ") : "";
        return new AskReply(answer, note != null ? note : "");
    }

    private static boolean isValidAnswer(String answer, boolean rememberable) {
        return answer.equals("y") || answer.equals("n") || (answer.equals("a") && rememberable);
    }

    /** 打印提示语并读一行，去掉首尾空白；输入结束或读取失败返回 null。 */
    private static String readAnswer(BufferedReader in, PrintStream out, String prompt) {
        out.print(prompt);
        out.flush();
        try {
            String line = in.readLine();
            return line != null ? line.strip() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** 确认界面：展示将要执行的真实内容，而不是模型的自述。 */
    public static String renderCall(String toolName, ObjectNode args) {
        return renderCall(toolName, args, PREVIEW_MAX_CHARS);
    }

    public static String renderCall(String toolName, ObjectNode args, int maxChars) {
        if ("remember".equals(toolName)) {                       // 第 11 课：要记下什么，原文给人看
            String old = stringOrEmpty(args, "old");
            return "  " + stringOrEmpty(args, "action") + "：" + stringOrEmpty(args, "text")
                    + (old.isEmpty() ? "" : "\n  原来那条（包含）：" + old);
        }
        if ("submit_plan".equals(toolName)) {                    // 第 10 课：计划全文都要给人看
            return indent(stringOrEmpty(args, "plan"), "  ");
        }
        if ("run_shell".equals(toolName)) {
            return "  $ " + stringOrEmpty(args, "command");
        }
        if ("write_file".equals(toolName)) {
            String content = stringOrEmpty(args, "content");
            String preview = content.length() > maxChars
                    ? content.substring(0, maxChars) + "\n...（已截断，共 " + content.length() + " 字符）"
                    : content;
            return "  路径：" + displayArg(args, "path") + "\n" + indent(preview, "    ");
        }
        return "  " + Json.stringify(args);
    }

    /** 对应原版 textwrap.indent：给每个非空白行加前缀。 */
    static String indent(String text, String prefix) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].isBlank()) {
                lines[i] = prefix + lines[i];
            }
        }
        return String.join("\n", lines);
    }

    private static String stringOrEmpty(ObjectNode args, String field) {
        JsonNode node = args.path(field);
        return node.isString() ? node.asString() : "";
    }

    private static String displayArg(ObjectNode args, String field) {
        JsonNode node = args.path(field);
        if (node.isString()) {
            return node.asString();
        }
        return node.isValueNode() ? Json.stringify(node) : "";
    }

    // ---------- 工作区路径解析 ----------
    /**
     * 把路径解析成工作区内的真实绝对路径；不在工作区内返回 Optional.empty()。
     * 从左到右逐段拼接并跟随符号链接，所以 ../../etc/passwd、指向外部的软链接、
     * 以及“软链接/../x”这种按真实位置会跑出去的写法都会被识别。
     */
    public static Optional<Path> resolveInWorkspace(Path workspace, String pathStr) {
        Path root = realPath(workspace);
        Path absolute;
        try {
            Path target = Path.of(expandUserHome(pathStr));
            absolute = target.isAbsolute() ? target : root.resolve(target);
        } catch (InvalidPathException e) {
            return Optional.empty();
        }

        Path resolved = absolute.getRoot();
        try {
            for (Path segment : absolute) {
                resolved = resolved.resolve(segment);
                // 这一段真实存在（包括软链接本身）就立刻换成它的真实路径，后面的 ".." 才会按真实位置计算
                if (Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)) {
                    resolved = resolved.toRealPath();
                }
            }
        } catch (IOException e) {
            return Optional.empty();   // 读不到真实路径（如悬空软链接、链接成环）时一律按越界处理
        }
        resolved = resolved.normalize();
        return resolved.startsWith(root) ? Optional.of(resolved) : Optional.empty();
    }

    /** 规范真实路径：跟随符号链接并消掉 ".."；路径还不存在时退回普通的绝对路径（对应原版 Path.resolve()）。 */
    public static Path realPath(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        try {
            return absolute.toRealPath();
        } catch (IOException e) {
            return absolute;
        }
    }

    /** 对应原版 expanduser()：只处理 "~" 和 "~/" 开头两种写法。 */
    private static String expandUserHome(String pathStr) {
        String home = System.getProperty("user.home");
        if (pathStr.equals("~")) {
            return home;
        }
        if (pathStr.startsWith("~/")) {
            return home + pathStr.substring(1);
        }
        return pathStr;
    }
}
