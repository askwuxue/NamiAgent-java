package com.namiagent.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class InspectorEventsTest {
    private final List<ObjectNode> events = new ArrayList<>();

    private static ObjectNode event(String type, long id, String text) {
        return Json.mapper().createObjectNode().put("type", type).put("requestId", id).put("text", text);
    }

    @Test
    void filtersDiagnosticCopiesAndSecretsSplitAcrossInterleavedFragments() {
        String key = "local-test-credential";
        DiagnosticFilter filter = new DiagnosticFilter(key, "telegram-test-token");
        ObjectNode request = event("request", 1, "<script>alert(1)</script>");
        var body = request.putObject("body");
        request.putObject("args").put(key, "字段").put("API_KEY", "只限本机");
        body.putArray("messages").addObject().put("content", key).put("Authorization", "Bearer secret");
        filter.publish(request, events::add);
        filter.publish(event("delta", 1, "回答 local-test-"), events::add);
        filter.publish(event("reasoning", 1, "telegram-"), events::add);
        filter.publish(event("delta", 2, "另一个 local"), events::add);
        filter.publish(event("delta", 1, "credential。"), events::add);
        filter.publish(event("reasoning", 1, "test-token"), events::add);
        filter.publish(event("response", 1, key), events::add);
        filter.publish(event("error", 2, "中断"), events::add);
        assertThat(events).extracting(e -> e.path("text").asString()).containsExactly(
                "<script>alert(1)</script>", "回答 ", "另一个 ", "[REDACTED]。", "[REDACTED]",
                "[REDACTED]", "local", "中断");
        assertThat(Json.stringify(events)).doesNotContain(key, "telegram-", "Authorization", "Bearer", "local-test-", "只限本机");
        assertThat(Json.stringify(request)).contains(key, "Bearer secret");
    }

    @Test
    void stateKeepsControlFieldsAndHidesCredentialsInApprovalsAndSplitHeaders() {
        var filter = new DiagnosticFilter("abc-placeholder");
        ObjectNode raw = Json.mapper().createObjectNode().put("revision", 42).put("text", "abc-placeholder")
                .put("answer", "Authorization: Bearer private-value\n正常").put("error", "abc-placeholder");
        raw.putObject("pending").put("id", "abc-placeholder-unique").put("detail", "写入 abc-placeholder")
                .put("name", "read_abc-placeholder").put("rememberable", false);
        ObjectNode state = filter.state(raw);
        assertThat(state.path("revision").asInt()).isEqualTo(42);
        assertThat(state.path("pending").path("id").asString()).isEqualTo("abc-placeholder-unique");
        assertThat(state.toString()).containsOnlyOnce("abc-placeholder").contains("正常", "写入 [REDACTED]")
                .doesNotContain("private-value");
        assertThat(raw.toString()).contains("private-value", "写入 abc-placeholder");
        for (String part : List.of("前缀 auth", "oriZation ", ": Bearer ", "private", "-value\n正常")) {
            filter.publish(event("delta", 3, part), events::add);
        }
        assertThat(events).extracting(e -> e.path("text").asString())
                .containsExactly("前缀 ", "[REDACTED]", "\n正常");
    }

    @Test
    void approvalPreservesTheRestOfTheCommandAndEscapedAuthorizationIsHidden() {
        var filter = new DiagnosticFilter();
        var state = Json.mapper().createObjectNode();
        state.putObject("pending").put("detail",
                "curl -H 'Authorization: Bearer hidden' https://example.test && printf hello");
        assertThat(filter.state(state).path("pending").path("detail").asString())
                .isEqualTo("curl -H '[REDACTED]' https://example.test && printf hello");
        String raw = Json.stringify(java.util.Map.of("content", "{\"Authorization\":\"Bearer hidden\"}"));
        filter.publish(event("request", 1, raw), events::add);
        for (String ch : raw.split("")) filter.publish(event("delta", 1, ch), events::add);
        filter.publish(event("response", 1, raw), events::add);
        assertThat(events.stream().map(e -> e.path("text").asString()).reduce("", String::concat))
                .contains("[REDACTED]").doesNotContain("hidden", "Bearer");
    }

    @Test
    void singleCharacterPlaceholderCannotDamageNumbersOrOrdinaryText() {
        DiagnosticFilter filter = new DiagnosticFilter("1");
        for (String part : List.of("第 ", "1", " 次")) {
            filter.publish(event("delta", 1, part), events::add);
        }
        assertThat(events).extracting(e -> e.path("text").asString()).containsExactly("第 ", "1", " 次");
        events.clear();
        filter.publish(event("turn_start", 1, "第 1 次").put("turn", 1), events::add);
        assertThat(events.getFirst().path("turn").asInt()).isOne();
        assertThat(events.getFirst().path("text").asString()).isEqualTo("第 1 次");
    }

    @Test
    void returnRequiresTheSameAssistantAndAnUnambiguousCall() {
        ToolReturns links = new ToolReturns(Set.of(1L, 2L, 3L)::contains, events::add);
        ToolCall call = ToolCall.function("same", "write_file", "{}");
        ChatMessage first = ChatMessage.assistant(null, null, List.of(call));
        ChatMessage second = first.withContent(null);
        assertThat(first).isEqualTo(second).isNotSameAs(second);
        links.remember(1, first);
        links.remember(2, second);
        ChatMessage refused = ChatMessage.tool("same", "[权限拒绝] n");
        links.match(List.of(first.withContent(null), refused));
        links.match(List.of(first, ChatMessage.user("隔断"), refused));
        links.match(List.of(second, refused, refused));
        ChatMessage ambiguous = ChatMessage.assistant(null, null, List.of(call, call));
        links.remember(3, ambiguous);
        links.match(List.of(ambiguous, refused));
        assertThat(events).isEmpty();

        links.match(List.of(second, refused));
        links.match(List.of(first, ChatMessage.tool("same", "第一段…已截断"), second, refused));
        assertThat(events).extracting(e -> e.path("requestId").asLong()).containsExactly(2L, 1L);
        assertThat(events).extracting(e -> e.path("result").asString()).containsExactly("[权限拒绝] n", "第一段…已截断");
        for (var e : events) assertThat(e.path("type").asString()).isEqualTo("tool_return");
    }

    @Test
    void evictedRequestsCannotBeLinkedToLaterMessages() {
        var retained = new java.util.HashSet<>(Set.of(1L));
        var links = new ToolReturns(retained::contains, events::add);
        ChatMessage reply = ChatMessage.assistant(null, null, List.of(ToolCall.function("a", "run", "{}")));
        links.remember(1, reply);
        retained.clear();
        links.match(List.of(reply, ChatMessage.tool("a", "已执行")));
        assertThat(events).isEmpty();
    }
}
