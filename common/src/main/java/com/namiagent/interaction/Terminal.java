package com.namiagent.interaction;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/** 终端只负责读问题。一轮如何处理、显示和保存，由课程决定。 */
public final class Terminal {
    private Terminal() {}

    @FunctionalInterface
    public interface Turn {
        void run(String question) throws IOException;
    }

    /** 每次启动只创建一个读取器，提问与确认共用它。不能关闭调用方的标准输入。 */
    public static BufferedReader stdin() {
        return new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    }

    public static void loop(BufferedReader in, PrintStream out, Turn turn) throws IOException {
        while (!Thread.currentThread().isInterrupted()) {
            out.print("你> ");
            out.flush();
            String line = in.readLine();
            if (line == null) {
                out.println();
                return;
            }
            String question = line.strip();
            if (question.equals("exit") || question.equals("quit")) return;
            if (!question.isEmpty()) turn.run(question);
        }
    }
}
