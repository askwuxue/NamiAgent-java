package com.namiagent.lesson08;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Env;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.core.type.TypeReference;

/**
 * 第 4 课新增：上下文三层治理与会话持久化（对应 lessons/lesson-08/context.py，第 5 课起技能内容不清理）。
 *
 * <p>三层治理，按代价从轻到重：
 * <ol>
 *   <li>截断（第 1 层）：单个工具结果超长时只保留首尾各一半——首尾信息最关键；</li>
 *   <li>清理（第 2 层，软限）：上下文快满时把较早的工具结果换成占位文本。只改 content，
 *       绝不删除消息节点，否则会破坏 assistant.tool_calls 与 tool 消息的配对导致 API 400；</li>
 *   <li>压缩（第 3 层，硬限）：把旧对话让模型压缩成一段摘要，且严格在 user 消息边界切分，
 *       保证保留下来的最近几轮配对完整。</li>
 * </ol>
 *
 * <p>会话持久化：程序自己的状态（会话记录、后面的定时任务）放在工作区之外，
 * Agent 的文件工具碰不到（对应原版 STATE_DIR 的设计意图）。
 */
public final class Context {

    /** 单个工具结果最多保留的字符数（第 1 层）。 */
    public static final int MAX_TOOL_CHARS = 4000;

    /** 清理时，保留最近几条工具结果原文（第 2 层）。 */
    public static final int KEEP_RECENT_TOOL_RESULTS = 3;

    /** 压缩时，原样保留最近几轮用户对话（第 3 层）。 */
    public static final int KEEP_LAST_TURNS = 2;

    /** 第 2 层清理时替换旧工具结果的占位文本。 */
    public static final String PLACEHOLDER = "[旧工具结果已清理，如需要请重新调用工具]";

    /** 第 5 课：以这些前缀开头的工具结果不清理（技能正文要让模型一直看得到）。 */
    public static final List<String> KEEP_PREFIXES = List.of("[skill]");

    public static final String SUMMARY_PROMPT = """
            你是对话摘要器。把下面这段 Agent 的历史对话压缩成摘要，要求：
            1. 保留：用户的目标、已完成的步骤、关键结论、重要的文件路径和参数、尚未解决的问题
            2. 丢弃：寒暄、重复内容、工具返回的大段原文
            3. 用简洁的条目写，不要超过 500 字
            只输出摘要本身。""";

    private Context() {
    }

    // ---------- 状态目录 ----------
    // 环境变量 NAMI_STATE_DIR 覆盖，默认 ~/.nami-agent；会话存 STATE_DIR/sessions/<name>.json。
    // 每次调用都重新读环境变量，而不是启动时固定一份，方便测试与多环境注入。

    /** 程序自己的状态目录（对应原版模块级常量 STATE_DIR）。 */
    public static Path stateDirFromEnv() {
        Path defaultDir = Path.of(System.getProperty("user.home"), ".nami-agent");
        return Path.of(Env.getOrDefault("NAMI_STATE_DIR", defaultDir.toString()));
    }

    /** 会话文件所在目录（对应原版 SESSION_DIR = STATE_DIR / "sessions"）。 */
    public static Path sessionDirFromEnv() {
        return stateDirFromEnv().resolve("sessions");
    }

    // ---------- 第 1 层：截断工具结果 ----------

    public static String truncateToolResult(String text) {
        return truncateToolResult(text, MAX_TOOL_CHARS);
    }

    /**
     * 超过 limit 时保留头 limit/2 + 中间省略说明 + 尾 limit/2。
     * 超出的字符数 = text.length() - limit，写在省略说明里让模型知道丢了多少。
     */
    public static String truncateToolResult(String text, int limit) {
        if (text.length() <= limit) {
            return text;
        }
        int half = limit / 2;
        return text.substring(0, half)
                + "\n...[中间省略 " + (text.length() - limit) + " 字符]...\n"
                + text.substring(text.length() - half);
    }

    // ---------- 第 2 层：清理旧的工具结果（只改内容，不删消息） ----------

    public static void clearOldToolResults(List<ChatMessage> messages) {
        clearOldToolResults(messages, KEEP_RECENT_TOOL_RESULTS);
    }

