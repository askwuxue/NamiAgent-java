package com.namiagent.lesson10;

import com.namiagent.common.Json;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 8 课：一条 MCP 服务器连接（对应 lessons/lesson-10/mcp_client.py 的 MCPServer）。
 *
 * <p>MCP 服务器是一个独立进程。我们通过它的 stdin/stdout 收发 JSON-RPC 2.0 消息，
 * 每条消息一行（换行即一条完整消息）。握手之后问它有哪些工具，再由 {@link McpManager}
 * 把每个工具注册进 {@link ToolRegistry}。
 *
 * <p>三个工程细节：
 * <ol>
 *   <li>服务器的日志走 stderr——必须丢弃，绝不能混进 stdout（那是我们自己的协议通道）；</li>
 *   <li>{@code readLine()} 本身无法超时，用「临时线程读 + 主线程 join 定时」实现 30 秒超时；</li>
 *   <li>第 9 课的子 Agent 会并发调用同一个服务器：id 分配与「按行读响应」整体持
 *       {@link ReentrantLock}，否则两个线程会交错读到对方的响应。</li>
 * </ol>
 */
public final class McpServerConnection {

    public static final String PROTOCOL_VERSION = "2025-11-25";
    /** 单行响应的等待上限（秒），防服务器卡死拖住整个 Agent。 */
    public static final int TIMEOUT_SECONDS = 30;

