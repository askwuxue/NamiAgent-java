package com.namiagent.lesson01;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.CourseRuntime;
import com.namiagent.common.CourseTools;
import com.namiagent.common.Env;
import com.namiagent.common.InspectorSession;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.ToolCall;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * NamiAgent 第 1 课：最小 Agent（对应 lessons/lesson-01/agent.py）。
 *
 * 运行方式：
 *   LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl :l01-minimal-loop -am compile exec:java -Dexec.args="在当前目录创建 hello.txt，写入你好，再读取它"
 *   LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl :l01-minimal-loop -am compile exec:java -Dexec.args="读取MinimalAgent.java，用三句话总结这个程序"
 *   LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl :l01-minimal-loop -am compile exec:java -Dexec.args="写一个 fib.java，并运行测试 fib(10)"
 */
public final class MinimalAgent {

    public static final String MODEL = Env.getOrDefault("MODEL", OpenAiCompatibleClient.DEFAULT_MODEL);
    public static final int MAX_STEPS = 20;
    public static final String SYSTEM =
            "你是一个能操作本地文件和命令行的编程助手。需要时调用工具，完成任务后直接用文字总结，不要再调用工具。";

    /** 进程级共享一行读取器：避免反复 new Scanner 吃掉缓冲，且千万不要 close(System.in)。 */
    private static final BufferedReader STDIN =
            new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));

    private static final List<ObjectNode> TOOLS = List.of(
            buildTool("read_file", "读取文件内容", orderedProps("path", "文件路径")),
            buildTool("write_file", "写入文件（覆盖）", orderedProps("path", "文件路径", "content", "完整文件内容")),
            buildTool("run_shell", "执行 shell 命令并返回输出", orderedProps("command", "要执行的命令")));

    private MinimalAgent() {
    }

    public static void main(String[] args) {
        if (args.length > 0 && !args[0].isBlank()) {
            run(args[0]);
            return;
        }
        try (var ui = InspectorSession.forCourse(1)) {
            if (ui.input() != null) {
                LlmClient client = ui.client();
                // 每次 run 都创建新消息列表，网页只复用客户端和确认入口。
                ui.interact(task -> run(task, client, MODEL,
                        command -> "y".equals(ui.input().ask("run_shell", command, false).answer()), null));
                return;
            }
        }
        if (CourseRuntime.current() != null) throw new IllegalStateException("课程输入未就绪");
        System.err.println("用法：LANG=zh_CN.UTF-8 rlwrap -A ./mvnw -pl :l01-minimal-loop -am compile exec:java -Dexec.args=\"你的任务\"");
        System.exit(1);
    }

    public static String run(String task) {
        return run(task, OpenAiCompatibleClient.fromEnv(), MODEL, MinimalAgent::confirmInTerminal);
    }

    // ---------- 1. 核心：Agent 循环 ----------
    public static String run(String task, LlmClient client, String model, Predicate<String> confirmShell) {
        return run(task, client, model, confirmShell, System.out::println);
    }

    static String run(String task, LlmClient client, String model, Predicate<String> confirmShell, Consumer<String> log) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(SYSTEM));
        messages.add(ChatMessage.user(task));

        for (int step = 1; step <= MAX_STEPS; step++) {
            ChatResponse resp = client.create(ChatRequest.of(model, messages, TOOLS));
            ChatMessage msg = resp.message();
            messages.add(msg);

            // 模型没有要调用工具 = 它认为任务做完了，循环结束
            if (!msg.hasToolCalls()) {
                String answer = msg.content() != null ? msg.content() : "";
                if (log != null) log.accept("\n[完成，共 " + step + " 步]\n" + answer);
                return answer;
            }

            // 模型要调用工具：逐个执行，并把每个结果作为 tool 消息喂回 messages
            for (ToolCall call : msg.toolCalls()) {
                String name = call.name();
                String rawArgs = call.arguments();
                String preview = rawArgs.length() > 80 ? rawArgs.substring(0, 80) : rawArgs;
                if (log != null) log.accept("[第 " + step + " 步] " + name + "(" + preview + ")");

                String result;
                try {
                    ObjectNode parsedArgs = Json.parseObject(rawArgs);
                    result = dispatchTool(name, parsedArgs, confirmShell);
                } catch (Exception e) {
                    // 工具出错也要原样告诉模型，让它在下一圈自己修正
                    result = "工具执行出错：" + e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                messages.add(ChatMessage.tool(call.id(), result));
            }
        }

        String limit = "[达到 " + MAX_STEPS + " 步上限，已停止]";
        if (log == null) return limit;
        log.accept("\n" + limit);
        return "";
    }

    // ---------- 2. 工具实现：就是普通的 Java 方法 ----------
    private static String dispatchTool(String name, ObjectNode args, Predicate<String> confirmShell) throws Exception {
        return switch (name) {
            case "read_file" -> readFile(requireString(args, "path"));
            case "write_file" -> writeFile(requireString(args, "path"), requireString(args, "content"));
            case "run_shell" -> runShell(requireString(args, "command"), confirmShell);
            default -> throw new IllegalArgumentException("不存在工具: " + name);
        };
    }

    static String readFile(String path) throws IOException {
        return Files.readString(CourseTools.resolve(path), StandardCharsets.UTF_8);
    }

    static String writeFile(String path, String content) throws IOException {
        Files.writeString(CourseTools.resolve(path), content, StandardCharsets.UTF_8);
        return "已写入 " + path + "（" + content.length() + " 字符）";
    }

    static String runShell(String command, Predicate<String> confirmShell) throws IOException, InterruptedException {
        // 第 1 课先用最朴素的权限控制：每条命令人工确认
        if (!confirmShell.test(command)) {
            return "用户拒绝执行该命令";
        }
        Path outFile = Files.createTempFile("nami-l01-out-", ".tmp");
        Path errFile = Files.createTempFile("nami-l01-err-", ".tmp");
        try {
            Process process = CourseTools.start(new ProcessBuilder("/bin/sh", "-c", command)
                    .redirectOutput(outFile.toFile())
                    .redirectError(errFile.toFile()));
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                CourseTools.terminate(process);
                return "命令超时（60 秒）";
            }
            String combined = Files.readString(outFile, StandardCharsets.UTF_8)
                    + Files.readString(errFile, StandardCharsets.UTF_8);
            if (combined.isEmpty()) {
                return "(无输出)";
            }
            // 保留末尾 4000 字符，避免命令输出太长撑爆上下文
            return combined.length() > 4000 ? combined.substring(combined.length() - 4000) : combined;
        } finally {
            Files.deleteIfExists(outFile);
            Files.deleteIfExists(errFile);
        }
    }

    private static boolean confirmInTerminal(String command) {
        // 本课带参运行时也接受管道输入，仅明确答 y 才执行。
        System.out.print("\n[需要确认] 执行命令：" + command + "\n允许？(y/n) ");
        System.out.flush();
        try {
            String line = STDIN.readLine();
            return line != null && line.strip().equalsIgnoreCase("y");
        } catch (IOException e) {
            return false;
        }
    }

    // ---------- 3. 工具说明 Schema：告诉模型有哪些工具、参数是什么 ----------
    private static ObjectNode buildTool(String name, String description, Map<String, String> props) {
        ObjectNode root = Json.mapper().createObjectNode();
        root.put("type", "function");
        ObjectNode fn = root.putObject("function");
        fn.put("name", name);
        fn.put("description", description);

        ObjectNode params = fn.putObject("parameters");
        params.put("type", "object");
        ObjectNode properties = params.putObject("properties");
        ArrayNode required = params.putArray("required");

        for (Map.Entry<String, String> entry : props.entrySet()) {
            ObjectNode prop = properties.putObject(entry.getKey());
            prop.put("type", "string");
            prop.put("description", entry.getValue());
            required.add(entry.getKey());
        }
        return root;
    }

    private static Map<String, String> orderedProps(String... keyValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static String requireString(ObjectNode args, String field) {
        if (!args.path(field).isString()) {
            throw new IllegalArgumentException("缺少字符串参数 '" + field + "'");
        }
        return args.path(field).asString();
    }
}
