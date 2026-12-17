package com.namiagent.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatMessagePairingTest {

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
