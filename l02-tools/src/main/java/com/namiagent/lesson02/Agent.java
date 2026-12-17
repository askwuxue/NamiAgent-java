package com.namiagent.lesson02;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Env;
import com.namiagent.common.InspectorSession;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.StreamingClient;
import com.namiagent.common.ToolCall;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.node.ObjectNode;

/**
 * NamiAgent 第 2 课：主循环不再认识任何具体工具，并升级为多轮交互式 REPL（对应 lessons/lesson-02/agent.py）。
 *
 * 运行方式（请在空目录或测试任务下体验）：
 *   LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl l02-tools -am compile exec:java
 */
public final class Agent {

    public static final String MODEL = Env.getOrDefault("MODEL", OpenAiCompatibleClient.DEFAULT_MODEL);
    public static final int MAX_STEPS = 20;
    public static final String SYSTEM =
            "你是一个能使用工具的助手，在用户当前目录下完成任务。必要时调用工具，完成后用简洁的语言汇报结果。";

    private Agent() {
    }

    public static void main(String[] args) throws IOException {
        String apiKey = Env.require("API_KEY");
        String baseUrl = Env.getOrDefault("BASE_URL", OpenAiCompatibleClient.DEFAULT_BASE_URL);
        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, Path.of(System.getProperty("user.dir")));

        try (InspectorSession panel = InspectorSession.forCourse(2)) {
            boolean interactive = System.console() != null && !"dumb".equals(System.getenv("TERM"));
            LiveOutput output = panel.input() == null
                    ? new LiveOutput(System.out, interactive, panel) : LiveOutput.browser(panel);
            try (StreamingClient client = new StreamingClient(apiKey, baseUrl, output::onModelEvent)) {
                if (panel.input() != null) {
                    List<ChatMessage> messages = newSession();
                    panel.interact(q -> runTurn(q, messages, client, MODEL, registry, output));
                    return;
                }
                BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                runRepl(stdin, System.out, client, MODEL, registry, output);
            }
        }
    }

    public static void runRepl(
            BufferedReader in,
            PrintStream out,
            LlmClient client,
            String model,
            ToolRegistry registry) throws IOException {
        runRepl(in, out, client, model, registry, new LiveOutput(out, false, event -> {}));
    }

    static void runRepl(
            BufferedReader in,
            PrintStream out,
            LlmClient client,
            String model,
            ToolRegistry registry,
            LiveOutput output) throws IOException {
        List<ChatMessage> messages = newSession();
        while (true) {
            out.print("你> ");
            out.flush();
            String line = in.readLine();
            if (line == null) {
                out.println();
                break;
            }
            String q = line.strip();
            if (q.isEmpty()) {
                continue;
            }
            if (q.equals("exit") || q.equals("quit")) {
                break;
            }
            try {
                runTurn(q, messages, client, model, registry, output);
            } catch (IllegalStateException error) {
                if (Thread.currentThread().isInterrupted()) return;
            }
        }
    }

    static String runTurn(String question, List<ChatMessage> messages, LlmClient client,
                          String model, ToolRegistry registry, LiveOutput output) {
        int previousSize = messages.size();
        output.accept(LiveOutput.event("turn_start").put("text", question));
        try {
            String answer = run(question, messages, client, model, registry, output);
            output.accept(LiveOutput.event("done").put("text", answer));
            return answer;
        } catch (IllegalStateException error) {
            // 失败的 create 尚未追加 assistant。保留已配对的工具结果，避免下一轮重复操作。
            String detail = error.getMessage();
            if (messages.size() == previousSize + 1) {
                messages.removeLast();
            } else if (messages.size() > previousSize) {
                detail += "。本轮已有工具调用，请先核对工具结果再继续。";
            }
            output.accept(LiveOutput.event("error").put("text", detail));
            throw error;
        }
    }

    public static List<ChatMessage> newSession() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(SYSTEM));
        return messages;
    }

    public static String run(
            String userInput,
            List<ChatMessage> messages,
            LlmClient client,
            ToolRegistry registry) {
        return run(userInput, messages, client, MODEL, registry);
    }

    public static String run(
            String userInput,
            List<ChatMessage> messages,
            LlmClient client,
            String model,
            ToolRegistry registry) {
        return run(userInput, messages, client, model, registry, event -> {});
    }

    private static String run(
            String userInput,
            List<ChatMessage> messages,
            LlmClient client,
            String model,
            ToolRegistry registry,
            Consumer<ObjectNode> events) {
        messages.add(ChatMessage.user(userInput));
        List<ObjectNode> schemas = registry.getSchemas();

        for (int step = 0; step < MAX_STEPS; step++) {
            ChatResponse resp = client.create(ChatRequest.of(model, messages, schemas));
            ChatMessage msg = resp.message();
            messages.add(msg);

            // 没有工具调用，说明模型给出了最终回答
            if (!msg.hasToolCalls()) {
                return msg.content() != null ? msg.content() : "";
            }

            // 模型可能一轮里请求多个工具，每个都必须回应（包括 JSON 参数解析失败）
            for (ToolCall call : msg.toolCalls()) {
                String name = call.name();
                String rawArgs = call.arguments();
                ObjectNode start = LiveOutput.event("tool_start").put("id", call.id()).put("name", name);
                ObjectNode parsedArgs = null;
                try {
                    parsedArgs = Json.parseObject(rawArgs);
                    start.set("args", parsedArgs);
                } catch (IllegalArgumentException | JacksonException e) {
                    start.put("args", rawArgs);
                }
                events.accept(start);
                String result = parsedArgs == null
                        ? "Error: 参数不是合法的 JSON"
                        : registry.execute(name, parsedArgs);
                messages.add(ChatMessage.tool(call.id(), result));
                events.accept(LiveOutput.event("tool_result")
                        .put("id", call.id()).put("name", name).put("result", result));
            }
        }

        return "（达到最大步数，已停止）";
    }
}
