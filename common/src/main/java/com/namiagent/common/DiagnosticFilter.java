package com.namiagent.common;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 只过滤发给查看器的副本，不改变模型上下文、工具参数或终端正文。 */
final class DiagnosticFilter {
    private static final String MASK = "[REDACTED]";
    private record Channel(long requestId, String type) {}

    private final List<String> secrets;
    private final Map<Channel, String> pending = new HashMap<>();

    DiagnosticFilter(String... values) {
        secrets = Arrays.stream(values).filter(s -> !s.isBlank()).distinct().toList();
    }

    void publish(ObjectNode event, Consumer<ObjectNode> sink) {
        String type = event.path("type").asString();
        long id = event.path("requestId").asLong(0);
        if (type.equals("delta") || type.equals("reasoning")) {
            String text = fragment(new Channel(id, type), event.path("text").asString(""));
            if (!text.isEmpty()) sink.accept(event.deepCopy().put("text", text));
            return;
        }
        if (type.equals("response") || type.equals("error")) {
            // 普通结尾也可能恰好与密钥前缀重合。收到终态后才能确认剩余字符是正文。
            for (String kind : List.of("delta", "reasoning")) {
                String tail = take(new Channel(id, kind));
                if (tail != null) {
                    ObjectNode part = Json.mapper().createObjectNode().put("requestId", id)
                            .put("type", kind).put("text", tail);
                    for (String key : List.of("at", "turn", "step")) {
                        if (event.has(key)) part.set(key, event.path(key));
                    }
                    sink.accept(part);
                }
            }
        }
        ObjectNode copy = Json.mapper().createObjectNode();
        for (var field : event.properties()) {
            String key = field.getKey();
            copy.set(key, key.equals("type") ? field.getValue() : clean(field.getValue(), key.equals("args") || key.equals("usage")));
        }
        sink.accept(copy);
    }

    private synchronized String take(Channel key) {
        return pending.remove(key);
    }

    // 仅暂存可能跨片段的密钥前缀。普通片段立即发布，推理与正文各自拼接。
    private synchronized String fragment(Channel key, String value) {
        String text = mask(pending.getOrDefault(key, "") + value);
        pending.remove(key);
        int keep = 0;
        for (String secret : secrets) {
            for (int n = Math.min(secret.length() - 1, text.length()); n > keep; n--) {
                if (text.regionMatches(text.length() - n, secret, 0, n)) {
                    keep = n;
                    break;
                }
            }
        }
        int split = text.length() - keep;
        if (keep > 0) pending.put(key, text.substring(split));
        return text.substring(0, split);
    }

    private String mask(String value) {
        for (String secret : secrets) {
            // 单字符本地占位符也可能是普通正文的整个片段，例如「第 」「1」「 次」。
            if (secret.length() > 1) value = value.replace(secret, MASK);
        }
        return value;
    }

    private JsonNode clean(JsonNode value, boolean freeKeys) {
        if (value.isString()) return Json.mapper().valueToTree(mask(value.asString()));
        if (value.isObject()) {
            var object = Json.mapper().createObjectNode();
            for (var field : value.properties()) {
                String name = field.getKey();
                if (name.equalsIgnoreCase("Authorization")) continue;
                if (name.equalsIgnoreCase("API_KEY") || name.equalsIgnoreCase("TG_BOT_TOKEN")) {
                    object.put(name, MASK);
                } else {
                    // 工具参数也可能用密钥作为属性名。只改副本，不影响实际调用。
                    object.set(freeKeys ? mask(name) : name,
                            clean(field.getValue(), freeKeys || name.equals("properties")));
                }
            }
            return object;
        }
        if (value.isArray()) {
            var array = Json.mapper().createArrayNode();
            for (JsonNode item : value) array.add(clean(item, freeKeys));
            return array;
        }
        return value;
    }
}
