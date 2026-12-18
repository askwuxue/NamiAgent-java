package com.namiagent.lesson11;

import com.namiagent.common.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 8 课：一个只用 JDK 标准库写的 MCP 服务器，用来测试客户端（对应 lessons/lesson-11/demo_mcp_server.py）。
 *
 * <p>两个工具：
 * <ul>
 *   <li>now：返回当前时间（只读）；</li>
 *   <li>word_count：统计一段文字的字符数和行数（只读）。</li>
 * </ul>
 *
 * <p>真实项目里一般用官方 SDK 写服务器，这里手写是为了看清协议本身：一行一条 JSON-RPC，
 * 有 id 的必须回，没有 id 的是通知不用回，日志只能写 stderr（stdout 是协议通道）。
 * 测试会把它作为真实子进程拉起，端到端验证 {@link McpServerConnection}。
 */
public final class DemoMcpServer {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private static final ArrayNode TOOLS = buildTools();

    private static ArrayNode buildTools() {
        ArrayNode tools = Json.mapper().createArrayNode();
        ObjectNode now = tools.addObject();
        now.put("name", "now");
        now.put("description", "返回当前的本地时间。");
        ObjectNode nowSchema = now.putObject("inputSchema");
        nowSchema.put("type", "object");
        nowSchema.putObject("properties");

        ObjectNode wordCount = tools.addObject();
        wordCount.put("name", "word_count");
        wordCount.put("description", "统计一段文字的字符数和行数。");
        ObjectNode wcSchema = wordCount.putObject("inputSchema");
        wcSchema.put("type", "object");
        ObjectNode textProp = wcSchema.putObject("properties").putObject("text");
        textProp.put("type", "string");
        wcSchema.putArray("required").add("text");
        return tools;
    }

    private DemoMcpServer() {
    }

    public static void main(String[] args) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {   // 一行一条消息
            if (line.isBlank()) {
                continue;
            }
            ObjectNode msg = Json.parseObject(line);
            if (!msg.has("id")) {                  // 通知（比如 notifications/initialized）不需要回复
                continue;
            }
            ObjectNode reply = Json.mapper().createObjectNode();
            reply.put("jsonrpc", "2.0");
            reply.set("id", msg.get("id"));
            try {
                reply.set("result", handle(msg));
            } catch (IllegalArgumentException e) {   // 未知方法 → JSON-RPC error
                ObjectNode error = reply.putObject("error");
                error.put("code", -32601);
                error.put("message", e.getMessage());
            }
            System.out.println(Json.stringify(reply));
            System.out.flush();
            System.err.println("[demo] 处理了 " + msg.path("method").asString());   // 日志只能写 stderr
        }
    }

    private static ObjectNode handle(ObjectNode msg) {
        String method = msg.path("method").asString("");
        switch (method) {
            case "initialize" -> {
                ObjectNode params = msg.path("params").isObject()
                        ? (ObjectNode) msg.path("params")
                        : Json.mapper().createObjectNode();
                ObjectNode result = Json.mapper().createObjectNode();
                result.put("protocolVersion", params.path("protocolVersion").isString()
                        ? params.path("protocolVersion").asString()
                        : McpServerConnection.PROTOCOL_VERSION);
                result.putObject("capabilities").putObject("tools");
                result.putObject("serverInfo").put("name", "demo").put("version", "1.0");
                return result;
            }
            case "tools/list" -> {
                ObjectNode result = Json.mapper().createObjectNode();
                result.set("tools", TOOLS);
                return result;
            }
            case "tools/call" -> {
                ObjectNode params = msg.path("params").isObject()
                        ? (ObjectNode) msg.path("params")
                        : Json.mapper().createObjectNode();
                ObjectNode arguments = params.path("arguments").isObject()
                        ? (ObjectNode) params.path("arguments")
                        : Json.mapper().createObjectNode();
                return call(params.path("name").asString(""), arguments);
            }
            default -> throw new IllegalArgumentException("未知方法 " + method);
        }
    }

    /** 调工具：返回 content + isError（调了不存在的工具也是“正常结果”，用 isError 表达）。 */
    private static ObjectNode call(String name, ObjectNode args) {
        String text;
        boolean isError;
        if (name.equals("now")) {
            text = LocalDateTime.now().format(FORMAT);
            isError = false;
        } else if (name.equals("word_count")) {
            String input = args.path("text").isString() ? args.path("text").asString() : "";
            int lines = input.isEmpty() ? 1 : input.split("\\R").length;
            text = input.length() + " 个字符，" + lines + " 行";
            isError = false;
        } else {
            text = "没有工具 " + name;
            isError = true;
        }
        ObjectNode result = Json.mapper().createObjectNode();
        result.putArray("content").addObject().put("type", "text").put("text", text);
        result.put("isError", isError);
        return result;
    }
}
