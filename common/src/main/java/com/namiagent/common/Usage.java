package com.namiagent.common;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 单次模型调用的 token 统计。
 */
public record Usage(
        @JsonProperty("prompt_tokens") int promptTokens,
        @JsonProperty("completion_tokens") int completionTokens) {
}
