package com.namiagent.common;

/**
 * 模型单次回复的归一化结果（choices[0].message + usage）。
 */
public record ChatResponse(ChatMessage message, Usage usage) {

    public int promptTokens() {
        return usage != null ? usage.promptTokens() : 0;
    }

    public int completionTokens() {
        return usage != null ? usage.completionTokens() : 0;
    }
}
