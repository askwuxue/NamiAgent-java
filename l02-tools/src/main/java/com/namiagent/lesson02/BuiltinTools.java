package com.namiagent.lesson02;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 2 课内置的 5 个工具（对应 lessons/lesson-02/tools.py）。
 *
 * 采用显式注册 BuiltinTools.registerAll(registry, workspace)，不依赖类加载 static 副作用。
 * 注意：与原版第 2 课一致，此处故意暂不设工作区边界限制与人工确认（留作第 3 课权限系统的对照伏笔）。
 */
public final class BuiltinTools {

    public static final int SHELL_TIMEOUT_SECONDS = 30;
    public static final int FETCH_TIMEOUT_SECONDS = 15;
    public static final String USER_AGENT = "nami-agent";

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(FETCH_TIMEOUT_SECONDS))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private BuiltinTools() {
    }

    public static void registerAll(ToolRegistry registry) {
        registerAll(registry, Path.of(System.getProperty("user.dir")));
    }

    public static void registerAll(ToolRegistry registry, Path workspace) {
        Path baseDir = workspace.toAbsolutePath().normalize();

        registry.register(
                "list_dir",
                "列出某个目录下的文件和子目录。",
                ToolRegistry.stringParams("path", "目录路径，当前目录写 ."),
                args -> listDir(baseDir, args));

        registry.register(
                "read_file",
                "读取一个文本文件的内容。",
                ToolRegistry.stringParams("path", "文件路径"),
                args -> readFile(baseDir, args));

        registry.register(
                "write_file",
                "把内容写入文件，已存在则覆盖，目录不存在会自动创建。",
                ToolRegistry.stringParams("path", "文件路径", "content", "要写入的完整内容"),
                args -> writeFile(baseDir, args));

        registry.register(
                "run_shell",
                "在当前目录执行一条 shell 命令，返回退出码、标准输出和错误输出。",
                ToolRegistry.stringParams("command", "要执行的命令"),
                args -> runShell(baseDir, args, SHELL_TIMEOUT_SECONDS));

        registry.register(
                "fetch_url",
                "抓取一个网页或接口的文本内容。url 必须以 http 或 https 开头。",
                ToolRegistry.stringParams("url", "完整的 URL"),
                args -> fetchUrl(args, Duration.ofSeconds(FETCH_TIMEOUT_SECONDS)));
    }

    static String listDir(Path baseDir, ObjectNode args) throws IOException {
        String path = optionalString(args, "path", ".");
        Path dir = baseDir.resolve(path);
        try (Stream<Path> stream = Files.list(dir)) {
            List<String> entries = stream
                    .map(p -> p.getFileName().toString() + (Files.isDirectory(p) ? "/" : ""))
                    .sorted()
                    .toList();
            return entries.isEmpty() ? "(空目录)" : String.join("\n", entries);
        }
    }

    static String readFile(Path baseDir, ObjectNode args) throws IOException {
        String path = requireString(args, "path");
        return Files.readString(baseDir.resolve(path), StandardCharsets.UTF_8);
    }

    static String writeFile(Path baseDir, ObjectNode args) throws IOException {
        String path = requireString(args, "path");
        String content = requireString(args, "content");
        Path target = baseDir.resolve(path).toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(target, content, StandardCharsets.UTF_8);
        return "已写入 " + path + "（" + content.length() + " 字符）";
    }

    static String runShell(Path baseDir, ObjectNode args, long timeoutSeconds)
            throws IOException, InterruptedException, TimeoutException {
        String command = requireString(args, "command");
        Path outFile = Files.createTempFile("nami-l02-out-", ".tmp");
        Path errFile = Files.createTempFile("nami-l02-err-", ".tmp");
        try {
            Process process = new ProcessBuilder("/bin/sh", "-c", command)
                    .directory(baseDir.toFile())
                    .redirectOutput(outFile.toFile())
                    .redirectError(errFile.toFile())
                    .start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new TimeoutException("Command '" + command + "' timed out after " + timeoutSeconds + " seconds");
            }
            String stdout = Files.readString(outFile, StandardCharsets.UTF_8);
            String stderr = Files.readString(errFile, StandardCharsets.UTF_8);
            return "[exit " + process.exitValue() + "]\n" + stdout + stderr;
        } finally {
            Files.deleteIfExists(outFile);
            Files.deleteIfExists(errFile);
        }
    }

    static String fetchUrl(ObjectNode args, Duration timeout) throws IOException, InterruptedException {
        String url = requireString(args, "url");
        URI uri = URI.create(url);
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("url 必须以 http 或 https 开头: " + url);
        }

        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();

        HttpResponse<byte[]> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP Error " + response.statusCode() + ": " + url);
        }
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static String requireString(ObjectNode args, String field) {
        JsonNode node = args.path(field);
        if (!node.isString()) {
            throw new IllegalArgumentException("缺少字符串参数 '" + field + "'");
        }
        return node.asString();
    }

    private static String optionalString(ObjectNode args, String field, String defaultValue) {
        JsonNode node = args.path(field);
        if (node.isMissingNode() || node.isNull()) {
            return defaultValue;
        }
        if (!node.isString()) {
            throw new IllegalArgumentException("参数 '" + field + "' 必须是字符串");
        }
        return node.asString();
    }
}
