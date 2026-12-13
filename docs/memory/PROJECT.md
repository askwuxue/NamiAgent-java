# 项目记忆：NamiAgent-java

这份文件只描述项目**当前**已建成的真实状态（保持轻量，每次会话必读）。历史在 [CHANGELOG.md](CHANGELOG.md)，更新纪律在 [AGENTS.md](../../AGENTS.md)，使用者与 Java 台账在 `/Users/wuxue/project/dev-memory/USER.md`。

> **架构与迁移蓝图位置（按需加载）**：完整的 Java 重写架构契约与 13 个模块逐课规格已落档至 [`.agents/skills/nami-migration/`](../../.agents/skills/nami-migration/SKILL.md)——**仅在执行课程迁移/新建模块任务时按需读取，普通问答与读代码严禁加载**。

- 最后核对：2026-12-13，完成阶段 0（Maven 基建 + `common`）、第 1 课 `l01-minimal-loop` 与第 2 课 `l02-tools` 迁移
- 远程仓库：`origin` 当前为 `https://github.com/askwuxue/NamiAgent-java.git`

## 1. 背景与架构概要

- **是什么**：基于开源 Python 教程与本地 Agent 项目「NamiAgent」（原基线 commit `13cdae0`），用纯 Java 21 标准库 + Jackson 3 逐课快照重写。
- **目录与技术边界**：
  - 原仓库 `lessons/lesson-01..11`、`docs/01..18-*.md`、`web/index.html` 原地保留不删改。
  - 根 `pom.xml`（`com.namiagent:nami-agent-java`）继承 `spring-boot-starter-parent:4.2.0` 仅用于锁定 Jackson 3 与 JUnit 5 / AssertJ 版本，配置阿里云 Maven 镜像；所有子模块运行期零 Spring 容器。

## 2. 当前已建成模块

| 模块 | 对应原课 | 形态与主入口 | 核心内容 | 测试数 |
|---|---|---|---|---|
| `common` | 基础底座 | 共享库（无 `main`） | `Env`（环境变量优先 + 向上查找 `.env`）、`Json`（Jackson 3 单例）、保留 DeepSeek `reasoning_content` 且省略 `null` 字段的消息/请求模型、`LlmClient` 接口与基于 JDK `HttpClient` 的 `OpenAiCompatibleClient` | 4 |
| `l01-minimal-loop` | `lessons/lesson-01` | 命令行：`com.namiagent.lesson01.MinimalAgent` | 单文件最小 Agent 循环（`MAX_STEPS=20`）：`read_file`、`write_file`、`run_shell`（执行前终端 `y/n` 确认、60s 超时、临时文件重定向防管道死锁、保留末尾 4000 字）+ 工具报错转文本回传自愈 | 2 |
| `l02-tools` | `lessons/lesson-02` | 命令行 REPL：`com.namiagent.lesson02.Agent` | `ToolRegistry` 工具注册表（`LinkedHashMap` 保序、统一执行器永不抛异常、输出超 8000 字符截断）+ `BuiltinTools.registerAll` 显式注册 5 个工具（新增 `list_dir`、`fetch_url`；`run_shell` 30s 超时并强杀整个进程树）+ 多轮对话 REPL（各轮共用同一份 `messages`） | 5 |

### 常用运行与验证命令

- 全量编译与单测（零 API 费用）：`./mvnw verify`（当前共 11 个测试全绿）
- 运行第 1 课（需在环境变量或仓库根目录 `.env` 配置 `API_KEY`）：
  `./mvnw -pl l01-minimal-loop -am compile exec:java -Dexec.args="你的任务"`
- 运行第 2 课（同样需要 `API_KEY`；出现 `你> ` 提示符后可多轮对话，输入 `exit` 或 `quit` 退出）：
  `./mvnw -pl l02-tools -am compile exec:java`

## 3. 已知注意事项

- **单模块运行必带 `-am compile`**：子模块依赖 `common`，执行 `exec:java` 时不可省略 `-am compile`。
- **第 1、2 课尚无工作区路径沙箱**：与原版一致，`write_file` / `run_shell` 在第 3 课之前还没有工作区目录边界保护，真机实验请在专门的测试目录或安全任务下运行。
- **第 2 课的 `run_shell` 不再逐条确认**：对齐原版 `lesson-02`，第 1 课那种执行前 `y/n` 的人工确认被去掉了（第 3 课才建立正式的权限系统），模型要执行的命令会直接运行。
- **工作目录就是启动 `./mvnw` 时所在的目录**：`exec:java` 不会切换目录，第 2 课的 `list_dir`（`.`）、相对路径和 `run_shell` 都相对它解析。想在别的目录做实验，就从那个目录启动：
  `cd <实验目录> && <仓库路径>/mvnw -f <仓库路径>/pom.xml -pl l02-tools -am compile exec:java`
  （`Env` 向上查找 `.env` 也是从当前目录开始的，这种启动方式读不到仓库根目录的 `.env`，需改用环境变量提供 `API_KEY`。）
- **隐私与密钥保护**：`.env` 与 `target/` 已由 `.gitignore` 排除；提交前务必扫描暂存区确保无 `sk-` 密钥或私人信息。

## 4. 下一步

- 迁移 **`[L03]` `l03-permissions`**：三关权限与安全边界（动手写代码前按 `LESSON_SPECS.md` 的 `## [L03]` 锚点局部加载该课规格）。
