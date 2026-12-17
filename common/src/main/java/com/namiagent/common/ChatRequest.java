package com.namiagent.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import tools.jackson.databind.node.ObjectNode;

/**
 * 发往 /chat/completions 的请求载荷。
 *
 * 第 4 课的 compact 用 withoutTools 请求对话摘要。tools 为 null 时，
 * JSON 省略该字段，面板可据此识别未提供工具的请求。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatRequest(
        String model,
        List<ChatMessage> messages,
        List<ObjectNode> tools) {

    public static ChatRequest of(String model, List<ChatMessage> messages, List<ObjectNode> tools) {
        List<ObjectNode> normalizedTools = (tools == null || tools.isEmpty()) ? null : List.copyOf(tools);
        return new ChatRequest(model, List.copyOf(messages), normalizedTools);
    }

    public static ChatRequest withoutTools(String model, List<ChatMessage> messages) {
        return new ChatRequest(model, List.copyOf(messages), null);
    }
}
