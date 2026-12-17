package com.namiagent.common;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import tools.jackson.databind.node.ObjectNode;

/** 只能从后续请求中证实回传，不能由此断言某个操作已经执行。 */
final class ToolReturns {
    private record Pending(long requestId, Set<String> ids) {}

    // record 的 equals 按值比较。两个并发分支可能恰好收到完全相同的内容和调用编号。
    private final IdentityHashMap<ChatMessage, Pending> pending = new IdentityHashMap<>();
    private final LongPredicate retained;
    private final Consumer<ObjectNode> events;

    ToolReturns(LongPredicate retained, Consumer<ObjectNode> events) {
        this.retained = retained;
        this.events = events;
    }

    synchronized void remember(long requestId, ChatMessage assistant) {
        pending.values().removeIf(item -> !retained.test(item.requestId()));
        if (!assistant.hasToolCalls() || !retained.test(requestId)) return;
        Set<String> ids = new HashSet<>();
        Set<String> duplicates = new HashSet<>();
        for (ToolCall call : assistant.toolCalls()) {
            if (!ids.add(call.id())) duplicates.add(call.id());
        }
        ids.removeAll(duplicates);
        if (!ids.isEmpty()) pending.put(assistant, new Pending(requestId, ids));
    }

    synchronized void match(List<ChatMessage> messages) {
        if (pending.isEmpty()) return;
        for (int i = 0; i < messages.size(); i++) {
            ChatMessage assistant = messages.get(i);
            Pending item = pending.get(assistant);
            if (item == null || !retained.test(item.requestId())) continue;
            // 只考察紧跟这条助手消息的工具回复，跳过重复、缺失或歧义的编号。
            int end = i + 1;
            Set<String> seen = new HashSet<>();
            Set<String> duplicates = new HashSet<>();
            while (end < messages.size() && "tool".equals(messages.get(end).role())) {
                String id = messages.get(end++).toolCallId();
                if (!seen.add(id)) duplicates.add(id);
            }
            for (int j = i + 1; j < end; j++) {
                ChatMessage tool = messages.get(j);
                String id = tool.toolCallId();
                if (!duplicates.contains(id) && item.ids().remove(id)) {
                    events.accept(Json.mapper().createObjectNode().put("type", "tool_return")
                            .put("at", System.currentTimeMillis()).put("requestId", item.requestId())
                            .put("id", id).put("result", tool.content()));
                }
            }
            if (item.ids().isEmpty()) pending.remove(assistant);
            i = end - 1;
        }
    }
}
