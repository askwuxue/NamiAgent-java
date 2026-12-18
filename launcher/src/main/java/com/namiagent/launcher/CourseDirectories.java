package com.namiagent.launcher;

import com.namiagent.common.Env;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** 两个根分别上锁。只要有一个根已在使用，就不能启动第二份写入者。 */
final class CourseDirectories implements AutoCloseable {
    private final Path work;
    private final Path state;
    private final List<FileChannel> locks = new ArrayList<>();

    static CourseDirectories open() throws IOException {
        return new CourseDirectories(root("NAMI_WORKSPACE"), root("NAMI_STATE_DIR"));
    }

    static Path root(String variable) {
        String home = System.getProperty("user.home");
        String value = Env.getOrDefault(variable, "~/.nami-agent");
        if (value.equals("~") || value.startsWith("~/")) value = home + value.substring(1);
        return Path.of(value).toAbsolutePath().normalize();
    }

    CourseDirectories(Path workspace, Path stateDir) throws IOException {
        try {
            work = lock(workspace, "work");
            state = lock(stateDir, "state");
            if (work.startsWith(state) || state.startsWith(work)) throw new IOException("目录重叠");
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    private Path lock(Path root, String name) throws IOException {
        Path base = Files.createDirectories(root).toRealPath();
        Path path = child(child(base, "launcher"), name);
        FileChannel file = FileChannel.open(path.resolve(".lock"), WRITE, CREATE, NOFOLLOW_LINKS);
        locks.add(file);
        try {
            if (file.tryLock() == null) throw new IOException("目录已被占用");
        } catch (OverlappingFileLockException conflict) {
            throw new IOException("目录已被占用", conflict);
        }
        return path;
    }

    private static Path child(Path parent, String name) throws IOException {
        Path path = parent.resolve(name);
        if (Files.isSymbolicLink(path) || !parent.toRealPath().equals(parent)) throw new IOException("目录别名");
        Files.createDirectories(path);
        if (!path.toRealPath().equals(path)) throw new IOException("目录别名");
        return path;
    }

    Path workspace(Course course) {
        return work.resolve(String.format(Locale.ROOT, "lesson-%02d", course.number()));
    }

    record Paths(Path work, Path state) {}

    Paths prepare(Course course) throws IOException {
        String name = workspace(course).getFileName().toString();
        Path practice = child(work, name);
        Path storage = child(state, name);
        // 初始化会自动读取这些路径。拒绝状态文件或技能软链接，避免加载另一课的配置。
        checkLinks(storage);
        if (course.number() >= 5) {
            if (Files.isSymbolicLink(practice.resolve("AGENTS.md"))) throw new IOException("项目说明别名");
            checkLinks(practice.resolve("skills"));
        }
        return new Paths(practice, storage);
    }

    private static void checkLinks(Path path) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return;
        try (var files = Files.walk(path, 2)) {
            if (files.anyMatch(Files::isSymbolicLink)) throw new IOException("不允许链接到其他目录");
        }
    }

    @Override public void close() {
        for (var file : locks) {
            try { file.close(); } catch (IOException ignored) { /* 进程退出时系统会释放文件锁。 */ }
        }
        locks.clear();
    }
}
