# NamiAgent-java 全局架构与接口契约

本文档冻结跨所有 Agent 迁移时必须统一遵守的 **Maven 坐标、包名、Jackson 3 规范、`common` 接口签名以及 `nami-web` 协议契约**，防止不同会话或不同 Agent 写出风格冲突、后期无法对接的代码。

---

## 1. Maven 坐标、构建与模块命名表

- **JDK 版本**：Java 21（运行 Maven 前显式确保 `JAVA_HOME=$(/usr/libexec/java_home -v 21)`，统一使用仓库根目录的 `./mvnw`）。
- **根 POM 坐标**：`groupId = com.namiagent`，`artifactId = nami-agent-java`，`version = 0.0.1-SNAPSHOT`，`packaging = pom`。
- **版本管理技巧**：根 `pom.xml` 可参考 `/Users/wuxue/project/agent-java/pom.xml` 继承 `org.springframework.boot:spring-boot-starter-parent:4.2.0`（仅把它当作类似 `pnpm catalog` 的版本锁定器与 `spring-boot-starter-test` 单测依赖源，直接命中本机 `~/.m2` 缓存），并配置阿里云 Maven 镜像（`https://maven.aliyun.com/repository/public`，`id=central`）。**但任何子模块均不得引入 `spring-boot-starter` 或 `spring-boot-starter-web` 运行时依赖！**
- **`.gitignore` 必加项**（阶段 0 补齐）：`target/`、`.idea/`、`*.iml`、`.DS_Store`（保留原仓库已有的 `.env`、`agent-workspace/`、`.nami-agent/`）。
- **Maven 多模块命令铁律**：凡带 `-pl <模块>` 运行 `exec:java` 或单模块构建，**必须同时带 `-am` 和生命周期阶段（如 `compile`）**，否则 Maven 不会先构建 `common`。单测跑指定类时加 `-Dsurefire.failIfNoSpecifiedTests=false`。

### 13 个子模块冻结命名表

表中 11 个课程模块的目录相对于 `lessons—java/`，`common` 与规划中的 `nami-web` 相对于仓库根目录。根 POM 按 `lessons—java/l02-tools` 这样的相对路径聚合课程，各课的 `<parent>` 中使用 `<relativePath>../../pom.xml</relativePath>`。用 `-pl :l02-tools` 可直接按 `artifactId` 选课。

| 阶段 | 目录名 / `artifactId` | Java 根包名 | 对应原版目录 | 模块间依赖 |
|---|---|---|---|---|
| 阶段 0 | `common` | `com.namiagent.common` | 跨课薄管道 | 仅 `jackson-databind` |
| 阶段 1 | `l01-minimal-loop` | `com.namiagent.lesson01` | `lessons/lesson-01` | `common` |
| 阶段 1 | `l02-tools` | `com.namiagent.lesson02` | `lessons/lesson-02` | `common` |
| 阶段 1 | `l03-permissions` | `com.namiagent.lesson03` | `lessons/lesson-03` | `common` |
| 阶段 1 | `l04-context` | `com.namiagent.lesson04` | `lessons/lesson-04` | `common` |
| 阶段 1 | `l05-skills` | `com.namiagent.lesson05` | `lessons/lesson-05` | `common` |
| 阶段 2 | `l06-chat-apps` | `com.namiagent.lesson06` | `lessons/lesson-06` | `common` |
| 阶段 2 | `l07-scheduler-heartbeat` | `com.namiagent.lesson07` | `lessons/lesson-07` | `common` |
| 阶段 3 | `l08-mcp` | `com.namiagent.lesson08` | `lessons/lesson-08` | `common`（**禁引 MCP SDK**） |
| 阶段 3 | `l09-subagents` | `com.namiagent.lesson09` | `lessons/lesson-09` | `common` |
| 阶段 3 | `l10-planning` | `com.namiagent.lesson10` | `lessons/lesson-10` | `common` |
| 阶段 3 | `l11-memory` | `com.namiagent.lesson11` | `lessons/lesson-11` | `common` |
| 阶段 4 | `nami-web` | `com.namiagent.web` | `web/app.py` + `demo.py` | `l11-memory` + `common`（**禁引 Spring Web**） |

---

## 2. Jackson 3 必知避坑速查（防旧训练数据写错编译不过）

`spring-boot-starter-parent:4.2.0` 管理的是 **Jackson 3**（与使用者在 `agent-java` 学过的 API 一致），与旧版 Jackson 2 有以下关键区别：

