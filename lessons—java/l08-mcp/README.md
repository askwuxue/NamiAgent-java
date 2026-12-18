# 第 8 课 · 通过 MCP 调用另一个进程的工具

第 7 课的工具都在本进程里执行。这一课启动一个独立的工具服务，通过标准输入和输出交换 JSON 消息。重点看 **Agent 怎样发现工具，又怎样把调用交给服务**。

## 从启动跟到一次调用

1. [AgentRunner.main](src/main/java/com/namiagent/lesson08/AgentRunner.java) 先调用 [McpManager.loadServers](src/main/java/com/namiagent/lesson08/McpManager.java)，从状态目录读取 `mcp.json`。没有配置也能启动，只是没有外部工具。
2. [McpServerConnection](src/main/java/com/namiagent/lesson08/McpServerConnection.java) 启动子进程，`initialize` 完成握手。`McpManager.registerServer` 通过 `listTools` 取得工具名和参数说明。
3. [Session](src/main/java/com/namiagent/lesson08/Session.java) 只看新增的 `McpManager.attach`。它把发现的工具注册成 `mcp__服务名__工具名`。模型请求调用时，`AgentRunner.handleCall` 照常检查权限，获准后才走 `callTool`。本机入口在退出时调用 `closeAll` 关闭连接。

从 `./nami` 进入第 8 课时，课程共用一个 JVM，配置的 MCP 服务仍单独启动。在本课状态目录放置 `mcp.json`，服务以本课练习目录为工作目录。需要额外变量时用服务配置中的 `env` 指定。下面的单课命令会在终端显示接入日志。

## 练习 · 让演示服务统计字符

按[启动说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`。在仓库根目录的 macOS 或 Linux 终端中执行。确保 `java` 命令也指向 JDK 21。

```bash
work=$(mktemp -d)
state=$(mktemp -d)
cp8=$(./mvnw -q -pl :l08-mcp -am compile exec:exec -Dexec.executable=echo -Dexec.args='%classpath')
cat > "$state/mcp.json" <<JSON
{
  "servers": {
    "demo": {
      "command": "java",
      "args": ["-cp", "$cp8", "com.namiagent.lesson08.DemoMcpServer"],
      "safe_tools": ["now"]
    }
  }
}
JSON
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" NAMI_INSPECTOR=false \
  ./mvnw -pl :l08-mcp -am compile exec:java
```

`cp8` 是 Maven 列出的类路径，包含本课、`common` 和 Jackson，子进程据此找到 [DemoMcpServer](src/main/java/com/namiagent/lesson08/DemoMcpServer.java) 及所需代码。配置里的命令会在启动时执行，只使用可信程序，配置文件放在工作区外。

1. 看到 `[MCP] demo：已接入 2 个工具` 后，输入「请调用 mcp__demo__word_count 统计 abc，参数 text 只填 abc」。
2. 只有 `now` 被列入 `safe_tools`。检查 `word_count` 的参数再回复 `y`，在下一次模型请求的工具结果里找 `3 个字符，1 行`。输入 `exit` 退出。

**可跳过** [Scheduler](src/main/java/com/namiagent/lesson08/Scheduler.java) 和 [TelegramBot](src/main/java/com/namiagent/lesson08/TelegramBot.java)。

原课的 [`mcp_client.py`](../../lessons/lesson-08/mcp_client.py) 从独立进程发现工具并注册到本地。

[Python 原课](../../lessons/lesson-08/) · [配套教程](../../docs/08-mcp.md) · [下一课 · 子 Agent](../l09-subagents/README.md)
