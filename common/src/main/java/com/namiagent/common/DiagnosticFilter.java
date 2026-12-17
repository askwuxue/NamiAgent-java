package com.namiagent.common;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 只过滤发给查看器的副本，不改变模型上下文、工具参数或终端正文。 */
final class DiagnosticFilter {
    private static final String MASK = "[REDACTED]";
    private static final String HEADER = "Authorization";
    // 参数里可能再次嵌入 JSON，字段名后的双引号会带转义符。
    private static final Pattern AUTH = Pattern.compile("(?i)Authorization[\\\\\"']*\\h*[:=][^\\r\\n]*");
    private static final Pattern PARTIAL = Pattern.compile("(?i)Authorization[\\\\\"']*\\h*\\z");
    private static final Pattern QUOTED_HEADER = Pattern.compile("(?i)([\"'])Authorization\\h*:[^\\r\\n]*?\\1");
    private record Channel(long requestId, String type) {}

    private final List<String> secrets;
    private final Map<Channel, String> pending = new HashMap<>();
    private final Set<Channel> hidingHeader = new HashSet<>();

    DiagnosticFilter(String... values) {
        secrets = Arrays.stream(values).filter(s -> !s.isBlank()).distinct().toList();
    }

    /** 状态中的 id、revision 和时间均由服务器生成，只处理对话和预览文本。 */
    ObjectNode state(ObjectNode raw) {
        ObjectNode copy = raw.deepCopy();
        for (String key : List.of("text", "answer", "error")) {
            if (copy.path(key).isString()) copy.put(key, mask(copy.path(key).asString()));
        }
        if (copy.path("pending") instanceof ObjectNode item) {
            item.put("name", mask(item.path("name").asString("")));
            // shell 预览保留引号后的目标和后续命令，避免脱敏掩盖用户需要审阅的操作。
            String detail = item.path("detail").asString("");
            item.put("detail", mask(QUOTED_HEADER.matcher(detail).replaceAll("$1" + MASK + "$1")));
        }
        return copy;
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
        hidingHeader.remove(key);
        return pending.remove(key);
    }

    // 仅暂存可能跨片段的密钥前缀。普通片段立即发布，推理与正文各自拼接。
    private synchronized String fragment(Channel key, String value) {
        // 鉴权头可能出现在粘贴的文本里。识别后一直跳过本行，下一行仍可实时展示。
        if (hidingHeader.contains(key)) {
            int end = 0;
            while (end < value.length() && value.charAt(end) != '\r' && value.charAt(end) != '\n') end++;
            if (end == value.length()) return "";
            hidingHeader.remove(key);
            value = value.substring(end);
        }
        String raw = pending.getOrDefault(key, "") + value;
        var headers = AUTH.matcher(raw);
        while (headers.find()) {
            if (headers.end() == raw.length()) hidingHeader.add(key);
        }
        String text = mask(raw);
        pending.remove(key);
        var prefix = PARTIAL.matcher(text);
        int keep = prefix.find() ? text.length() - prefix.start() : 0;
        for (int n = Math.min(HEADER.length() - 1, text.length()); n > keep; n--) {
            if (text.regionMatches(true, text.length() - n, HEADER, 0, n)) {
                keep = n;
                break;
            }
        }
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
        value = AUTH.matcher(value).replaceAll(MASK);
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
