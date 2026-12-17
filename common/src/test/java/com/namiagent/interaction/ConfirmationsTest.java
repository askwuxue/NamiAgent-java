package com.namiagent.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class ConfirmationsTest {
    private record Reply(String answer, String note) {}

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);

    @Test
    void questionsAndDecisionsShareOneReader() throws IOException {
        var in = new BufferedReader(new StringReader("操作1\nx\na\n N \n 只读 \n操作2\nA\nquit\n"));
        var replies = new ArrayList<Reply>();
        Terminal.loop(in, out, q -> replies.add(Confirmations.terminal(in, out, true,
                q, () -> "操作预览", q.equals("操作2"), Reply::new)));
        assertThat(replies).containsExactly(new Reply("n", "只读"), new Reply("a", ""));
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .contains("操作预览", "拒绝原因").containsOnlyOnce("[a]本次会话一直允许");
    }

    @Test
    void nonInteractiveReaderIsUntouchedAndPreviewIsNotNeeded() throws IOException {
        var in = new BufferedReader(new StringReader("y"));
        var reply = Confirmations.terminal(in, out, false, "工具",
                () -> { throw new AssertionError(); }, true, Reply::new);
        assertThat(reply).isEqualTo(new Reply("n", "当前是非交互环境，无法确认"));
        assertThat(in.readLine()).isEqualTo("y");
        assertThat(bytes.size()).isZero();
    }

    @Test
    void eofDeniesAndDoesNotInventARefusalReasonAfterExplicitNo() {
        var in = new BufferedReader(new StringReader("Y\nn\n"));
        assertThat(ask(in)).isEqualTo(new Reply("y", ""));
        assertThat(ask(in)).isEqualTo(new Reply("n", ""));
        assertThat(ask(in)).isEqualTo(new Reply("n", "没有读到确认输入，默认拒绝"));
    }

    private Reply ask(BufferedReader in) {
        return Confirmations.terminal(in, out, true, "工具", () -> "预览", false, Reply::new);
    }
}
