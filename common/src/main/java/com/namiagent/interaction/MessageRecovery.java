package com.namiagent.interaction;

import com.namiagent.common.ChatMessage;
import java.util.List;
import java.util.function.Supplier;

/** 网页主循环失败后恢复可继续追问的历史。成功后的保存单独执行，保存失败不回滚回答。 */
public final class MessageRecovery {
    private MessageRecovery() {}

    public static String run(List<ChatMessage> messages, Supplier<String> turn, Runnable restoreUsage) {
        // 摘要会重排历史，不能只记长度。保留原消息对象，面板按对象身份关联工具结果。
        List<ChatMessage> before = List.copyOf(messages);
        try {
            return turn.get();
        } catch (RuntimeException failure) {
            List<ChatMessage> completed = ChatMessage.completedToolPrefix(messages);
            messages.clear();
            if (completed.isEmpty()) {
                messages.addAll(before);
                restoreUsage.run();
            } else {
                // 已完成的工具可能有副作用，保留整组结果和对应的用量。
                messages.addAll(completed);
            }
            throw failure;
        }
    }
}
