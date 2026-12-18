package com.namiagent.common;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 文件、进程和诊断使用课程自己的运行环境。独立启动时沿用原工作目录和环境变量。
 * 在线程池中调用工具时，提交任务前用 {@link CourseRuntime#wrap} 传递所属实例。
 */
public final class CourseTools implements AutoCloseable {
    private static final Set<String> INHERITED = Set.of(
            "PATH", "HOME", "USER", "LANG", "LC_ALL", "LC_CTYPE", "TMPDIR", "TZ", "JAVA_HOME");

    private final Set<Process> active = ConcurrentHashMap.newKeySet();
    private final Set<ProcessHandle> descendants = ConcurrentHashMap.newKeySet();
    private boolean closed;

    /** 用于还没有工作区限制的前两课。绝对路径保持原样。 */
    public static Path resolve(String path) {
        var runtime = CourseRuntime.current();
        return runtime == null ? Path.of(path) : runtime.workspace().resolve(path);
    }

    /** 技能和 MCP 的加载诊断可能包含本地路径或配置，仅在独立运行时输出。 */
    public static void log(String message) {
        if (CourseRuntime.current() == null) System.out.println(message);
    }

    public static Process start(ProcessBuilder builder) throws IOException {
        return start(builder, null);
    }

    /** 保留课程指定的重定向。MCP 配置显式提供的变量在筛选继承环境之后叠加。 */
    public static Process start(ProcessBuilder builder, Map<String, String> extra) throws IOException {
        var runtime = CourseRuntime.current();
        if (runtime != null) {
            builder.directory(runtime.workspace().toFile());
            builder.environment().keySet().retainAll(INHERITED);
        }
        if (extra != null) builder.environment().putAll(extra);
        return runtime == null ? builder.start() : runtime.tools().launch(builder);
    }

    // 启动与登记不可被 close 插入，握手尚未完成的外部工具也归这个实例回收。
    private synchronized Process launch(ProcessBuilder builder) throws IOException {
        if (closed) throw new IOException("课程已经关闭");
        Process process = builder.start();
        active.add(process);
        process.onExit().thenRun(() -> active.remove(process));
        return process;
    }

    /** MCP 收到 EOF 后可能先于子进程退出。先记下本次启动的后代，避免父进程退出后找不到它们。 */
    public static void closeInput(Process process, Closeable input) throws IOException {
        CourseRuntime owner = CourseRuntime.current();
        if (owner != null) owner.tools().trackDescendants(process);
        input.close();
    }

    private synchronized void trackDescendants(Process process) {
        if (closed || !active.contains(process)) return;
        var children = process.descendants().toList();
        if (children.isEmpty()) return;
        descendants.addAll(children);
        process.onExit().thenRun(() -> {
            children.forEach(ProcessHandle::destroyForcibly);
            descendants.removeAll(children);
        });
    }

    public static void terminate(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        var pending = Set.copyOf(active);
        pending.forEach(CourseTools::terminate);
        descendants.forEach(ProcessHandle::destroyForcibly);
        descendants.clear();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        try {
            for (Process process : pending) {
                process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            active.clear();
        }
    }
}