    /**
     * 保留最近 keep 条 tool 消息的原文，更早的只把 content 换成 {@link #PLACEHOLDER}。
     * 消息条数、顺序、tool_call_id 全都不动——删掉任何一条都会让配对断裂。
     * 第 5 课起：以 {@link #KEEP_PREFIXES} 开头的工具结果（技能正文）不参与清理——
     * 技能说明只有模型看得到，人不会替它重读，清掉就真丢了。
     * keep 为 0 时全部清理（对应原版 keep &gt; 0 三元分支的另一半）。
     */
    public static void clearOldToolResults(List<ChatMessage> messages, int keep) {
        List<Integer> toolIdx = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++) {
            ChatMessage m = messages.get(i);
            if ("tool".equals(m.role()) && !isKept(m.content())) {
                toolIdx.add(i);
            }
        }
        int clearCount = keep > 0 ? Math.max(0, toolIdx.size() - keep) : toolIdx.size();
        for (int i = 0; i < clearCount; i++) {
            int idx = toolIdx.get(i);
            messages.set(idx, messages.get(idx).withContent(PLACEHOLDER));
        }
    }

    /** 以 KEEP_PREFIXES 开头的工具结果（如技能正文）不参与第 2 层清理。 */
    private static boolean isKept(String content) {
        return content != null && KEEP_PREFIXES.stream().anyMatch(content::startsWith);
    }

    // ---------- 第 3 层：摘要压缩（只在 user 消息处切） ----------

    /** 切分结果：old 是要被压缩的旧消息（不含 system），recent 是原样保留的新消息。 */
    public record CompactSplit(List<ChatMessage> old, List<ChatMessage> recent) {
    }

    public static Optional<CompactSplit> splitForCompact(List<ChatMessage> messages) {
        return splitForCompact(messages, KEEP_LAST_TURNS);
    }

    /**
     * 返回 (要被压缩的旧消息, 原样保留的新消息)；没有可压缩的内容（user 轮数不超过 keepTurns）
     * 返回 Optional.empty()。约定 messages[0] 是 system。
     *
     * <p>keepTurns 至少传 1。原版 keep_turns=0 时会因 Python 负索引 -0 的巧合退化成
     * “从第一条 user 切”，属于未定义用法，这里不模拟。
     *
     * <p>注意：subList 返回的是原列表的“视图”而不是拷贝（JS 的 slice 是拷贝！）。
     * 调用方拿到视图后如果原地改写原列表，视图会直接失效抛异常，所以这里用 List.copyOf
     * 立刻拷贝出独立的两段。
     */
    public static Optional<CompactSplit> splitForCompact(List<ChatMessage> messages, int keepTurns) {
        List<Integer> userIdx = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++) {
            if ("user".equals(messages.get(i).role())) {
                userIdx.add(i);
            }
        }
        if (userIdx.size() <= keepTurns) {
            return Optional.empty();
        }
        int cut = userIdx.get(userIdx.size() - keepTurns);
        return Optional.of(new CompactSplit(
                List.copyOf(messages.subList(1, cut)),
                List.copyOf(messages.subList(cut, messages.size()))));
    }

    /** 把旧对话渲染成给摘要模型的纯文本：assistant 的工具调用压成一行，工具原文由摘要模型自行取舍。 */
    public static String renderForSummary(List<ChatMessage> msgs) {
        List<String> lines = new ArrayList<>();
        for (ChatMessage m : msgs) {
            if ("assistant".equals(m.role()) && m.hasToolCalls()) {
                List<String> calls = new ArrayList<>();
                for (ToolCall c : m.toolCalls()) {
                    calls.add(c.name() + "(" + c.arguments() + ")");
                }
                if (m.content() != null && !m.content().isEmpty()) {
                    lines.add("[assistant] " + m.content());
                }
                lines.add("[assistant 调用工具] " + String.join(", ", calls));
            } else {
                lines.add("[" + m.role() + "] " + (m.content() != null ? m.content() : ""));
            }
        }
        return String.join("\n", lines);
    }

    /**
     * 第 3 层主入口：把旧对话压缩成摘要并重组消息列表。
     * 摘要请求不带 tools（模型只做文字压缩，不需要也不能调用工具）。
     * 没有可压缩内容时原样返回同一个列表对象（调用方要据此跳过原地替换）。
     */
    public static List<ChatMessage> compact(LlmClient client, String model, List<ChatMessage> messages) {
        Optional<CompactSplit> parts = splitForCompact(messages);
        if (parts.isEmpty()) {
            return messages;
        }
        CompactSplit split = parts.get();
        ChatResponse resp = client.create(ChatRequest.withoutTools(model, List.of(
                ChatMessage.system(SUMMARY_PROMPT),
                ChatMessage.user(renderForSummary(split.old())))));
        // 模型没给正文时按空串处理，避免把 "null" 拼进摘要消息
        String summary = resp.message().content() != null ? resp.message().content() : "";

        List<ChatMessage> result = new ArrayList<>();
        result.add(messages.get(0));
        result.add(ChatMessage.user("[以下是此前对话的摘要]\n" + summary));
        result.add(ChatMessage.assistant("好的，我已了解之前的进展，继续。"));
        result.addAll(split.recent());
        return result;
    }

    // ---------- 会话持久化 ----------

    public static void saveSession(String name, List<ChatMessage> messages) throws IOException {
        saveSession(sessionDirFromEnv(), name, messages);
    }

    /** 每轮对话结束自动保存：pretty JSON、中文原样写入（对应原版 ensure_ascii=False, indent=2）。 */
    public static void saveSession(Path sessionDir, String name, List<ChatMessage> messages) throws IOException {
        Files.createDirectories(sessionDir);
        Files.writeString(
                sessionDir.resolve(name + ".json"),
                Json.prettyStringify(messages),
                StandardCharsets.UTF_8);
    }

    public static Optional<List<ChatMessage>> loadSession(String name) throws IOException {
        return loadSession(sessionDirFromEnv(), name);
    }

    /** 会话文件不存在返回 Optional.empty()（对应原版返回 None）。 */
    public static Optional<List<ChatMessage>> loadSession(Path sessionDir, String name) throws IOException {
        Path path = sessionDir.resolve(name + ".json");
        if (!Files.exists(path)) {
            return Optional.empty();
        }
        String json = Files.readString(path, StandardCharsets.UTF_8);
        List<ChatMessage> messages = Json.mapper().readValue(json, new TypeReference<List<ChatMessage>>() {});
        return Optional.of(new ArrayList<>(messages));
    }
}
