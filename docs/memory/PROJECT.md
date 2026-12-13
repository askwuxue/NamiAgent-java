# 项目记忆：NamiAgent-java

这份文件描述项目**当前**的样子。有较大更改时，原地改写受影响的章节，不追加历史。历史在 [CHANGELOG.md](CHANGELOG.md)。
更新纪律写在仓库根目录的 [AGENTS.md](../../AGENTS.md)。关于使用者本人与跨项目共用的 Java 知识台账在 `/Users/wuxue/project/dev-memory/USER.md`（详解在同目录的 `JAVA_DETAILS.md`）。

- 最后核对：2026-12-13，初始化跨项目共享记忆与本项目记忆骨架（尚未开始 Java 代码创建）
- 之后的每次较大更改，见 [CHANGELOG.md](CHANGELOG.md) 最上面一条
- 远程仓库：`origin` 当前为 `https://github.com/askwuxue/NamiAgent-java.git`（注意：在这台机器的网络下 `github.com` 443 端口通常超时，首次推送前建议核实并按需切换为 SSH 地址 `git@github.com:askwuxue/NamiAgent-java.git`）

## 1. 背景

- **是什么**：基于开源 Python 教程与本地可运行 Agent 项目「NamiAgent」（原仓库 `aa1143/NamiAgent`），用 Java 逐步重写与学习。
- **原仓库既有内容**（基线 commit `13cdae0`）：
  - `docs/01-minimal-loop.md` ~ `18-comparison.md`：18 篇中文图文教程（01~11 对应代码课，12~18 为主流 Agent 架构拆解；注意本项目记忆放在 `docs/memory/` 子目录下，与原教程文章互不干扰）。
  - `lessons/lesson-01` ~ `lesson-11`：原版 Python 每课独立快照（从 01 最小 while 循环、02 工具注册表、03 权限分级确认、04 上下文管理与持久化、05 Skills、06 聊天软件接入、07 定时任务与心跳、08 stdio MCP 客户端、09 子 Agent、10 计划模式，到 11 长期记忆）。
  - `web/`：原版 Python 网页端（`app.py`、`demo.py`、`index.html`，默认端口 `8765`），左边展示模型思考与工具调用，右边实时可视化发给模型的完整上下文。
- **学习与协作方式**：与 `/Users/wuxue/project/agent-java` 共用 `/Users/wuxue/project/dev-memory/` 下的使用者记忆与 Java 知识台账（已在 `agent-java` 积累 #1 ~ #37 条 Java 知识，遇到已学概念直接复用对照，只重点精讲新出现的 Java 知识）。

## 2. 架构与目录结构（待首课开工前确认）

当前仓库尚处于 Python 原版基线状态。正式动手写第一课 Java 代码前，需与使用者确认以下架构取舍：

1. **Java 工程组织形式**：
   - 选项 A（对齐原教程快照 & `agent-java` 风格）：根 `pom.xml` Maven 多模块（如 `common` + `lesson-01` ~ `lesson-11` + `web`），每课独立可跑、方便对比相邻两课差异；
   - 选项 B：单一 Java 工程按课演进（用分支/Tag 或分包管理每课增量）。
2. **原仓库 Python 代码的去留**：是保留原 `lessons/` 与 `web/` 作为本地对照参考（Java 模块另起目录或并排放置），还是逐步替换。
3. **网页端（`web/`）实现方式**：复用原版 `web/index.html` 前端页面，仅用 Java（如 Spring Boot 或 JDK 内置 `HttpServer`）重写后端接口对齐协议，还是另有规划。

## 3. 已知问题与注意事项

- **远程地址协议**：当前 `origin` 是 HTTPS URL；本机网络若直连 `github.com:443` 超时，推送前需改为 SSH（`git remote set-url origin git@github.com:askwuxue/NamiAgent-java.git`）。
- **仓库公开性检查**：若 GitHub 上的 `askwuxue/NamiAgent-java` 是从公开仓库 Fork 出来的，默认是 **Public（公开）** 仓库——切勿在仓库文件中写入真实 API Key、私人邮箱或本机敏感信息（通知脚本与个人邮箱统一留在本地 `/Users/wuxue/project/dev-memory/` 中，不进本仓库）。

## 4. 现状与下一步

- **现状**：跨项目记忆架构已就绪，本项目 `AGENTS.md`、`docs/memory/PROJECT.md`、`docs/memory/CHANGELOG.md` 已初始化。
- **下一步**：与使用者确认第 2 节的 Java 工程组织取舍后，从 `lesson-01`（最小 Agent Loop：三个工具 + 一个 `while` 循环）开始推进。
