package com.namiagent.lesson01;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MinimalAgentTest {

    @TempDir
    Path tempDir;

    @Test
    void runsWriteAndApprovedShellLoopAndPreservesReasoningInHistory() throws Exception {
        Path targetFile = tempDir.resolve("hello.txt");
        List<ChatRequest> capturedRequests = new ArrayList<>();

        Deque<ChatMessage> script = new ArrayDeque<>();
        script.add(ChatMessage.assistant(
                null,
                "先写入文件",
                List.of(ToolCall.function(
                        "c1",
                        "write_file",
                        "{\"path\":\"" + targetFile.toString().replace("\\", "\\\\") + "\",\"content\":\"hello nami\"}"))));
        script.add(ChatMessage.assistant(
                null,
                "用 cat 验证内容",
                List.of(ToolCall.function(
                        "c2",
                        "run_shell",
                        "{\"command\":\"cat '" + targetFile + "'\"}"))));
        script.add(ChatMessage.assistant("已完成写入并验证输出：hello nami", "确认无误，可以收尾", null));

        LlmClient fakeClient = req -> {
            capturedRequests.add(req);
            return new ChatResponse(script.removeFirst(), new Usage(100, 20));
        };

        String answer = MinimalAgent.run("创建 hello.txt 并验证", fakeClient, "fake-model", cmd -> true);

        assertThat(answer).contains("已完成写入并验证输出");
        assertThat(Files.readString(targetFile)).isEqualTo("hello nami");
        assertThat(capturedRequests).hasSize(3);

        // 第 3 次发给模型的完整上下文：system + user + assistant(c1,带reasoning) + tool(c1) + assistant(c2) + tool(c2)
        List<ChatMessage> finalContext = capturedRequests.get(2).messages();
        assertThat(finalContext).hasSize(6);
        assertThat(finalContext.get(2).reasoningContent()).isEqualTo("先写入文件");
        assertThat(finalContext.get(3).content()).contains("已写入");
        assertThat(finalContext.get(5).content()).isEqualTo("hello nami");
    }

    @Test
    void shellDenialAndToolErrorsAreFedBackToModelWithoutCrashing() {
        Path missingFile = tempDir.resolve("does-not-exist.txt");
        List<ChatRequest> capturedRequests = new ArrayList<>();

        Deque<ChatMessage> script = new ArrayDeque<>();
        script.add(ChatMessage.assistant(
                null,
                null,
                List.of(
                        ToolCall.function("c1", "read_file", "{\"path\":\"" + missingFile + "\"}"),
                        ToolCall.function("c2", "run_shell", "{\"command\":\"echo hi\"}"))));
        script.add(ChatMessage.assistant("收到错误与拒绝，停止操作。"));

        LlmClient fakeClient = req -> {
            capturedRequests.add(req);
            return new ChatResponse(script.removeFirst(), new Usage(80, 15));
        };

        String answer = MinimalAgent.run("尝试读不存在文件并跑命令", fakeClient, "fake-model", cmd -> false);

        assertThat(answer).isEqualTo("收到错误与拒绝，停止操作。");
        List<ChatMessage> secondTurnMsgs = capturedRequests.get(1).messages();
        assertThat(secondTurnMsgs.get(3).content()).startsWith("工具执行出错：");
        assertThat(secondTurnMsgs.get(4).content()).isEqualTo("用户拒绝执行该命令");
    }
}
