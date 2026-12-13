package com.namiagent.lesson10;

/**
 * 权限检查的结论。allowed 为 false 时 reason 里写清原因，会原样拼进回传给模型的提示。
 */
public record Decision(boolean allowed, String reason) {

    public static Decision allow() {
        return new Decision(true, "");
    }
}
