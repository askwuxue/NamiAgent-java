package com.namiagent.common;

/**
 * 模型调用接口。
 *
 * 真实环境注入 OpenAiCompatibleClient；
 * 单元测试注入脚本化的假客户端（不花钱、不联网）；
 * 网页端注入 TracingLlmClient 装饰器与 --demo 演示剧本客户端。
 */
@FunctionalInterface
public interface LlmClient {

    ChatResponse create(ChatRequest request);
}
