package com.namiagent.common;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 模型发起的一次工具调用请求，对应 OpenAI / DeepSeek 协议中的 tool_calls[i]。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolCall(String id, String type, FunctionCall function) {

    public record FunctionCall(String name, String arguments) {
    }

    public static ToolCall function(String id, String name, String arguments) {
        return new ToolCall(id, "function", new FunctionCall(name, arguments));
    }

    public String name() {
        return function != null ? function.name() : "";
    }

    public String arguments() {
        return function != null && function.arguments() != null ? function.arguments() : "{}";
    }
}
