package com.namiagent.common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 读取配置项：真实系统环境变量优先，未设置时向上查找项目根目录的 .env 文件。
 * 对应原版 Python 代码里的 os.environ / os.environ.get。
 */
public final class Env {

    // 受管课程只读自己的配置。仅当启动器或独立入口查询时才读取项目 .env。
    private static final class Local {
        static final Map<String, String> CONFIG = loadDotEnv();
    }

    private Env() {
    }

    public static Optional<String> find(String name) {
        CourseRuntime owner = CourseRuntime.current();
        if (owner != null) return Optional.ofNullable(owner.value(name)).filter(v -> !v.isEmpty());
        String sysVal = System.getenv(name);
        if (sysVal != null && !sysVal.isEmpty()) {
            return Optional.of(sysVal);
        }
        return Optional.ofNullable(Local.CONFIG.get(name)).filter(v -> !v.isEmpty());
    }

    public static String getOrDefault(String name, String defaultValue) {
        return find(name).orElse(defaultValue);
    }

    public static String require(String name) {
        return require(name, "缺少必填环境变量 " + name + "（可通过 export " + name + "=... 或在项目根目录 .env 中配置）");
    }

    public static String require(String name, String message) {
        return find(name).orElseThrow(() -> new IllegalStateException(message));
    }

    static Map<String, String> parseDotEnv(String content) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String line : content.split("\\R")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("export ")) {
                trimmed = trimmed.substring("export ".length()).strip();
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = trimmed.substring(0, eq).strip();
            String value = trimmed.substring(eq + 1).strip();
            boolean doubleQuoted = value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"");
            boolean singleQuoted = value.length() >= 2 && value.startsWith("'") && value.endsWith("'");
            if (doubleQuoted || singleQuoted) {
                value = value.substring(1, value.length() - 1);
            }
            result.put(key, value);
        }
        return result;
    }

    private static Map<String, String> loadDotEnv() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (Path dir = current; dir != null; dir = dir.getParent()) {
            Path file = dir.resolve(".env");
            if (Files.isRegularFile(file)) {
                try {
                    return parseDotEnv(Files.readString(file, StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new IllegalStateException("读取 .env 失败: " + file, e);
                }
            }
        }
        return Map.of();
    }
}
