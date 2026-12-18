package com.namiagent.common;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 读到增量就通知观察者，收齐一条消息才交还给课程。 */
public final class StreamingClient implements LlmClient, AutoCloseable {
    private static long lastRequestId;
    private final ModelHttp http;
    private final CourseRuntime owner = CourseRuntime.current();
    private final Consumer<ObjectNode> events;

    public StreamingClient(String apiKey, String baseUrl, Consumer<ObjectNode> events) {
        this(new ModelHttp(apiKey, baseUrl, ModelHttp.DEFAULT_TIMEOUT), events);
    }

    StreamingClient(ModelHttp http, Consumer<ObjectNode> events) {
        this.http = http;
        this.events = events;
    }

    /** 所有并行分支共享编号，实际 HTTP 请求与响应读取互不等待。 */
    public static synchronized long nextRequestId() {
        return ++lastRequestId;
    }

    long allocateId() {
        return owner == null ? nextRequestId() : owner.nextRequestId();
    }

    private static ObjectNode event(long requestId, String type) {
        return Json.mapper().createObjectNode().put("type", type)
                .put("requestId", requestId).put("at", System.currentTimeMillis());
    }

    @Override
    public ChatResponse create(ChatRequest request) {
        return create(request, allocateId());
    }

    public ChatResponse create(ChatRequest request, long requestId) {
        try {
            return exchange(request, requestId);
        } catch (IllegalStateException failure) {
            events.accept(event(requestId, "error").put("text", failure.getMessage()));
            throw failure;
        }
    }

    private ChatResponse exchange(ChatRequest request, long requestId) {
        ObjectNode body = Json.mapper().valueToTree(request);
        body.put("stream", true);
        body.putObject("stream_options").put("include_usage", true);
        try {
            String payload = Json.stringify(body);
            ObjectNode sent = event(requestId, "request");
            sent.set("body", body);
            events.accept(sent);
            HttpRequest post = http.post(payload);
            HttpResponse<InputStream> response = http.client.send(post, HttpResponse.BodyHandlers.ofInputStream());
            Reply reply;
            try (InputStream input = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    // 网关的错误正文可能回显鉴权信息，不能直接转发到面板。
                    throw new IllegalStateException("模型接口返回 HTTP " + response.statusCode());
                }
                String type = response.headers().firstValue("Content-Type").orElse("");
                reply = readReply(input, type.toLowerCase(Locale.ROOT).startsWith("application/json"), requestId);
            }
            // 正文流关闭也可能失败，成功事件留到所有读取完成后再发。
            return reply.finish(response.statusCode());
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

    private Reply readReply(InputStream input, boolean json, long requestId) throws IOException {
        Reply reply = new Reply(requestId, !json);
        // ofInputStream 在收到响应头时就返回，另给读取正文设置时限，防止连接卡住。
        Thread deadline = Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(http.timeout);
                reply.timedOut = true;
                input.close();
            } catch (InterruptedException | IOException ignored) {
                // 正常读完会取消计时。
            }
        });
        try {
            if (json) {
                // 有些兼容端忽略了 stream，直接返回完整 message。
                reply.accept(Json.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)));
            } else {
                readEvents(new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8)), reply);
            }
            return reply;
        } catch (IOException | IllegalStateException e) {
            if (reply.timedOut) throw new HttpTimeoutException("模型响应超时");
            throw e;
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
        private final long requestId;
        private final boolean streaming;
        private final StringBuilder content = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private final Map<Integer, CallParts> calls = new TreeMap<>();
        private JsonNode usage;
        private String finishReason;
        private boolean receivedMessage;
        private volatile boolean timedOut;

        Reply(long requestId, boolean streaming) {
            this.requestId = requestId;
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
                if (frame.path("usage").isObject() || choice.path("finish_reason").isString()) return;
                throw new IllegalStateException("模型响应缺少消息");
            }
            receivedMessage = true;
            append(reasoning, part.path("reasoning_content"), "reasoning");
            append(content, part.path("content"), "delta");
            if (part.hasNonNull("tool_calls") && !part.path("tool_calls").isArray()) {
                throw new IllegalStateException("模型工具调用格式不正确");
            }
            int position = 0;
            for (JsonNode call : part.path("tool_calls")) {
                // 多个工具的片段可以交错到达。非流式 message 一般没有 index，按数组顺序取。
                int index = streaming ? call.path("index").asInt(-1) : position++;
                if (index < 0) throw new IllegalStateException("模型工具调用缺少有效编号");
                calls.computeIfAbsent(index, key -> new CallParts()).add(call);
            }
        }

        void append(StringBuilder text, JsonNode value, String type) {
            if (value.isString() && !value.asString().isEmpty()) {
                text.append(value.asString());
                if (streaming) {
                    events.accept(event(requestId, type).put("text", value.asString()));
                }
            }
        }

        ChatResponse finish(int status) {
            if (timedOut) throw new IllegalStateException("模型接口请求超时");
            if (!receivedMessage) {
                throw new IllegalStateException("模型响应缺少消息");
            }
            if (!calls.isEmpty() && (streaming || finishReason != null) && !"tool_calls".equals(finishReason)) {
                throw new IllegalStateException("模型未正常完成工具调用");
            }
            ChatMessage message = ChatMessage.assistant(content.isEmpty() ? null : content.toString(),
                    reasoning.toString(), calls.values().stream().map(CallParts::build).toList());
            ObjectNode result = event(requestId, "response").put("status", status).put("finish_reason", finishReason);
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
            JsonNode fn = call.path("function");
            if ((call.hasNonNull("id") && !call.path("id").isString())
                    || (call.hasNonNull("function") && !fn.isObject())
                    || (fn.hasNonNull("name") && !fn.path("name").isString())
                    || (fn.hasNonNull("arguments") && !fn.path("arguments").isString())) {
                throw new IllegalStateException("模型工具调用字段格式不正确");
            }
            if (call.path("id").isString() && !call.path("id").asString().isBlank()) {
                if (id != null && !id.equals(call.path("id").asString())) {
                    throw new IllegalStateException("同一编号的工具调用标识不一致");
                }
                id = call.path("id").asString();
            }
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
        if (owner == null) http.client.close();
    }
}
