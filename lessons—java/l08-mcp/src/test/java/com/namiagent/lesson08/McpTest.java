package com.namiagent.lesson08;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.namiagent.common.CourseRuntime;
import com.namiagent.common.Json;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

/**
 * 第 8 课 MCP 客户端的单元测试：6 个用例 1:1 移植自 lessons/lesson-08/tests/test_mcp.py。
 *
 * <p>全部走真实子进程：用本 JVM 的 java 命令拉起 {@link DemoMcpServer}（classpath 指向
 * 本模块与 common 的 classes 目录），从握手到工具调用完整过一遍 stdio JSON-RPC，零 mock。
 */
class McpTest {

    @TempDir
    Path tempDir;      // mcp.json 配置所在目录

    @TempDir
    Path workspace;    // PermissionManager 的工作区

    @AfterEach
    void cleanup() {
        McpManager.closeAll();
        // 原版的 TOOLS / TOOL_RISK 是进程级全局表，测试之间的痕迹要擦掉
        PermissionManager.TOOL_RISK.keySet().removeIf(k -> k.startsWith("mcp__"));
    }

    // ---------- 测试基座：拉起真实的 DemoMcpServer 子进程 ----------

    private static String javaBin() {
        String exe = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                ? "java.exe"
                : "java";
        return Path.of(System.getProperty("java.home"), "bin", exe).toString();
    }

    /** classpath = DemoMcpServer 与 Json 所在的 classes 目录 + Jackson 的三个 jar（在 surefire / IDE / exec 里都成立）。 */
    private static String demoClasspath() {
        return classpathOf(
                DemoMcpServer.class,
                Json.class,
                tools.jackson.databind.JsonNode.class,              // jackson-databind
                tools.jackson.core.json.JsonFactory.class,          // jackson-core
                com.fasterxml.jackson.annotation.JsonProperty.class); // jackson-annotations
    }

    /** 每个类给出它所在的 classes 目录或 jar，去重后拼接成 classpath。 */
    private static String classpathOf(Class<?>... classes) {
        StringBuilder cp = new StringBuilder();
        for (Class<?> c : classes) {
            try {
                String dir = Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
                if (cp.indexOf(dir) < 0) {
                    if (cp.length() > 0) {
                        cp.append(java.io.File.pathSeparatorChar);
                    }
                    cp.append(dir);
                }
            } catch (Exception e) {
                throw new IllegalStateException("定位 classes 目录失败: " + c, e);
            }
        }
        return cp.toString();
    }

    private static McpServerConnection startDemo(String name) throws IOException {
        return new McpServerConnection(name, javaBin(),
                List.of("-cp", demoClasspath(), DemoMcpServer.class.getName()),
                null);
    }

    private static ObjectNode args(String json) {
        return Json.parseObject(json);
    }

    // ---------- 用例 ----------

    @Test
    void failedHandshakeClosesTheProcessBeforeTheCourseEnds() throws Exception {
        // 读取启动信息后故意返回错误报文，等客户端关闭 stdin 才退出。
        String script = """
                pwd -P > started
                echo "$TOOL_SETTING" >> started
                echo $$ >> started
                read -r request
                echo invalid
                while read -r line; do :; done
                """;
        var server = Map.of("command", "/bin/sh", "args", List.of("-c", script),
                "env", Map.of("TOOL_SETTING", "configured"));
        var config = Files.writeString(tempDir.resolve("mcp.json"),
                Json.stringify(Map.of("servers", Map.of("test", server))));
        try (var runtime = new CourseRuntime(8, workspace, tempDir, Map.of(), () -> {})) {
            var messages = new ArrayList<String>();
            runtime.call(() -> {
                McpManager.loadServers(config, messages::add);
                return null;
            });
            assertThat(messages).singleElement().asString().contains("启动失败");
            var lines = Files.readAllLines(workspace.resolve("started"));
            assertThat(lines.subList(0, 2)).containsExactly(workspace.toRealPath().toString(), "configured");
            assertThat(ProcessHandle.of(Long.parseLong(lines.get(2))).filter(ProcessHandle::isAlive)).isEmpty();
        }
    }

    @Test
    void handshakeAndList() throws IOException {
        McpServerConnection server = startDemo("demo");
        try {
            ObjectNode info = server.initialize();
            assertThat(info.path("serverInfo").path("name").asString()).isEqualTo("demo");
            List<String> names = server.listTools().stream()
                    .map(t -> t.path("name").asString())
                    .toList();
            assertThat(names).containsExactly("now", "word_count");
        } finally {
            server.close();
        }
    }

    @Test
    void callTool() throws IOException {
        McpServerConnection server = startDemo("demo");
        try {
            server.initialize();
            assertThat(server.callTool("word_count", args("{\"text\":\"你好\\n世界\"}")))
                    .isEqualTo("5 个字符，2 行");
            assertThat(server.callTool("nope", args("{}")))
                    .startsWith("Error:");      // isError 变成 Error 前缀
        } finally {
            server.close();
        }
    }

    @Test
    void unknownMethodRaises() throws IOException {
        McpServerConnection server = startDemo("demo");
        try {
            server.initialize();
            assertThatThrownBy(() -> server.request("resources/list", null))
                    .isInstanceOf(McpException.class)
                    .hasMessageContaining("resources/list");
        } finally {
            server.close();
        }
    }

    @Test
    void registerAndExecuteThroughRegistry() throws IOException {
        McpServerConnection server = startDemo("demo");
        try {
            server.initialize();
            McpManager.registerServer(server, Set.of("now"));
            ToolRegistry registry = new ToolRegistry();
            McpManager.attach(registry);
            assertThat(registry.getToolNames()).contains("mcp__demo__word_count", "mcp__demo__now");
            // 通过第 2 课的统一执行器调用，和本地工具没有区别
            assertThat(registry.execute("mcp__demo__word_count", args("{\"text\":\"abc\"}")))
                    .isEqualTo("3 个字符，1 行");
            PermissionManager pm = new PermissionManager(workspace,
                    (n, a) -> new PermissionManager.AskReply("n", ""));
            assertThat(pm.check("mcp__demo__now", args("{}")).allowed()).isTrue();       // 配置里点名的只读工具
            assertThat(pm.check("mcp__demo__word_count", args("{}")).allowed()).isFalse(); // 其他默认要确认
        } finally {
            server.close();
        }
    }

    @Test
    void loadServersFromConfig() throws IOException {
        ObjectNode config = Json.mapper().createObjectNode();
        ObjectNode servers = config.putObject("servers");
        ObjectNode demo2 = servers.putObject("demo2");
        demo2.put("command", javaBin());
        demo2.putArray("args")
                .add("-cp")
                .add(demoClasspath())
                .add(DemoMcpServer.class.getName());
        servers.putObject("broken").put("command", "/没有这个程序");
        Path cfg = tempDir.resolve("mcp.json");
        Files.writeString(cfg, Json.stringify(config));

        List<String> logs = new ArrayList<>();
        McpManager.loadServers(cfg, logs::add);
        try {
            ToolRegistry registry = new ToolRegistry();
            McpManager.attach(registry);
            assertThat(registry.getToolNames()).contains("mcp__demo2__now");
            assertThat(logs).anyMatch(x -> x.contains("broken 启动失败"));   // 坏的不影响好的
        } finally {
            McpManager.closeAll();
        }
    }

    @Test
    void configLivesOutsideWorkspace() {
        // 配置在状态目录（工作区外）：Agent 的文件工具碰不到它，改不了自己的 MCP 配置
        assertThat(McpManager.configFile().startsWith(workspace)).isFalse();
    }
}
