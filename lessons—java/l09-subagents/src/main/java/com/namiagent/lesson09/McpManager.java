package com.namiagent.lesson09;

import com.namiagent.common.CourseTools;
import com.namiagent.common.Json;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 8 课：MCP 接入管理（对应 lessons/lesson-09/mcp_client.py 的模块级 load_servers / register_server / close_all）。
 *
 * <p>职责：读 {@code STATE_DIR/mcp.json}（注意是状态目录，不是工作区——能改配置就能让 Agent
 * 启动任意程序，所以配置必须放在 Agent 的文件工具够不到的地方），拉起每个服务器，握手，
 * 然后把它的工具注册成 {@code mcp__服务器__工具}。
 *
 * <p>安全默认值：MCP 工具的风险一律按 CONFIRM 处理；只有配置在 {@code safe_tools} 里
 * 点名的工具才登记为 {@link Risk#SAFE}。单个服务器启动失败只打日志，不影响其他服务器。
 *
 * <p>与原版的差异：Python 的 TOOLS 是模块级全局字典，load_servers 直接往里塞；Java 的
 * {@link ToolRegistry} 属于每个会话，所以这里把「发现工具」与「注册进某个会话」拆开——
 * {@link #loadServers()} 只发现并缓存，{@link #attach(ToolRegistry)} 把缓存的工具注册进
 * 传进来的注册表（Session 构造时调用；main 也会提前 loadServers，让服务器在收第一条消息前就起来）。
 */
public final class McpManager {

    /** 已启动的服务器连接（名字 → 连接），对应原版 SERVERS。 */
    public static final Map<String, McpServerConnection> SERVERS = new LinkedHashMap<>();

    /** 已发现的工具（懒加载后缓存；每个会话注册时复用，不反复向服务器 listTools）。 */
    private static final List<McpTool> REGISTERED = new ArrayList<>();

    private static boolean loaded = false;

    /** 一个 MCP 工具的静态说明书（服务器名字、工具名、入参 schema、描述、所属连接）。 */
    private record McpTool(String server, String tool, ObjectNode inputSchema,
                           String description, McpServerConnection connection) {
    }

    private McpManager() {
    }

    /** 默认配置位置：STATE_DIR/mcp.json（工作区之外）。 */
    public static Path configFile() {
        return Context.stateDirFromEnv().resolve("mcp.json");
    }

    /** main 入口用：提前启动配置里的全部服务器（对应原版 main 里的 mcp_client.load_servers()）。 */
    public static void loadServers() {
        loadServers(configFile(), CourseTools::log);
    }

    /**
     * 读配置并启动每个服务器。配置文件不存在就安静返回（没接 MCP 的普通机器）；
     * 配置本身不是合法 JSON 会直接抛出（对应原版 json.loads 崩溃）；单个服务器起不来只记日志。
     */
    public static void loadServers(Path configFile, Consumer<String> log) {
        if (!Files.exists(configFile)) {
            return;
        }
        loaded = true;
        ObjectNode config = Json.parseObject(readFile(configFile));
        JsonNode servers = config.path("servers");
        if (!servers.isObject()) {
            return;
        }
        for (Map.Entry<String, JsonNode> entry : servers.properties()) {
            String name = entry.getKey();
            JsonNode spec = entry.getValue();
            McpServerConnection conn = null;
            try {
                String command = spec.path("command").isString() ? spec.path("command").asString() : "";
                List<String> serverArgs = new ArrayList<>();
                for (JsonNode a : spec.path("args")) {
                    if (a.isString()) {
                        serverArgs.add(a.asString());
                    }
                }
                Map<String, String> env = new HashMap<>();
                JsonNode envNode = spec.path("env");
                if (envNode.isObject()) {
                    for (Map.Entry<String, JsonNode> e : envNode.properties()) {
                        if (e.getValue().isString()) {
                            env.put(e.getKey(), e.getValue().asString());
                        }
                    }
                }
                conn = new McpServerConnection(name, command, serverArgs, env);
                conn.initialize();
                int count = registerServer(conn, stringSet(spec.path("safe_tools")));
                log.accept("[MCP] " + name + "：已接入 " + count + " 个工具");
            } catch (Exception e) {   // 一个服务器起不来，不影响其他的
                if (conn != null && SERVERS.get(name) != conn) conn.close();
                log.accept("[MCP] " + name + " 启动失败：" + e);
            }
        }
    }

    /**
     * 把一个服务器的全部工具登记为 mcp__服务器__工具（对应原版 register_server）。
     * 只登记进缓存与风险表；真正注册进会话的注册表由 {@link #attach} 完成。
     *
     * @param safe 配置里点名的只读工具（裸工具名，不带 mcp__ 前缀）
     * @return 登记的工具数
     */
    public static int registerServer(McpServerConnection server, Set<String> safe) {
        int count = 0;
        for (JsonNode t : server.listTools()) {
            String tool = t.path("name").asString("");
            if (tool.isEmpty()) {
                continue;
            }
            String description = t.path("description").isString() ? t.path("description").asString() : "";
            if (description.length() > 1000) {   // 描述也是提示词，限个长度
                description = description.substring(0, 1000);
            }
            ObjectNode inputSchema = t.path("inputSchema").isObject()
                    ? (ObjectNode) t.path("inputSchema").deepCopy()
                    : emptyParams();
            REGISTERED.add(new McpTool(server.name(), tool, inputSchema, description, server));
            // 默认不登记风险 = 按 CONFIRM 处理；只有配置里点名的工具才算只读
            if (safe.contains(tool)) {
                PermissionManager.TOOL_RISK.put("mcp__" + server.name() + "__" + tool, Risk.SAFE);
            }
            count++;
        }
        SERVERS.put(server.name(), server);
        loaded = true;
        return count;
    }

    /**
     * 把已发现的 MCP 工具注册进一个会话的注册表（Session 构造时调用）。
     * 还没加载过配置就先懒加载（覆盖不经 main 创建的会话，比如定时任务的 task 会话）。
     */
    public static void attach(ToolRegistry registry) {
        if (!loaded) {
            loadServers(configFile(), CourseTools::log);
        }
        for (McpTool t : REGISTERED) {
            String full = "mcp__" + t.server() + "__" + t.tool();
            registry.register(
                    full,
                    "[MCP:" + t.server() + "] " + t.description(),
                    t.inputSchema(),
                    args -> t.connection().callTool(t.tool(), args));
        }
    }

    /** 关闭全部连接并清空登记（对应原版 close_all）。 */
    public static void closeAll() {
        for (McpServerConnection s : SERVERS.values()) {
            s.close();
        }
        SERVERS.clear();
        REGISTERED.clear();
        loaded = false;
    }

    // ---------- 小工具 ----------

    private static String readFile(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalStateException("读 MCP 配置失败: " + file, e);
        }
    }

    private static Set<String> stringSet(JsonNode node) {
        Set<String> result = new HashSet<>();
        for (JsonNode item : node) {
            if (item.isString()) {
                result.add(item.asString());
            }
        }
        return result;
    }

    private static ObjectNode emptyParams() {
        ObjectNode params = Json.mapper().createObjectNode();
        params.put("type", "object");
        params.putObject("properties");
        return params;
    }
}
