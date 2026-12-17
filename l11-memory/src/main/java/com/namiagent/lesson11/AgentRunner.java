package com.namiagent.lesson11;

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
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/**
 * NamiAgent 第 6 课起：Agent 核心与输入输出分离（对应 lessons/lesson-11/agent.py 的 run / handle_call / main）。
 *
 * <p>核心只有两个东西：{@link Session}（会话状态）和这里的 {@link #run}（无状态的执行循环）。
 * 终端 REPL 的 main 和 Telegram 机器人（TelegramBot）共用同一个 run——
 * 对话从哪个渠道来、答复发回哪个渠道，run 本身完全不关心。
 *
 * <p>运行终端入口：
 * <pre>  LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl l11-memory -am compile exec:java</pre>
 * 运行 Telegram 入口（需 TG_BOT_TOKEN 与 TG_ALLOWED_USERS）：
 * <pre>  LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl l11-memory -am compile exec:java -Dexec.mainClass=com.namiagent.lesson11.TelegramBot</pre>
 */
public final class AgentRunner {

    public static final String MODEL = Env.getOrDefault("MODEL", OpenAiCompatibleClient.DEFAULT_MODEL);
    public static final int MAX_STEPS = 20;
    public static final int SOFT_LIMIT = 16000;
    public static final int HARD_LIMIT = 24000;

    public static final String BASE_SYSTEM =
            "你是一个能使用工具的助手，在用户的工作区内完成任务。必要时调用工具，完成后用简洁的语言汇报结果。";

    private AgentRunner() {
    }

    /**
     * 可选的工具调用观察钩子：每次工具调用前后各回调一次。
     * 预留给 nami-web 做 tool_start / tool_result 事件推送（无侵入，不传就是没有开销）。
     */
    public interface ToolCallListener {

        default void onToolStart(ToolCall call) {
        }

        default void onToolResult(ToolCall call, String result) {
        }
    }

    /** system prompt = 基础说明 + AGENTS.md 项目说明 + 技能摘要目录 + 长期记忆快照。 */
    public static String buildSystem(SkillsManager skills) throws IOException {
        return BASE_SYSTEM + skills.projectNotes() + skills.skillsSection()
                + Memory.memorySection();   // 第 11 课：会话开始时的一份快照
    }

    public static String run(Session session, String userInput, LlmClient client) {
        return run(session, userInput, client, MODEL, System.out::println, null);
    }

    public static String run(Session session, String userInput, LlmClient client,
                             String model, Consumer<String> log, ToolCallListener listener) {
        return run(session, userInput, client, model, log, listener, MAX_STEPS);
    }

    /**
     * 第 9 课：入口绑定运行时上下文（谁在跑、用哪个客户端）供 delegate 读，finally 恢复外层绑定；
     * 子 Agent 用更小的步数上限跑同一个循环。
     */
    public static String run(Session session, String userInput, LlmClient client,
                             String model, Consumer<String> log, ToolCallListener listener, int maxSteps) {
        Consumer<String> safeLog = log != null ? log : s -> {
        };
        RunContext.Ctx prev = RunContext.CURRENT.get();
        RunContext.CURRENT.set(new RunContext.Ctx(session, client, model, safeLog));
        try {
            return loop(session, userInput, client, model, safeLog, listener, maxSteps);
        } finally {
            if (prev != null) {
                RunContext.CURRENT.set(prev);   // 对应原版 CURRENT.reset(token)：恢复外层绑定
            } else {
                RunContext.CURRENT.remove();
            }
        }
    }

    private static String loop(Session session, String userInput, LlmClient client,
                               String model, Consumer<String> safeLog, ToolCallListener listener, int maxSteps) {
        List<ChatMessage> messages = session.messages();
        messages.add(ChatMessage.user(userInput));
        List<ObjectNode> schemas = session.schemas();   // 第 9 课：按会话的工具白名单过滤

        for (int step = 0; step < maxSteps; step++) {
            // 用上一次调用的真实 token 数，决定这一轮要不要处理
            if (session.promptTokens() > HARD_LIMIT) {
                List<ChatMessage> compacted = Context.compact(client, model, messages);
                // 对应原版 messages[:] = compact(...)；没有可压缩内容时 compact 原样返回
                // 同一个列表对象，此时不能 clear（会把它自己也清空），直接跳过原地替换
                if (compacted != messages) {
                    messages.clear();
                    messages.addAll(compacted);
                }
            } else if (session.promptTokens() > SOFT_LIMIT) {
                Context.clearOldToolResults(messages);
            }

            ChatResponse resp = client.create(ChatRequest.of(model, messages, schemas));
            session.setPromptTokens(resp.promptTokens());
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
                safeLog.accept("🔧 " + call.name() + "(" + preview + ")");
                if (listener != null) {
                    listener.onToolStart(call);
                }
                String result = handleCall(call, session.perms(), session.registry(), session.allowedTools());
                if (listener != null) {
                    listener.onToolResult(call, result);
                }
                messages.add(ChatMessage.tool(call.id(), Context.truncateToolResult(result)));
            }
        }