1. **包名变了**：`ObjectMapper`、`JsonNode`、`ObjectNode`、`ArrayNode`、`JacksonException` 全部在 **`tools.jackson.databind.*` / `tools.jackson.core.*`** 下；只有注解（如 `@JsonProperty`、`@JsonInclude`）仍在 `com.fasterxml.jackson.annotation.*`。所有异常均为非受检异常 `JacksonException`。
2. **节点取值方法变了**：判断并取字符串用 `node.isString()` + `node.asString("")`（注意：`asString()` 遇到 JSON `null` 会返回字符串 `"null"`，务必先判 `isString()` 或用带默认值的 `asString("")`；旧的 `asText()` / `isTextual()` 已弃用）。取整数写成 `node.isNumber() ? node.intValue() : 0`。
3. **遍历对象字段**：用 `objectNode.properties()`（返回 `Set<Map.Entry<String, JsonNode>>`），判断缺失用 `isMissingNode()`。
4. **嵌套构建陷阱**：`root.putObject("function")` 和 `putArray(...)` 返回的是**刚创建的子节点**而不是 `root`！嵌套 JSON 必须逐层赋给局部变量再填字段。
5. **record 驼峰与下划线**：wire 协议是 snake_case（如 `tool_calls`、`tool_call_id`、`reasoning_content`、`prompt_tokens`）时，必须在 record 组件上显式标 `@JsonProperty("...")`。

---

## 3. `common` 模块精确职责与 `reasoning_content` 契约

`common` 必须保持极薄（约 5~6 个类），**严禁把工具注册表、权限、Session 放进 `common`**：

1. **`Env`**：读取配置项。优先级：真实系统环境变量 `System.getenv(key)` > 从当前工作目录向上查找 `.env` 文件。支持 `find(key) -> Optional<String>`、`getOrDefault(key, defaultVal)`、`require(key)`。
   - 环境变量名严格对齐原版 README：`API_KEY`（必填）、`BASE_URL`（默认 `https://api.deepseek.com`）、`MODEL`（默认 `deepseek-flash`）、`NAMI_WORKSPACE`、`NAMI_STATE_DIR`、`TG_BOT_TOKEN`、`TG_ALLOWED_USERS`、`PORT`（默认 `8765`）。
2. **`Json`**：提供全局线程安全的 Jackson 3 `ObjectMapper`（序列化忽略 `null` 字段或通过显式 `ObjectNode` 控制消息载荷，确保不向模型发送多余的空键）。
3. **对话消息与 DeepSeek 思考模式无损契约（重中之重）**：
   - 原版说明：DeepSeek 开启思考模式时，模型返回的 `assistant` 消息除 `content` 和 `tool_calls` 外，还可能包含 `reasoning_content`。**在带工具调用的多步循环里，把 `assistant` 消息追加进 `messages` 发给下一轮 API 时，必须原样保留 `reasoning_content`**（等同于原版 `msg.model_dump(exclude_none=True)`），否则 DeepSeek 思考模型在下一轮会报错或丢失推理链；同时 `nami-web` 也要读取该字段推送到左侧思考面板。
   - 建议数据结构（全部用 `record`）：
     - `ToolCall(String id, String type, FunctionCall function)` + `FunctionCall(String name, String arguments)`（工厂方法默认 `type = "function"`）
     - `ChatMessage(String role, String content, String reasoningContent, List<ToolCall> toolCalls, String toolCallId)`（提供静态工厂 `system(text)`、`user(text)`、`assistant(content, reasoning, toolCalls)`、`tool(toolCallId, content)`；序列化为 API JSON 时严格遵循 `exclude_none` 语义：仅非 `null` 字段才写入 JSON，但当 `role="assistant"` 且既有 `tool_calls` 而 `content` 为空时可按兼容性保留或省略）。
     - `Usage(int promptTokens, int completionTokens)`
     - `ChatRequest(String model, List<ChatMessage> messages, List<ObjectNode> tools)`（注意：第 4 课 `compact` 生成摘要时**不传 `tools`**，`tools` 为 `null` 时请求 JSON 中不包含 `"tools"` 键，`nami-web` 也靠 `request.tools() == null` 区分 `purpose = "summary"` 还是 `"step"`！）。
     - `ChatResponse(ChatMessage message, Usage usage)`
4. **`LlmClient` 接口**：
   ```java
   @FunctionalInterface
   public interface LlmClient {
       ChatResponse create(ChatRequest request);
   }
   ```
   - `OpenAiCompatibleClient`：用 JDK `HttpClient` 同步 POST `{baseUrl}/chat/completions`（自动兼容 `baseUrl` 末尾带不带 `/v1`：注意原版 `OpenAI` Python SDK 对 `https://api.deepseek.com` 会请求 `/chat/completions` 或 `/v1/chat/completions`，DeepSeek 两者皆通，拼接时处理好末尾 `/` 即可），设置合理连接与请求超时（如连接 15s、读取 120s），非 2xx 抛出带状态码和响应体的 `RuntimeException`。

