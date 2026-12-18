package com.namiagent.lesson09;

import static org.assertj.core.api.Assertions.assertThat;

import com.namiagent.common.ChatMessage;
import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.CourseRuntime;
import com.namiagent.common.Json;
import com.namiagent.common.LlmClient;
import com.namiagent.common.ToolCall;
import com.namiagent.common.Usage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 第 9 课子 Agent 的单元测试：6 个用例 1:1 移植自 lessons/lesson-09/tests/test_subagent.py
 * （照剧本演的假模型 + 线程安全的并行假模型 + 虚拟线程并行）。
 */
class SubAgentTest {

    @TempDir
    Path tempDir;      // 工作区

    @TempDir
    Path sessionDir;

    private static final PermissionManager.AskHandler NO =
            (name, args) -> new PermissionManager.AskReply("n", "");

    private static final PermissionManager.AskHandler YES =
            (name, args) -> new PermissionManager.AskReply("y", "");

    @AfterEach
    void resetContext() {
        RunContext.CURRENT.remove();
    }

    private Session session(String name) throws IOException {
        return new Session(name, tempDir, sessionDir, NO, false);
    }

    /** 一台“照剧本演”的假模型：按顺序吐出 script 里的回复，并记录收到的请求。 */
    private static LlmClient scripted(List<ChatMessage> script, List<ChatRequest> captured) {
        Deque<ChatMessage> deque = new ArrayDeque<>(script);
        return req -> {
            captured.add(req);
            return new ChatResponse(deque.removeFirst(), new Usage(120, 30));
        };
    }

    // ---------- 工具清单 ----------

    @Test
    void exploreToolsetIsReadOnly() throws IOException {
        Session main = session("t");
        Set<String> names = SubAgentTools.toolset(main.registry(), "explore");
        assertThat(names).contains("read_file", "list_dir", "load_skill");
        assertThat(names).doesNotContain("write_file", "run_shell", "delegate", "schedule_task");
        Set<String> worker = SubAgentTools.toolset(main.registry(), "worker");
        assertThat(worker).contains("write_file", "run_shell");
        assertThat(worker).doesNotContain("delegate");
    }

    // ---------- 只交回结论，不污染父上下文 ----------

    @Test
    void delegateRequiresNonemptyTaskBeforeStartingChild() throws IOException {
        var tools = session("main").registry();
        for (String json : List.of("{}", "{\"task\":1}", "{\"task\":\"\"}")) {
            assertThat(tools.execute("delegate", Json.parseObject(json)))
                    .isEqualTo("Error: IllegalArgumentException: 缺少字符串参数 'task'");
        }
    }

    @Test
    void delegateReturnsOnlyConclusion() throws IOException {
        Files.writeString(tempDir.resolve("big.txt"), "x".repeat(5000), StandardCharsets.UTF_8);
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient client = scripted(List.of(
                ChatMessage.assistant(null, null, List.of(ToolCall.function("p1", "delegate",
                        "{\"task\":\"读 big.txt，告诉我它有多长\",\"kind\":\"explore\"}"))),
                ChatMessage.assistant(null, null, List.of(ToolCall.function("s1", "read_file",
                        "{\"path\":\"big.txt\"}"))),          // 子 Agent 读文件
                ChatMessage.assistant("big.txt 有 5000 个字符", null, null),   // 子 Agent 的结论
                ChatMessage.assistant("子 Agent 说文件有 5000 个字符", null, null)), captured);   // 主 Agent 的回答

        Session s = session("main");
        String out = AgentRunner.run(s, "big.txt 多长？", client, "fake-model", msg -> {
        }, null);
        assertThat(out).isEqualTo("子 Agent 说文件有 5000 个字符");

        // 主 Agent 的上下文里只有结论，没有 5000 个 x
        List<String> toolMsgs = s.messages().stream()
                .filter(m -> "tool".equals(m.role()))
                .map(ChatMessage::content)
                .toList();
        assertThat(toolMsgs).hasSize(1);
        assertThat(toolMsgs.get(0)).contains("5000 个字符").doesNotContain("xxxx");

        // 子 Agent 只拿到了只读工具，而且有自己的 system prompt
        List<ChatMessage> subRequest = captured.get(1).messages();
        assertThat(subRequest.get(0).content()).startsWith("你是一个子 Agent");
        assertThat(subRequest).hasSize(2);          // system + 任务，没有主对话的历史
    }

