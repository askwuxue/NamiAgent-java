package com.namiagent.lesson11;

import com.namiagent.common.LlmClient;
import java.util.function.Consumer;

/**
 * 第 9 课：运行时上下文（对应原版 agent.py 的 contextvars.ContextVar("current_run")）。
 *
 * <p>问题：delegate 工具在工具函数里执行，那里拿不到 run() 的参数，但子 Agent 需要知道
 * 「谁派的我、用哪个客户端、哪个模型」。Python 用 contextvars 把运行时四要素挂在调用链上；
 * Java 的对应物是 {@link ThreadLocal}：{@code AgentRunner.run} 入口绑定，finally 恢复，
 * 同一个线程里执行的任何工具函数都能读到。
 *
 * <p>并行子 Agent 各自在自己的虚拟线程里 run（绑定自己的上下文），互不串线——
 * 普通 ThreadLocal 不传给子线程，这与线程池不传播 ContextVar 的行为一致；
 * 并行派发路径也因此显式传参（parent/client/model/log 作为参数传入 spawn），不依赖上下文。
 */
public final class RunContext {

    /** 一次 run 的四要素：谁在跑（会话）、用哪个客户端、哪个模型、日志往哪打。 */
    public record Ctx(Session session, LlmClient client, String model, Consumer<String> log) {
    }

    /** 每个线程一份的当前运行上下文；没在 Agent 运行时调用工具时为 null。 */
    public static final ThreadLocal<Ctx> CURRENT = new ThreadLocal<>();

    private RunContext() {
    }
}
