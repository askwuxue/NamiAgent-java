package com.namiagent.common;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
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

    private final HttpClient httpClient;
    private final URI endpoint;
    private final String apiKey;
    private final Duration requestTimeout;

    public OpenAiCompatibleClient(String apiKey, String baseUrl) {
        this(apiKey, baseUrl, Duration.ofSeconds(120));
    }

    public OpenAiCompatibleClient(String apiKey, String baseUrl, Duration requestTimeout) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey 不能为空");
        }
        String cleanBase = (baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl).strip();
        while (cleanBase.endsWith("/")) {
            cleanBase = cleanBase.substring(0, cleanBase.length() - 1);
        }
        this.endpoint = URI.create(cleanBase + "/chat/completions");
        this.apiKey = apiKey;
        this.requestTimeout = requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    /** 按原版约定从环境变量 / .env 读取 API_KEY 和 BASE_URL 构造客户端。 */
    public static OpenAiCompatibleClient fromEnv() {
        String apiKey = Env.require("API_KEY");
        String baseUrl = Env.getOrDefault("BASE_URL", DEFAULT_BASE_URL);
        return new OpenAiCompatibleClient(apiKey, baseUrl);
    }

    @Override
    public ChatResponse create(ChatRequest request) {
        int toolCount = request.tools() == null ? 0 : request.tools().size();
        System.out.println("\n>>> 模型请求 ── " + request.messages().size() + " 条消息 · " + toolCount + " 个工具\n"
                + LOG_WRITER.writeValueAsString(request));
        return create(request, exchange -> System.out.println("\n<<< 模型响应 ── HTTP " + exchange.statusCode()
                + "\n" + LOG_WRITER.writeValueAsString(exchange.response()) + "\n"));
    }

    /** 一次调用的完整报文，不包含认证请求头。需要查看时再做缩进排版。 */
    public record Exchange(ChatRequest request, int statusCode, JsonNode response) {
        public String prettyJson() {
            return LOG_WRITER.writeValueAsString(this);
        }
    }

    /** 允许课程自己展示报文，HTTP 收发和回复解析仍然只做一次。 */
    public ChatResponse create(ChatRequest request, Consumer<Exchange> onExchange) {
        String requestBody = Json.stringify(request);
        HttpRequest httpRequest = HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用模型接口被中断: " + endpoint, e);
        } catch (IOException e) {
            throw new IllegalStateException("调用模型接口网络失败 (" + endpoint + "): " + e.getMessage(), e);
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException(
                    "模型接口返回 HTTP " + response.statusCode() + ": " + truncate(response.body(), 500));
        }
        JsonNode root;
        try {
            root = Json.parse(response.body());
        } catch (JacksonException e) {
            // 服务返回非 JSON 时，仍能在终端看到原文。
            System.out.println("\n<<< 模型响应 ── HTTP " + response.statusCode() + "\n" + response.body() + "\n");
            throw e;
        }
        onExchange.accept(new Exchange(request, response.statusCode(), root));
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
