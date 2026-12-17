package com.namiagent.interaction;

import com.namiagent.inspector.BrowserInput;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/** 只传递选择和理由。预览、能否记住以及最终授权均由各课决定。 */
public final class Confirmations {
    private Confirmations() {}

    public static <R> R browser(BrowserInput input, String name, String preview, boolean rememberable,
                                BiFunction<String, String, R> reply) {
        BrowserInput.Reply result = input.ask(name, preview, rememberable);
        return reply.apply(result.answer(), result.note());
    }

    public static <R> R terminal(BufferedReader in, PrintStream out, boolean interactive, String name,
                                 Supplier<String> preview, boolean rememberable,
                                 BiFunction<String, String, R> reply) {
        if (!interactive) return reply.apply("n", "当前是非交互环境，无法确认");

        out.println("\n⚠️  Agent 想执行：" + name);
        out.println(preview.get());
        String options = "[y]允许 / [n]拒绝" + (rememberable ? " / [a]本次会话一直允许" : "");
        while (true) {
            String line = readAnswer(in, out, options + " > ");
            if (line == null) return reply.apply("n", "没有读到确认输入，默认拒绝");
            String answer = line.toLowerCase(Locale.ROOT);
            if (answer.equals("y") || (rememberable && answer.equals("a"))) {
                return reply.apply(answer, "");
            }
            if (answer.equals("n")) {
                String note = readAnswer(in, out, "拒绝原因（可选，回车跳过）> ");
                return reply.apply("n", note == null ? "" : note);
            }
        }
    }

    private static String readAnswer(BufferedReader in, PrintStream out, String prompt) {
        out.print(prompt);
        out.flush();
        try {
            String line = in.readLine();
            return line == null ? null : line.strip();
        } catch (IOException e) {
            return null;
        }
    }
}