    // ---------- 没发给它的工具用不了 ----------

    @Test
    void subCannotUseToolsItWasNotGiven() throws IOException {
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient client = scripted(List.of(
                ChatMessage.assistant(null, null, List.of(ToolCall.function("s1", "write_file",
                        "{\"path\":\"sub-should-not-write.txt\",\"content\":\"x\"}"))),
                ChatMessage.assistant("写不了", null, null)), captured);

        Session helper = session("helper");
        Session sub = new Session("sub", tempDir, sessionDir, YES, false,
                SubAgentTools.toolset(helper.registry(), "explore"), "sub", 1);
        AgentRunner.run(sub, "写个文件", client, "fake-model", msg -> {
        }, null);

        assertThat(sub.messages().get(3).content()).contains("当前不能使用工具 write_file");
        assertThat(tempDir.resolve("sub-should-not-write.txt")).doesNotExist();
    }

    // ---------- 防套娃 ----------

    @Test
    void noNestedDelegation() throws IOException {
        List<ChatRequest> captured = new ArrayList<>();
        LlmClient client = scripted(List.of(ChatMessage.assistant("x", null, null)), captured);
        Session sub = new Session("sub", tempDir, sessionDir, NO, false, null, "sub", 1);
        RunContext.CURRENT.set(new RunContext.Ctx(sub, client, "m", msg -> {
        }));
        try {
            assertThat(SubAgentTools.delegate("再派一个", "explore")).contains("不能再派生");
        } finally {
            RunContext.CURRENT.remove();
        }
    }

    // ---------- 并行派发 ----------

    /** 线程安全的假模型：子 Agent 直接回答自己的任务；主 Agent 第一轮派活，第二轮汇总。 */
    private static final class ParallelClient implements LlmClient {
        private final Object lock = new Object();
        private int mainCalls = 0;
        private final Set<Long> threads = ConcurrentHashMap.newKeySet();

        @Override
        public ChatResponse create(ChatRequest request) {
            List<ChatMessage> messages = request.messages();
            if (messages.get(0).content().startsWith("你是一个子 Agent")) {
                threads.add(Thread.currentThread().threadId());
                try {
                    Thread.sleep(50);   // 模拟网络延迟，否则一个线程可能抢先跑完所有子任务
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new ChatResponse(
                        ChatMessage.assistant("完成：" + messages.get(1).content(), null, null),
                        new Usage(10, 5));
            }
            int n;
            synchronized (lock) {
                mainCalls++;
                n = mainCalls;
            }
            ChatMessage msg = n == 1
                    ? ChatMessage.assistant(null, null, List.of(ToolCall.function("p", "delegate_parallel",
                            "{\"tasks\":[\"查 A\",\"查 B\",\"查 C\"]}")))
                    : ChatMessage.assistant("汇总完毕", null, null);
            return new ChatResponse(msg, new Usage(10, 5));
        }
    }

    @Test
    void parallelExplorers() throws IOException {
        ParallelClient client = new ParallelClient();
        Session s = session("main2");
        assertThat(AgentRunner.run(s, "三件事一起查", client, "fake-model", msg -> {
        }, null)).isEqualTo("汇总完毕");

        assertThat(s.messages().get(3).content())
                .contains("完成：查 A", "完成：查 B", "完成：查 C");
        assertThat(client.threads.size()).isGreaterThanOrEqualTo(2);   // 确实在多个线程里跑
    }

    @Test
    void parallelLimit() throws IOException {
        Session s = session("main3");
        RunContext.CURRENT.set(new RunContext.Ctx(s, null, "m", msg -> {
        }));
        try {
            assertThat(SubAgentTools.delegateParallel(List.of("a", "b", "c", "d"))).startsWith("Error");
        } finally {
            RunContext.CURRENT.remove();
        }
    }

