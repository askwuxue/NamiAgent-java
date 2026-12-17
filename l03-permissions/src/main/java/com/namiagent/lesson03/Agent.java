package com.namiagent.lesson03;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Env;
import com.namiagent.common.InspectorSession;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.ToolCall;
import com.namiagent.inspector.BrowserInput;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/**
 * NamiAgent 第 3 课：工具执行前先过权限检查（对应 lessons/lesson-03/agent.py）。
 *
 * 运行方式（工作区默认是启动目录，可用环境变量 NAMI_WORKSPACE 指定）：
 *   LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl l03-permissions -am compile exec:java
 */
public final class Agent {

    public static final String MODEL = Env.getOrDefault("MODEL", OpenAiCompatibleClient.DEFAULT_MODEL);
    public static final int MAX_STEPS = 20;
    public static final String SYSTEM =
            "你是一个能使用工具的助手，在用户的工作区内完成任务。必要时调用工具，完成后用简洁的语言汇报结果。";

    private Agent() {
    }

    public static void main(String[] args) throws IOException {
        Path workspace = PermissionManager.workspaceFromEnv();
        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry, workspace);

        try (InspectorSession ui = InspectorSession.forCourse(3)) {
            LlmClient client = ui.client();
            if (ui.input() != null) {
                PermissionManager perms = new PermissionManager(workspace, browserAsk(ui.input()));
                List<ChatMessage> messages = newSession();
                ui.interact(q -> runBrowserTurn(q, messages, client, registry, perms));
                return;
            }
            // 终端提问和确认共用同一个读取器，避免缓冲吞掉对方的输入行。
            BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            PermissionManager perms = new PermissionManager(workspace,
                    (name, toolArgs) -> PermissionManager.askTerminal(stdin, System.out, name, toolArgs));
            runRepl(stdin, System.out, client, MODEL, registry, perms);
        }
    }

    static PermissionManager.AskHandler browserAsk(BrowserInput browser) {
        return (name, args) -> {
            BrowserInput.Reply reply = browser.ask(name, PermissionManager.renderCall(name, args),
                    PermissionManager.REMEMBERABLE.contains(name));
            return new PermissionManager.AskReply(reply.answer(), reply.note());
        };
    }

    static String runBrowserTurn(String question, List<ChatMessage> messages, LlmClient client,
                                 ToolRegistry registry, PermissionManager perms) {
        List<ChatMessage> before = List.copyOf(messages);
        try {
            return run(question, messages, client, MODEL, registry, perms, ignored -> {});
        } catch (RuntimeException failure) {
            // 保留已配对的工具调用，避免重复执行。
            List<ChatMessage> completed = ChatMessage.completedToolPrefix(messages);
            messages.clear();
            messages.addAll(completed.isEmpty() ? before : completed);
            throw failure;
        }
    }

    public static void runRepl(
            BufferedReader in,
            PrintStream out,
            LlmClient client,
            String model,
            ToolRegistry registry,
            PermissionManager perms) throws IOException {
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
            String answer = run(q, messages, client, model, registry, perms);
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
            ToolRegistry registry,
            PermissionManager perms) {
        return run(userInput, messages, client, MODEL, registry, perms);
    }

    public static String run(
            String userInput,
            List<ChatMessage> messages,
            LlmClient client,
            String model,
            ToolRegistry registry,
            PermissionManager perms) {
        return run(userInput, messages, client, model, registry, perms, System.out::println);
    }

    private static String run(String userInput, List<ChatMessage> messages, LlmClient client, String model,
                              ToolRegistry registry, PermissionManager perms, Consumer<String> log) {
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

            // 模型可能一轮里请求多个工具，每个都必须回应：先过权限检查，通过了才执行
            for (ToolCall call : msg.toolCalls()) {
                String rawArgs = call.arguments();
                String preview = rawArgs.length() > 80 ? rawArgs.substring(0, 80) : rawArgs;
                log.accept("🔧 " + call.name() + "(" + preview + ")");
                String result = handleCall(call, perms, registry);
                messages.add(ChatMessage.tool(call.id(), result));
            }
        }

        return "（达到最大步数，已停止）";
    }

    /** 解析参数 → 权限检查 → 执行。永远返回字符串。 */
    public static String handleCall(ToolCall call, PermissionManager perms, ToolRegistry registry) {
        String name = call.name();
        ObjectNode args;
        try {
            args = Json.parseObject(call.arguments());
        } catch (Exception e) {
            return "Error: 参数不是合法的 JSON";
        }

        Decision decision = perms.check(name, args);
        if (!decision.allowed()) {
            return "[权限拒绝] " + decision.reason();   // 拒绝也要回传，让模型换条路
        }
        return registry.execute(name, args);
    }
}
