package com.namiagent.common;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.core.util.Separators;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;

/**
 * 基于 JDK 21 标准库 HttpClient 的极薄 OpenAI 兼容客户端（默认对接 DeepSeek）。
 * 不引入任何第三方 SDK，让你直接看清每次发给 /chat/completions 的原始 JSON。
 */
public final class OpenAiCompatibleClient implements LlmClient {

    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    public static final String DEFAULT_MODEL = "deepseek-flash";

    // 只给终端日志排版，让 messages、tools 和 tool_calls 里的每一项也换行缩进。
    private static final ObjectWriter LOG_WRITER = Json.mapper().writer().with(
            new DefaultPrettyPrinter(new Separators().withObjectNameValueSpacing(Separators.Spacing.AFTER))
                    .withArrayIndenter(DefaultIndenter.SYSTEM_LINEFEED_INSTANCE));

    private final ModelHttp http;
    private final InspectorSession inspector;
    private final StreamingClient streaming;

    public OpenAiCompatibleClient(String apiKey, String baseUrl) {
        this(apiKey, baseUrl, ModelHttp.DEFAULT_TIMEOUT);
    }

    public OpenAiCompatibleClient(String apiKey, String baseUrl, Duration requestTimeout) {
        this(new ModelHttp(apiKey, baseUrl, requestTimeout), null);
    }

    private OpenAiCompatibleClient(ModelHttp http, InspectorSession inspector) {
        this.http = http;
        this.inspector = inspector;
        this.streaming = inspector != null && inspector.enabled() ? new StreamingClient(http, inspector) : null;
    }

    /** 按原版约定从环境变量 / .env 读取 API_KEY 和 BASE_URL 构造客户端。 */
    public static OpenAiCompatibleClient fromEnv() {
        return fromEnv(InspectorSession.shared());
    }

    static OpenAiCompatibleClient fromEnv(InspectorSession session) {
        String apiKey = Env.require("API_KEY");
        String baseUrl = Env.getOrDefault("BASE_URL", DEFAULT_BASE_URL);
        return new OpenAiCompatibleClient(new ModelHttp(apiKey, baseUrl, ModelHttp.DEFAULT_TIMEOUT), session);
    }

    @Override
    public ChatResponse create(ChatRequest request) {
        if (streaming != null) return inspector.observe(streaming, request);
        HttpRequest httpRequest = http.post(Json.stringify(request));

        int toolCount = request.tools() == null ? 0 : request.tools().size();
        System.out.println("\n>>> 模型请求 ── " + request.messages().size() + " 条消息 · " + toolCount + " 个工具\n"
                + LOG_WRITER.writeValueAsString(request));

        HttpResponse<String> response;
        try {
            response = http.client.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用模型接口被中断: " + http.endpoint, e);
        } catch (IOException e) {
            throw new IllegalStateException("调用模型接口网络失败 (" + http.endpoint + "): " + e.getMessage(), e);
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException(
                    "模型接口返回 HTTP " + response.statusCode() + ": " + truncate(response.body(), 500));
        }
        String title = "\n<<< 模型响应 ── HTTP " + response.statusCode() + "\n";
        JsonNode root;
        try {
            root = Json.parse(response.body());
        } catch (JacksonException e) {
            // 服务返回非 JSON 时，仍能在终端看到原文。
            System.out.println(title + response.body() + "\n");
            throw e;
        }
        System.out.println(title + LOG_WRITER.writeValueAsString(root) + "\n");
        return parseChatResponse(root, response.body());
    }

    private static ChatResponse parseChatResponse(JsonNode root, String body) {
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw new IllegalStateException("模型响应缺少 choices: " + truncate(body, 300));
        }
        JsonNode msgNode = choices.get(0).path("message");
        String content = msgNode.path("content").isString() ? msgNode.path("content").asString() : null;
        String reasoning = msgNode.path("reasoning_content").isString()
                ? msgNode.path("reasoning_content").asString()
                : null;

        List<ToolCall> toolCalls = null;
        JsonNode callsNode = msgNode.path("tool_calls");
        if (callsNode.isArray() && !callsNode.isEmpty()) {
            toolCalls = new ArrayList<>(callsNode.size());
            for (JsonNode callNode : callsNode) {
                String id = callNode.path("id").asString("");
                String type = callNode.path("type").isString() ? callNode.path("type").asString() : "function";
                JsonNode fnNode = callNode.path("function");
                String name = fnNode.path("name").asString("");
                String args = fnNode.path("arguments").isString() ? fnNode.path("arguments").asString() : "{}";
                toolCalls.add(new ToolCall(id, type, new ToolCall.FunctionCall(name, args)));
            }
        }

        ChatMessage assistantMessage = ChatMessage.assistant(content, reasoning, toolCalls);

        Usage usage = null;
        JsonNode usageNode = root.path("usage");
        if (usageNode.isObject()) {
            int promptTokens = usageNode.path("prompt_tokens").isNumber()
                    ? usageNode.path("prompt_tokens").intValue()
                    : 0;
            int completionTokens = usageNode.path("completion_tokens").isNumber()
                    ? usageNode.path("completion_tokens").intValue()
                    : 0;
            usage = new Usage(promptTokens, completionTokens);
        }
        return new ChatResponse(assistantMessage, usage);
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars) + "...";
    }
}
