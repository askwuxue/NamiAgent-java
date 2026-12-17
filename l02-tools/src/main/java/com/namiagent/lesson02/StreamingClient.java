package com.namiagent.lesson02;

import static com.namiagent.lesson02.LiveOutput.event;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 第 2 课专用。读到增量就通知观察者，收齐一条消息才交还给 Agent。 */
final class StreamingClient implements LlmClient, AutoCloseable {
    private static final Duration TIMEOUT = Duration.ofSeconds(120);
    private final HttpClient http;
    private final URI endpoint;
    private final String apiKey;
    private final Consumer<ObjectNode> events;

    StreamingClient(String apiKey, String baseUrl, Consumer<ObjectNode> events) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("API_KEY 不能为空");
        }
        String base = baseUrl == null || baseUrl.isBlank() ? OpenAiCompatibleClient.DEFAULT_BASE_URL : baseUrl.strip();
        try {
            endpoint = URI.create(base.replaceFirst("/+$", "") + "/chat/completions");
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("BASE_URL 格式不正确");
        }
        this.apiKey = apiKey;
        this.events = events;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    @Override
    public ChatResponse create(ChatRequest request) {
        ObjectNode body = Json.mapper().valueToTree(request);
        body.put("stream", true);
        body.putObject("stream_options").put("include_usage", true);
        try {
            HttpRequest post = HttpRequest.newBuilder(endpoint)
                    .timeout(TIMEOUT)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body)))
                    .build();
            ObjectNode sent = event("request");
            sent.set("body", body);
            events.accept(sent);
            HttpResponse<InputStream> response = http.send(post, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    // 网关的错误正文可能回显鉴权信息，不能直接转发到面板。
                    throw new IllegalStateException("模型接口返回 HTTP " + response.statusCode());
                }
                String type = response.headers().firstValue("Content-Type").orElse("");
                return readReply(input, type.toLowerCase(Locale.ROOT).startsWith("application/json"),
                        response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用模型接口被中断");
        } catch (HttpTimeoutException e) {
            throw new IllegalStateException("模型接口请求超时");
        } catch (IOException e) {
            throw new IllegalStateException("连接模型接口失败或响应流中断");
        } catch (JacksonException e) {
            throw new IllegalStateException("模型返回了无法解析的 JSON");
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("请检查 BASE_URL 与 API_KEY 的格式");
        }
    }

    private ChatResponse readReply(InputStream input, boolean json, int status) throws IOException {
        // ofInputStream 在收到响应头时就返回，另给读取正文设置时限，防止连接卡住。
        Thread deadline = Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(TIMEOUT);
                input.close();
            } catch (InterruptedException | IOException ignored) {
                // 正常读完会取消计时。
            }
        });
        try {
            Reply reply = new Reply(!json);
            if (json) {
                // 有些兼容端忽略了 stream，直接返回完整 message。
                reply.accept(Json.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)));
            } else {
                readEvents(new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8)), reply);
            }
            return reply.finish(status);
        } finally {
            deadline.interrupt();
        }
    }

    private static void readEvents(BufferedReader reader, Reply reply) throws IOException {
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("data:")) {
                data.append(line.substring(5)).append('\n');
            } else if (line.isEmpty() && !data.isEmpty()) {
                String payload = data.toString().strip();
                data.setLength(0);
                if (payload.equals("[DONE]")) {
                    return;
                }
                if (!payload.isEmpty()) {
                    reply.accept(Json.parse(payload));
                }
            }
        }
        if (!data.toString().strip().equals("[DONE]")) {
            throw new IllegalStateException("模型响应流中断，未收到 [DONE]");
        }
    }

    /** 每次 create 单独累积，兼容末帧附带 usage 及额外发送的纯 usage 帧。 */
    private final class Reply {
        private final boolean streaming;
        private final StringBuilder content = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private final Map<Integer, CallParts> calls = new TreeMap<>();
        private JsonNode usage;
        private String finishReason;
        private boolean receivedMessage;

        Reply(boolean streaming) {
            this.streaming = streaming;
        }

        void accept(JsonNode frame) {
            if (frame.hasNonNull("error")) {
                throw new IllegalStateException("模型接口在响应中返回错误");
            }
            if (frame.path("usage").isObject()) {
                usage = frame.path("usage");
            }
            JsonNode choice = frame.path("choices").path(0);
            if (choice.path("finish_reason").isString()) {
                finishReason = choice.path("finish_reason").asString();
            }
            JsonNode part = choice.path(streaming ? "delta" : "message");
            if (!part.isObject()) {
                return;
            }
            receivedMessage = true;
            append(reasoning, part.path("reasoning_content"), "reasoning");
            append(content, part.path("content"), "delta");
            int position = 0;
            for (JsonNode call : part.path("tool_calls")) {
                // 多个工具的片段可以交错到达。非流式 message 一般没有 index，按数组顺序取。
                int index = call.path("index").asInt(position++);
                calls.computeIfAbsent(index, key -> new CallParts()).add(call);
            }
        }

        void append(StringBuilder text, JsonNode value, String type) {
            if (value.isString() && !value.asString().isEmpty()) {
                text.append(value.asString());
                if (streaming) {
                    events.accept(event(type).put("text", value.asString()));
                }
            }
        }

        ChatResponse finish(int status) {
            if (!receivedMessage) {
                throw new IllegalStateException("模型响应缺少消息");
            }
            if (!calls.isEmpty() && (streaming || finishReason != null) && !"tool_calls".equals(finishReason)) {
                throw new IllegalStateException("模型未正常完成工具调用");
            }
            ChatMessage message = ChatMessage.assistant(content.isEmpty() ? null : content.toString(),
                    reasoning.toString(), calls.values().stream().map(CallParts::build).toList());
            ObjectNode result = event("response").put("status", status).put("finish_reason", finishReason);
            result.set("message", Json.mapper().valueToTree(message));
            Usage tokens = null;
            if (usage != null) {
                result.set("usage", usage);
                tokens = new Usage(usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0));
            }
            events.accept(result);
            return new ChatResponse(message, tokens);
        }
    }

    private static final class CallParts {
        private String id;
        private final StringBuilder name = new StringBuilder();
        private final StringBuilder arguments = new StringBuilder();

        void add(JsonNode call) {
            if (call.path("id").isString() && !call.path("id").asString().isBlank()) {
                id = call.path("id").asString();
            }
            JsonNode fn = call.path("function");
            name.append(fn.path("name").asString(""));
            arguments.append(fn.path("arguments").asString(""));
        }

        ToolCall build() {
            if (id == null || id.isBlank() || name.isEmpty()) {
                throw new IllegalStateException("模型返回了不完整的工具调用");
            }
            return ToolCall.function(id, name.toString(), arguments.toString());
        }
    }

    @Override
    public void close() {
        http.close();
    }
}
