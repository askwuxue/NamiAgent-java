package com.namiagent.lesson08;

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
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 4 课内置的 5 个工具（对应 lessons/lesson-04/tools.py，与第 3 课完全相同）：
 * 第 2 课的注册表 + 第 3 课加固——文件工具只认工作区，shell 固定在工作区执行并限时；第 4 课原样沿用。
 *
 * 文件工具里都调了一次 resolveInWorkspace：这是双保险，即使绕过了权限检查，这里还会拦。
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

    /** 工作区取环境变量 NAMI_WORKSPACE，没有就用启动目录。 */
    public static void registerAll(ToolRegistry registry) {
        registerAll(registry, PermissionManager.workspaceFromEnv());
    }

    public static void registerAll(ToolRegistry registry, Path workspace) {
        registry.register(
                "list_dir",
                "列出工作区内某个目录下的文件和子目录。",
                ToolRegistry.stringParams("path", "目录路径，工作区根目录写 ."),
                args -> listDir(workspace, args));

        registry.register(
                "read_file",
                "读取一个文本文件的内容。",
                ToolRegistry.stringParams("path", "文件路径"),
                args -> readFile(workspace, args));

        registry.register(
                "write_file",
                "把内容写入文件，已存在则覆盖。",
                ToolRegistry.stringParams("path", "文件路径", "content", "完整内容"),
                args -> writeFile(workspace, args));

        registry.register(
                "run_shell",
                "在工作区执行一条 shell 命令。",
                ToolRegistry.stringParams("command", "要执行的命令"),
                args -> runShell(workspace, args, SHELL_TIMEOUT_SECONDS));

        registry.register(
                "fetch_url",
                "抓取网页文本，url 以 http/https 开头。",
                ToolRegistry.stringParams("url", "完整的 URL"),
                args -> fetchUrl(args, Duration.ofSeconds(FETCH_TIMEOUT_SECONDS)));
    }

    static String listDir(Path workspace, ObjectNode args) throws IOException {
        String path = optionalString(args, "path", ".");
        Optional<Path> dir = PermissionManager.resolveInWorkspace(workspace, path);
        if (dir.isEmpty()) {
            return "[错误] 路径在工作区之外";
        }
        try (Stream<Path> stream = Files.list(dir.get())) {
            List<String> entries = stream
                    .map(p -> p.getFileName().toString() + (Files.isDirectory(p) ? "/" : ""))
                    .sorted()
                    .toList();
            return entries.isEmpty() ? "(空目录)" : String.join("\n", entries);
        }
    }

    static String readFile(Path workspace, ObjectNode args) throws IOException {
        String path = requireString(args, "path");
        Optional<Path> file = PermissionManager.resolveInWorkspace(workspace, path);
        if (file.isEmpty()) {
            return "[错误] 路径在工作区之外";
        }
        return Files.readString(file.get(), StandardCharsets.UTF_8);
    }

    static String writeFile(Path workspace, ObjectNode args) throws IOException {
        String path = requireString(args, "path");
        String content = requireString(args, "content");
        Optional<Path> resolved = PermissionManager.resolveInWorkspace(workspace, path);
        if (resolved.isEmpty()) {
            return "[错误] 路径在工作区之外";
        }

        Path target = resolved.get();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(target, content, StandardCharsets.UTF_8);
        return "已写入 " + PermissionManager.realPath(workspace).relativize(target)
                + "（" + content.length() + " 字符）";
    }

    static String runShell(Path workspace, ObjectNode args, long timeoutSeconds)
            throws IOException, InterruptedException {
        String command = requireString(args, "command");
        Path outFile = Files.createTempFile("nami-l08-out-", ".tmp");
        Path errFile = Files.createTempFile("nami-l08-err-", ".tmp");
        try {
            Process process = new ProcessBuilder("/bin/sh", "-c", command)
                    .directory(PermissionManager.realPath(workspace).toFile())
                    .redirectOutput(outFile.toFile())
                    .redirectError(errFile.toFile())
                    .start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                return "[超时] 命令执行超过 " + timeoutSeconds + " 秒，已终止。";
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
