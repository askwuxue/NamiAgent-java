package com.namiagent.lesson02;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Env;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.ToolCall;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.node.ObjectNode;

/**
 * NamiAgent 第 2 课：主循环不再认识任何具体工具，并升级为多轮交互式 REPL（对应 lessons/lesson-02/agent.py）。
 *
 * 运行方式（请在空目录或测试任务下体验）：
 *   ./mvnw -pl l02-tools -am compile exec:java
 */
public final class Agent {

    public static final String MODEL = Env.getOrDefault("MODEL", OpenAiCompatibleClient.DEFAULT_MODEL);
    public static final int MAX_STEPS = 20;
    public static final String SYSTEM =
            "你是一个能使用工具的助手，在用户当前目录下完成任务。必要时调用工具，完成后用简洁的语言汇报结果。";

    private Agent() {
    }

    public static void main(String[] args) throws IOException {
        LlmClient client = OpenAiCompatibleClient.fromEnv();
        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, Path.of(System.getProperty("user.dir")));

        // 不要 close 包装了 System.in 的 BufferedReader，避免意外关掉进程标准输入
        BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        runRepl(stdin, System.out, client, MODEL, registry);
    }

    public static void runRepl(
            BufferedReader in,
            PrintStream out,
            LlmClient client,
            String model,
            ToolRegistry registry) throws IOException {
        List<ChatMessage> messages = newSession();
        ModelLog log = new ModelLog(out);
        if (client instanceof OpenAiCompatibleClient http) {
            client = request -> log.create(http, request);
            out.println("输入 /json 查看最近一次调用，/json 1 查看上一轮的第 1 次调用。");
        }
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
            if (q.equals("/json") || q.startsWith("/json ")) {
                log.show(q.substring("/json".length()).strip());
                continue;
            }
            log.clear();
            String answer = run(q, messages, client, model, registry);
            out.println("\n" + answer + "\n");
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
                String result;
                ObjectNode parsedArgs;
                try {
                    parsedArgs = Json.parseObject(rawArgs);
                } catch (Exception e) {
                    result = "Error: 参数不是合法的 JSON";
                    messages.add(ChatMessage.tool(call.id(), result));
                    continue;
                }

                String preview = rawArgs.length() > 80 ? rawArgs.substring(0, 80) : rawArgs;
                System.out.println("🔧 " + name + "(" + preview + ")");
                result = registry.execute(name, parsedArgs);
                messages.add(ChatMessage.tool(call.id(), result));
            }
        }

        return "（达到最大步数，已停止）";
    }
}
