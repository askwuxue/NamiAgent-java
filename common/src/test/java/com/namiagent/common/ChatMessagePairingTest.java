package com.namiagent.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.interaction.MessageRecovery;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatMessagePairingTest {

    @Test
    void failedTurnWithoutACompleteGroupRestoresTheOriginalObjectsAndUsage() {
        var system = ChatMessage.system("原提示");
        var messages = new ArrayList<>(List.of(system));
        var failure = new IllegalStateException("断流");
        int[] tokens = {24_001};
        assertThatThrownBy(() -> MessageRecovery.run(messages, () -> {
            messages.clear();
            messages.add(ChatMessage.system("摘要"));
            messages.add(ChatMessage.user("问题"));
            messages.add(ChatMessage.assistant(null, null, List.of(ToolCall.function("a", "read_file", "{}"))));
            tokens[0] = 10;
            throw failure;
        }, () -> tokens[0] = 24_001)).isSameAs(failure);
        assertThat(messages).hasSize(1);
        assertThat(messages.getFirst()).isSameAs(system);
        assertThat(tokens[0]).isEqualTo(24_001);
    }

    @Test
    void completedGroupsSurviveCompactionAndReusedIdsWithoutRollingBackUsage() {
        var messages = new ArrayList<>(List.of(ChatMessage.system("旧历史")));
        var alias = messages;
        var call = ToolCall.function("a", "read_file", "{}");
        var assistant = ChatMessage.assistant(null, null, List.of(call));
        var result = ChatMessage.tool("a", "已读");
        var failure = new IllegalStateException("半组");
        assertThatThrownBy(() -> MessageRecovery.run(messages, () -> {
            messages.clear();
            messages.addAll(List.of(ChatMessage.system("摘要"), ChatMessage.user("本轮"), assistant, result,
                    ChatMessage.assistant(null, null, List.of(call, call)), ChatMessage.tool("a", "只返回一个")));
            throw failure;
        }, () -> { throw new AssertionError("已完成工具组，应保留最新用量"); })).isSameAs(failure);
        assertThat(alias).hasSize(4);
        assertThat(alias.get(2)).isSameAs(assistant);
        assertThat(alias.getLast()).isSameAs(result);
    }

    @Test
    void snapshotKeepsCompleteGroupsAndSkipsPartialTrailingGroup() {
        var call = ToolCall.function("a", "write_file", "{}");
        var another = ToolCall.function("b", "read_file", "{}");
        var completed = List.of(ChatMessage.user("写文件"), ChatMessage.assistant(null, null, List.of(call)),
                ChatMessage.tool("a", "已写入"));
        var messages = new ArrayList<>(completed);
        messages.add(ChatMessage.assistant(null, null, List.of(call, another)));
        messages.add(ChatMessage.tool("a", "已写入"));
        assertThat(ChatMessage.completedToolPrefix(messages)).isEqualTo(completed);
        messages.add(ChatMessage.tool("b", "内容"));
        var snapshot = ChatMessage.completedToolPrefix(messages);
        assertThat(snapshot).isEqualTo(messages);
        messages.clear();
        assertThat(snapshot).hasSize(6);
    }

    @Test
    void mismatchedToolResultCannotBePairedAcrossTurns() {
        var calls = List.of(ToolCall.function("a", "read_file", "{}"));
        var messages = List.of(ChatMessage.user("上轮"), ChatMessage.assistant(null, null, calls),
                ChatMessage.tool("a", "已读"), ChatMessage.user("本轮"),
                ChatMessage.assistant(null, null, calls), ChatMessage.tool("other", "错误"));
        assertThat(ChatMessage.completedToolPrefix(messages)).isEmpty();
    }
}