---

## 4. 跨课演进与 `nami-web` 三大无侵入扩展口契约

原版 `web/app.py` 的精髓是：**不改 `lesson-11` 一行课程逻辑，只替换三个扩展点**，并直接把原仓库的 `web/index.html` 跑在 `http://localhost:8765`。为此，`l03` ~ `l11` 在设计时须自然保持以下三个接口干净可注入：

### 扩展口 1：模型客户端（`LlmClient`）
- `Agent` 的 `run(...)` 方法显式接收 `LlmClient client` 参数。
- 测试注入 `FakeLlmClient`；`nami-web --demo` 注入 `DemoLlmClient`（复刻 `web/demo.py` 的 4 步剧本与 `reasoningContent`）；`nami-web` 最外层包裹 `TracingLlmClient` 装饰器，在每次 `create` 前后发出 `llm_request` 和 `llm_response` SSE 事件。

### 扩展口 2：工具执行监听/拦截（`ToolCallHandler` 或 `ToolCallObserver`）
- 从 `l06` 抽出 `Session` 与 `handleCall` 起，提供可插拔的工具调用观察钩子（或允许传入自定义 `ToolExecutor` 包装默认 `handleCall`），使 `nami-web` 能在每次工具调用前后发出 `tool_start` 与 `tool_result`（含 `denied = result.startsWith("[权限拒绝]")`）事件，而无需反射或字节码魔改。

### 扩展口 3：权限确认回调（`AskHandler`）
- 从 `l03` 的 `PermissionManager` 起定义：
  ```java
  public record AskReply(String answer, String note) {} // answer: "y" | "n" | "a"

  @FunctionalInterface
  public interface AskHandler {
      AskReply ask(String toolName, ObjectNode args);
  }
  ```
- 四种运行环境共用同一个 `PermissionManager`：
  1. 终端默认实现：非交互终端（`System.console() == null`）直接返回 `("n", "当前是非交互环境，无法确认")`；交互终端打印 `renderCall` 并读用户输入。
  2. Telegram 实现（`l06`）：发消息到 `chatId` 后限时轮询，非当前确认回复暂存 `pending` 队列。
  3. 定时任务实现（`l07`）：无人值守闭包，仅 `allow` 预授权集合内返回 `("y", "")`，其余返回拒绝。
  4. 网页端实现（`nami-web`）：创建 `CompletableFuture<AskReply>` 存入 `pendingConfirms` Map，推送 `confirm_request` SSE 事件，调用 `future.get(600, TimeUnit.SECONDS)` 挂起当前虚拟线程；收到前端 `POST /api/confirm` 时调用 `future.complete(...)` 唤醒并推送 `confirm_result`。

### `nami-web` 与原版 `web/index.html` 的协议对齐清单（零前端修改）
`nami-web` 必须寻找并直接读取仓库根目录下的 `web/index.html`，监听 `127.0.0.1:8765`（可通过 `--port` 或 `PORT` 覆盖），严格对齐以下 6 个接口与 SSE 字段：
- `GET /` 或 `/index.html` → 返回 `text/html; charset=utf-8`
- `GET /api/state` → `{ model, lesson, workspace, demo, base_url, messages, prompt_tokens, plan, mode, busy }`
- `GET /api/events` → `text/event-stream; charset=utf-8`，连接建立先重放本次启动以来的 `_history` 事件列表，之后实时推送 `data: <json>\n\n`，空闲每 15 秒发 `: ping\n\n` 心跳
- `POST /api/chat` (`{ text }`) → 空消息返 `400`，运行中返 `409`，否则在虚拟线程启动一轮对话（支持 `/plan ` 前缀进入计划模式）并立即返 `{"ok": true}`
- `POST /api/confirm` (`{ confirm_id, answer, note }`) → 校验 `y/n/a`，唤醒对应的 `CompletableFuture`
- `POST /api/reset` → 运行中返 `409`，否则重置会话只留 `system` 消息、清空历史并推 `reset` 事件
- **SSE 事件 `kind` 枚举与字段**：严格对照原仓库 `web/app.py`（`user`、`llm_request`、`llm_response`、`tool_start`、`tool_result`、`confirm_request`、`confirm_result`、`log`、`error`、`done`、`reset`，以及 `session` 和 `depth` 字段）。
