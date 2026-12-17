package com.namiagent.interaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TerminalTest {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(new BufferedOutputStream(bytes), false, StandardCharsets.UTF_8);

    @Test
    void flushesEachPromptSkipsBlankAndLeavesInputOpen() throws IOException {
        for (String exit : List.of("quit", "exit")) {
            bytes.reset();
            var in = new BufferedReader(new StringReader("\n  问题  \n " + exit + " \n剩余"));
            List<String> questions = new ArrayList<>();
            Terminal.loop(in, out, q -> {
                assertThat(bytes.toString(StandardCharsets.UTF_8)).isEqualTo("你> 你> ");
                questions.add(q);
            });
            assertThat(questions).containsExactly("问题");
            assertThat(in.readLine()).isEqualTo("剩余");
        }
    }

    @Test
    void eofEndsWithNewline() throws IOException {
        Terminal.loop(new BufferedReader(new StringReader("")), out, q -> { throw new AssertionError(q); });
        out.flush();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEqualTo("你> " + System.lineSeparator());
    }

    @Test
    void callbackFailurePropagatesWithoutReadingAgain() throws IOException {
        var in = new BufferedReader(new StringReader("第一轮\n第二轮"));
        var failure = new IOException("保存失败");
        assertThatThrownBy(() -> Terminal.loop(in, out, q -> { throw failure; })).isSameAs(failure);
        assertThat(in.readLine()).isEqualTo("第二轮");
    }

    @Test
    void interruptionStopsBeforeNextPromptAndKeepsFlag() throws IOException {
        var in = new BufferedReader(new StringReader("第一轮\n第二轮"));
        try {
            Terminal.loop(in, out, q -> Thread.currentThread().interrupt());
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(in.readLine()).isEqualTo("第二轮");
        } finally {
            Thread.interrupted();
        }
    }
}
