package com.namiagent.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import tools.jackson.databind.node.ObjectNode;

/**
 * 发往 /chat/completions 的请求载荷。
 *
 * 注意：当 tools 为 null 时（例如第 4 课 compact 压缩对话摘要），JSON 中不输出 "tools" 键；
 * 网页端 TracingLlmClient 也通过 tools() == null 来区分 purpose="summary" 与 purpose="step"。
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
