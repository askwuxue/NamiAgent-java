package com.namiagent.lesson06;

import com.namiagent.common.Json;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 工具注册表与统一执行器（第 2 课引入、第 3 课加固、第 4 课原样沿用，对应 lessons/lesson-04/tools.py 的 TOOLS / tool / get_schemas / execute）。
 *
 * 1. 用 LinkedHashMap 按注册顺序保存每个工具的 JSON Schema 说明书与处理函数。
 * 2. execute 永远返回字符串、永远不往外抛异常：错误也是一种结果，喂回模型后它能自己看报错重试。
 * 3. 输出超过 MAX_OUTPUT（8000 字符）统一截断，防止大文件或长日志一次撑爆上下文。
 */
public final class ToolRegistry {

    public static final int MAX_OUTPUT = 8000;

    /**
     * 工具处理函数接口：允许直接抛出 IOException 等受检异常，交由 execute() 统一捕获转成文本。
     */
    @FunctionalInterface
    public interface ToolFunction {
        String apply(ObjectNode args) throws Exception;
    }

    public record RegisteredTool(String name, ObjectNode schema, ToolFunction function) {
    }

    private final Map<String, RegisteredTool> tools = new LinkedHashMap<>();

    public void register(String name, String description, ObjectNode parameters, ToolFunction function) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("工具名不能为空");
        }
        if (function == null) {
            throw new IllegalArgumentException("工具处理函数不能为空: " + name);
        }
        ObjectNode schema = Json.mapper().createObjectNode();
        schema.put("type", "function");
        ObjectNode fn = schema.putObject("function");
        fn.put("name", name);
        fn.put("description", description != null ? description : "");
        fn.set("parameters", parameters != null ? parameters : stringParams());

        tools.put(name, new RegisteredTool(name, schema, function));
    }

    /** 返回按注册顺序排列的全部工具说明书，供每次请求模型时传给 tools 字段。 */
    public List<ObjectNode> getSchemas() {
        return tools.values().stream()
                .map(RegisteredTool::schema)
                .toList();
    }

    public Set<String> getToolNames() {
        return Collections.unmodifiableSet(tools.keySet());
    }

    /**
     * 统一执行工具：永远返回字符串，永远不抛异常。
     */
    public String execute(String name, ObjectNode args) {
        RegisteredTool tool = tools.get(name);
        if (tool == null) {
            return "Error: 不存在工具 '" + name + "'，可用工具：" + String.join(", ", tools.keySet());
        }

        String result;
        try {
            ObjectNode safeArgs = args != null ? args : Json.mapper().createObjectNode();
            String raw = tool.function().apply(safeArgs);
            result = raw != null ? raw : "";
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            String detail = (e.getMessage() != null && !e.getMessage().isBlank())
                    ? e.getMessage()
                    : e.toString();
            return "Error: " + e.getClass().getSimpleName() + ": " + detail;
        }

        if (result.length() > MAX_OUTPUT) {
            return result.substring(0, MAX_OUTPUT) + "\n...（已截断，共 " + result.length() + " 字符）";
        }
        return result;
    }

    /**
     * 对应原版 _params(**props)：快速构造「所有参数都是必填字符串」的 JSON Schema，并保持参数声明顺序。
     * 用法：ToolRegistry.stringParams("path", "文件路径", "content", "要写入的完整内容")
     */
    public static ObjectNode stringParams(String... keyAndDescriptions) {
        if (keyAndDescriptions.length % 2 != 0) {
            throw new IllegalArgumentException("keyAndDescriptions 必须成对传入（参数名, 参数说明）");
        }
        ObjectNode params = Json.mapper().createObjectNode();
        params.put("type", "object");
        ObjectNode properties = params.putObject("properties");
        ArrayNode required = params.putArray("required");

        for (int i = 0; i < keyAndDescriptions.length; i += 2) {
            String key = keyAndDescriptions[i];
            String desc = keyAndDescriptions[i + 1];
            ObjectNode prop = properties.putObject(key);
            prop.put("type", "string");
            prop.put("description", desc);
            required.add(key);
        }
        return params;
    }
}
