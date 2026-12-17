package com.namiagent.common;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 全项目共用的 Jackson 3 JSON 工具（包名为 tools.jackson.*，所有异常均为非受检的 JacksonException）。
 */
public final class Json {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private Json() {
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    public static JsonNode parse(String json) {
        return MAPPER.readTree(json);
    }

    public static ObjectNode parseObject(String json) {
        JsonNode node = MAPPER.readTree(json == null || json.isBlank() ? "{}" : json);
        if (!node.isObject()) {
            throw new IllegalArgumentException("期望 JSON 对象，实际收到: " + node.getNodeType());
        }
        return (ObjectNode) node;
    }

    /** 只排除缺失、非字符串和空串。保留原文，是否接受纯空白由具体工具决定。 */
    public static String requireNonEmptyString(ObjectNode args, String field) {
        JsonNode node = args.path(field);
        if (!node.isString() || node.asString().isEmpty()) {
            throw new IllegalArgumentException("缺少字符串参数 '" + field + "'");
        }
        return node.asString();
    }

    public static String stringify(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    public static String prettyStringify(Object value) {
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
    }
}