        return "（达到最大步数，已停止）";
    }

    /** 解析参数 → 权限检查 → 执行。永远返回字符串。 */
    public static String handleCall(ToolCall call, PermissionManager perms, ToolRegistry registry) {
        return handleCall(call, perms, registry, null);
    }

    /**
     * 第 9 课：allowed 非空时先校验「模型只能用发给它的工具」——schema 过滤只是没发给它，
     * 防的是模型点名请求一个没出现在它 tools 列表里的工具。
     */
    public static String handleCall(ToolCall call, PermissionManager perms, ToolRegistry registry,
                                    Set<String> allowed) {
        String name = call.name();
        if (allowed != null && !allowed.contains(name)) {
            return "Error: 当前不能使用工具 " + name;
        }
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

    /** 本机入口沿用原来的 Session 和 run，输入、授权与结果交给同一个渠道。 */
    public static void main(String[] args) throws IOException {
        Path workspace = PermissionManager.workspaceFromEnv();
        try (InspectorSession ui = InspectorSession.forCourse(11)) {
            LlmClient client = ui.client();
            McpManager.loadServers();   // 创建会话前先接入配置的工具
            if (ui.input() == null) {
                runTerminal(workspace, client);
                return;
            }
            Session session = new Session("default", workspace, Context.sessionDirFromEnv(),
                    browserAsk(ui.input()), true);
            ui.interact(q -> runBrowserTurn(session, q, client));
        } finally {
            McpManager.closeAll();
        }
    }

    static PermissionManager.AskHandler browserAsk(BrowserInput browser) {
        return (name, args) -> {
            BrowserInput.Reply reply = browser.ask(name, PermissionManager.renderCall(name, args),
                    PermissionManager.REMEMBERABLE.contains(name));
            return new PermissionManager.AskReply(reply.answer(), reply.note());
        };
    }

    private static String prepareInput(Session session, String question) {
        String command = question.strip();
        return command.startsWith("/plan ")
                ? Planning.enterPlanMode(session, command.substring("/plan ".length()))
                : question;
    }

    static String runBrowserTurn(Session session, String question, LlmClient client) throws IOException {
        List<ChatMessage> messages = session.messages();
        List<ChatMessage> before = List.copyOf(messages);
        int previousTokens = session.promptTokens();
        String answer;
        try {
            answer = run(session, prepareInput(session, question), client, MODEL, null, null);
        } catch (RuntimeException failure) {
            // 摘要压缩会重排历史，不能按旧下标截断。保留已配对的工具调用，避免重复执行。
            List<ChatMessage> completed = ChatMessage.completedToolPrefix(messages);
            messages.clear();
            messages.addAll(completed.isEmpty() ? before : completed);
            if (completed.isEmpty()) session.setPromptTokens(previousTokens);
            throw failure;
        }
        return InspectorSession.save(answer, session::save);
    }

    private static void runTerminal(Path workspace, LlmClient client) throws IOException {
        // REPL 和权限确认必须共用同一个读取器（两边各自缓冲会吞掉对方的输入行）；也不要 close 它
        BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PermissionManager.AskHandler terminalAsk =
                (name, toolArgs) -> PermissionManager.askTerminal(stdin, System.out, name, toolArgs);

        Session session = new Session("default", workspace, Context.sessionDirFromEnv(), terminalAsk, true);
        PrintStream out = System.out;
        while (true) {
            out.print("你> ");
            out.flush();
            String line = stdin.readLine();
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
            String answer = run(session, prepareInput(session, q), client);
            out.println("\n" + answer + "\n");
            session.save();
        }
    }
}
