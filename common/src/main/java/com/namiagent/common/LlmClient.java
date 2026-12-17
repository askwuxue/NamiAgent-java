package com.namiagent.common;

/**
 * 模型调用接口。
 *
 * 课程可注入 OpenAiCompatibleClient、StreamingClient 或测试用的假客户端。
 * 实时面板通过事件观察请求，工具的实际执行仍由课程负责。
 */
@FunctionalInterface
public interface LlmClient {

    ChatResponse create(ChatRequest request);
}