    @Test
    void parallelExplorersUseTheirParentCourseEvenWithAnotherCourseOpen() throws Exception {
        try (var parent = new CourseRuntime(9, tempDir, sessionDir, Map.of(), () -> {});
             var other = new CourseRuntime(9, sessionDir, tempDir, Map.of(), () -> {})) {
            var model = new ParallelClient();
            Path expectedWorkspace = tempDir.toRealPath();
            LlmClient check = request -> {
                assertThat(CourseRuntime.current()).isSameAs(parent);
                var session = RunContext.CURRENT.get().session();
                assertThat(session.perms().workspace()).isEqualTo(expectedWorkspace);
                assertThat(session.sessionDir()).isEqualTo(sessionDir);
                if (session.depth() > 0) {
                    assertThat(session.schemas()).noneMatch(schema ->
                            schema.path("function").path("name").asString().equals("write_file"));
                }
                return model.create(request);
            };
            other.call(() -> {
                Session main = parent.call(() -> session("managed"));
                String answer = parent.call(() ->
                        AgentRunner.run(main, "三件事一起查", check, "fake-model", msg -> {}, null));
                assertThat(answer).isEqualTo("汇总完毕");
                assertThat(main.messages().get(3).content())
                        .contains("完成：查 A", "完成：查 B", "完成：查 C");
                assertThat(CourseRuntime.current()).isSameAs(other);
                return null;
            });
        }
        assertThat(CourseRuntime.current()).isNull();
    }

    @Test
    void browserWorkerUsesParentApprovalButParallelExplorersCannotAskToWrite() throws IOException {
        // B 先给出结论，主会话仍须等到 A 也结束并按提交顺序收到两条结果。
        var readBFinished = new CountDownLatch(1);
        List<String> asked = new ArrayList<>();
        Session parent = new Session("main", tempDir, sessionDir, (name, args) -> {
            asked.add(PermissionManager.renderCall(name, args));
            return new PermissionManager.AskReply("y", "");
        }, true);
        LlmClient client = request -> {
            var messages = request.messages();
            if (RunContext.CURRENT.get().session() == parent) {
                if (messages.size() == 2) {
                    return new ChatResponse(ChatMessage.assistant(null, null, List.of(
                            ToolCall.function("one", "delegate", "{\"kind\":\"worker\",\"task\":\"worker\"}"),
                            ToolCall.function("two", "delegate_parallel", "{\"tasks\":[\"readA\",\"readB\"]}"))), null);
                }
                assertThat(messages.get(3).content()).contains("worker 完毕");
                assertThat(messages.get(4).content()).containsSubsequence("readA 完毕", "readB 完毕");
                return new ChatResponse(ChatMessage.assistant("主任务完成"), null);
            }
            String task = messages.get(1).content();
            if (messages.size() == 2) {
                assertThat(messages).containsExactly(ChatMessage.system(SubAgentTools.SUB_SYSTEM),
                        ChatMessage.user(task));
                return new ChatResponse(ChatMessage.assistant(null, null, List.of(
                        ToolCall.function("same-id", "write_file", "{\"path\":\"" + task + "\",\"content\":\"x\"}"))), null);
            }
            assertThat(messages.getLast().content())
                    .contains(task.equals("worker") ? "已写入" : "当前不能使用工具 write_file");
            if (task.equals("readB")) {
                readBFinished.countDown();
            } else if (task.equals("readA")) {
                try {
                    assertThat(readBFinished.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }
            return new ChatResponse(ChatMessage.assistant(task + " 完毕"), null);
        };
        assertThat(AgentRunner.runBrowserTurn(parent, "派发", client)).isEqualTo("主任务完成");
        assertThat(asked).hasSize(1);
        assertThat(asked.getFirst()).contains("worker");
        assertThat(tempDir.resolve("worker")).exists();
        assertThat(tempDir.resolve("readA")).doesNotExist();
        assertThat(tempDir.resolve("readB")).doesNotExist();
        assertThat(RunContext.CURRENT.get()).isNull();
        assertThat(Context.loadSession(sessionDir, "main").orElseThrow()).isEqualTo(parent.messages());
    }
}
