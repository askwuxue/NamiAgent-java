package com.namiagent.lesson02;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.Env;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.ToolCall;
import com.namiagent.interaction.LiveOutput;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.node.ObjectNode;

/** 第 2 课把工具交给注册表，主循环只关心模型请求了什么、结果如何回填。 */
public final class Agent {

    public static final String MODEL = Env.getOrDefault("MODEL", OpenAiCompatibleClient.DEFAULT_MODEL);
    public static final int MAX_STEPS = 20;
    public static final String SYSTEM =
            "你是一个能使用工具的助手，在用户当前目录下完成任务。必要时调用工具，完成后用简洁的语言汇报结果。";

    private Agent() {
    }

    public static void main(String[] args) throws IOException {
        ToolRegistry registry = new ToolRegistry();
        BuiltinTools.registerAll(registry);
        List<ChatMessage> messages = newSession();
        LiveOutput.interact(2, (question, client, output) ->
                runTurn(question, messages, client, MODEL, registry, output));
    }

    static String runTurn(String question, List<ChatMessage> messages, LlmClient client,
                          String model, ToolRegistry registry, LiveOutput output) {
        int previousSize = messages.size();
        output.start(question);
        try {
            String answer = run(question, messages, client, model, registry, output);
            output.done(answer);
            return answer;
        } catch (IllegalStateException error) {
            // 失败的 create 尚未追加 assistant。保留已配对的工具结果，避免下一轮重复操作。
            String detail = error.getMessage();
            if (messages.size() == previousSize + 1) {
                messages.removeLast();
            } else if (messages.size() > previousSize) {
                detail += "。本轮已有工具调用，请先核对工具结果再继续。";
            }
            output.failed(detail);
            throw error;
        }
    }

    public static List<ChatMessage> newSession() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(SYSTEM));
        return messages;
    }

    private static String run(
            String userInput,
            List<ChatMessage> messages,
            LlmClient client,
            String model,
            ToolRegistry registry,
            LiveOutput output) {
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
                ObjectNode args;
                try {
                    args = Json.parseObject(call.arguments());
                } catch (IllegalArgumentException | JacksonException e) {
                    args = null;
                }
                output.toolStarted(call, args);
                String result = args == null ? "Error: 参数不是合法的 JSON" : registry.execute(call.name(), args);
                messages.add(ChatMessage.tool(call.id(), result));
                output.toolFinished(call, result);
            }
        }

        return "（达到最大步数，已停止）";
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
        return run(userInput, messages, client, model, registry, LiveOutput.silent());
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
        LiveOutput.terminalLoop(in, out, question -> runTurn(question, messages, client, model, registry, output));
    }
}
