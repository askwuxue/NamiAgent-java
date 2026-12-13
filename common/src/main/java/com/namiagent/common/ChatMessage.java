package com.namiagent.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * 对话上下文中的单条消息。
 *
 * 严格对齐原版 Python 的 msg.model_dump(exclude_none=True)：
 * 1. null 字段序列化时全部省略（NON_NULL），既可直接发给模型 API，也可在第 4 课直接存盘为会话 JSON，还能原样推给网页端渲染。
 * 2. 完整保留 DeepSeek 思考模式返回的 reasoning_content，确保带工具调用的下一轮请求原样带回思考内容。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatMessage(
        String role,
        String content,
        @JsonProperty("reasoning_content") String reasoningContent,
        @JsonProperty("tool_calls") List<ToolCall> toolCalls,
        @JsonProperty("tool_call_id") String toolCallId) {

    public static ChatMessage system(String content) {
        return new ChatMessage("system", content, null, null, null);
    }

    public static ChatMessage user(String content) {
        return new ChatMessage("user", content, null, null, null);
    }

    public static ChatMessage assistant(String content) {
        return new ChatMessage("assistant", content, null, null, null);
    }

    public static ChatMessage assistant(String content, String reasoningContent, List<ToolCall> toolCalls) {
        List<ToolCall> normalizedCalls = (toolCalls == null || toolCalls.isEmpty()) ? null : List.copyOf(toolCalls);
        String normalizedReasoning = (reasoningContent == null || reasoningContent.isEmpty()) ? null : reasoningContent;
        return new ChatMessage("assistant", content, normalizedReasoning, normalizedCalls, null);
    }

    public static ChatMessage tool(String toolCallId, String content) {
        return new ChatMessage("tool", content, null, null, toolCallId);
    }

    public boolean hasToolCalls() {
        return toolCalls != null && !toolCalls.isEmpty();
    }

    /** 返回仅替换了 content 的新消息（供第 4 课清理旧工具结果、第 10 课折叠旧版计划使用）。 */
    public ChatMessage withContent(String newContent) {
        return new ChatMessage(role, newContent, reasoningContent, toolCalls, toolCallId);
    }
}