    private final String name;
    private final Process proc;
    private final OutputStream stdin;
    private final BufferedReader stdout;
    private long nextId = 0;
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * 拉起子进程并打开双向字符流。
     *
     * @param env 叠加在当前进程环境之上的额外环境变量（对应原版 {**os.environ, **env}；null 表示不叠加）
     */
    public McpServerConnection(String name, String command, List<String> args, Map<String, String> env)
            throws IOException {
        this.name = name;
        List<String> cmdline = new ArrayList<>();
        cmdline.add(command);
        if (args != null) {
            cmdline.addAll(args);
        }
        ProcessBuilder pb = new ProcessBuilder(cmdline);
        if (env != null) {
            pb.environment().putAll(env);   // ProcessBuilder 默认继承父进程环境，这里只做叠加
        }
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);   // 服务器日志：丢弃，绝不混进 stdout
        this.proc = pb.start();
        this.stdin = new BufferedOutputStream(proc.getOutputStream(), 8192);
        this.stdout = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
    }

    public String name() {
        return name;
    }

    // ---------- JSON-RPC ----------

    /** 一条消息一行：整段 JSON + 换行，立刻 flush（子进程不收到换行不会开始读）。 */
    private void send(ObjectNode msg) throws IOException {
        byte[] bytes = (Json.stringify(msg) + "\n").getBytes(StandardCharsets.UTF_8);
        stdin.write(bytes);
        stdin.flush();
    }

    /**
     * 发一个请求，等到与它 id 对应的响应为止。
     * 中途收到别人的响应或服务器主动发来的通知（没有 id），直接跳过——这一版先忽略通知。
     */
    public ObjectNode request(String method, ObjectNode params) {
        lock.lock();
        try {
            long rid = ++nextId;
            ObjectNode msg = Json.mapper().createObjectNode();
            msg.put("jsonrpc", "2.0");
            msg.put("id", rid);
            msg.put("method", method);
            msg.set("params", params != null ? params : Json.mapper().createObjectNode());
            send(msg);

            while (true) {
                String line = readLine();
                JsonNode reply = Json.parse(line);
                JsonNode id = reply.path("id");
                if (!id.isNumber() || id.asLong() != rid) {
                    continue;   // 通知或别人的响应：不是我的，继续等
                }
                if (reply.has("error")) {
                    JsonNode error = reply.get("error");
                    throw new McpException(
                            error.path("code").asLong() + ": " + error.path("message").asString());
                }
                JsonNode result = reply.get("result");
                if (result == null || !result.isObject()) {
                    throw new McpException("MCP 服务器 " + name + " 的响应缺少 result 对象");
                }
                return (ObjectNode) result;
            }
        } catch (IOException e) {
            throw new McpException("MCP 服务器 " + name + " 通信失败: " + e, e);
        } finally {
            lock.unlock();
        }
    }

    /** 发一个通知（fire-and-forget，不需要响应）。 */
    public void notify(String method, ObjectNode params) {
        lock.lock();
        try {
            ObjectNode msg = Json.mapper().createObjectNode();
            msg.put("jsonrpc", "2.0");
            msg.put("method", method);
            msg.set("params", params != null ? params : Json.mapper().createObjectNode());
            send(msg);
        } catch (IOException e) {
            throw new McpException("MCP 服务器 " + name + " 通信失败: " + e, e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 读一行，最多等 {@link #TIMEOUT_SECONDS} 秒。
     * {@code BufferedReader.readLine()} 是阻塞调用、没有超时参数，所以把「读」交给一个临时线程，
     * 主线程 {@code join(时限)}——超时线程可能还堵在 readLine 上（进程退出后它会自然结束）。
     */
    private String readLine() {
        String[] result = new String[1];
        Thread reader = new Thread(() -> {
            try {
                result[0] = stdout.readLine();
            } catch (IOException e) {
                result[0] = null;
            }
        }, "mcp-" + name + "-reader");
        reader.setDaemon(true);
        reader.start();
        try {
            reader.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new McpException("等待 MCP 服务器 " + name + " 响应时被中断");
        }
        if (result[0] == null) {
            throw new McpException("MCP 服务器 " + name + " 没有响应或已退出");
        }
        return result[0];
    }

    // ---------- MCP 协议方法 ----------

    /** 握手：initialize + notifications/initialized，返回服务器自报的信息。 */
    public ObjectNode initialize() {
        ObjectNode params = Json.mapper().createObjectNode();
        params.put("protocolVersion", PROTOCOL_VERSION);
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "nami-agent").put("version", "0.8");
        ObjectNode info = request("initialize", params);
        notify("notifications/initialized", null);
        return info;
    }

    /** 列出全部工具。工具多时服务器会分页（nextCursor），循环取完。 */
    public List<JsonNode> listTools() {
        List<JsonNode> tools = new ArrayList<>();
        String cursor = null;
        while (true) {
            ObjectNode params = Json.mapper().createObjectNode();
            if (cursor != null) {
                params.put("cursor", cursor);
            }
            ObjectNode result = request("tools/list", params);
            for (JsonNode t : result.path("tools")) {
                tools.add(t);
            }
            JsonNode next = result.get("nextCursor");
            cursor = next != null && next.isString() && !next.asString().isEmpty()
                    ? next.asString()
                    : null;
            if (cursor == null) {
                return tools;
            }
        }
    }

    /**
     * 调用工具：文本块直接拼接；图片、音频等非文本块用占位符告诉模型有这么个东西；
     * {@code isError} 为真时加 {@code Error: } 前缀（错误也是一种结果，喂回模型让它换路）。
     */
    public String callTool(String tool, ObjectNode arguments) {
        ObjectNode params = Json.mapper().createObjectNode();
        params.put("name", tool);
        params.set("arguments", arguments != null ? arguments : Json.mapper().createObjectNode());
        ObjectNode result = request("tools/call", params);

        List<String> parts = new ArrayList<>();
        for (JsonNode block : result.path("content")) {
            if ("text".equals(block.path("type").asString())) {
                parts.add(block.path("text").asString());
            } else {
                parts.add("[" + block.path("type").asString() + " 内容，已省略]");
            }
        }
        String text = String.join("\n", parts);
        if (text.isEmpty()) {
            text = "(空结果)";
        }
        return result.path("isError").asBoolean(false) ? "Error: " + text : text;
    }

    /**
     * 优雅关闭（对应原版 close）：先关子进程的 stdin，让它读完 EOF 自己退出；等 3 秒不行再强杀。
     */
    public void close() {
        try {
            stdin.close();
            if (!proc.waitFor(3, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
            }
        } catch (IOException e) {
            proc.destroyForcibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proc.destroyForcibly();
        }
    }
}
