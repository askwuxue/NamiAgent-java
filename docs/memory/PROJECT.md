# 项目记忆：NamiAgent-java

这份文件只描述项目**当前**已建成的真实状态（保持轻量，每次会话必读）。历史在 [CHANGELOG.md](CHANGELOG.md)，更新纪律在 [AGENTS.md](../../AGENTS.md)，使用者与 Java 台账在 `/Users/wuxue/project/dev-memory/USER.md`。

> **架构与迁移蓝图位置（按需加载）**：完整的 Java 重写架构契约与 13 个模块逐课规格已落档至 [`.agents/skills/nami-migration/`](../../.agents/skills/nami-migration/SKILL.md)——**仅在执行课程迁移/新建模块任务时按需读取，普通问答与读代码严禁加载**。

- 最后核对：2026-12-13，跨项目共享记忆与按需加载的 Java 迁移架构方案落档完成（尚未创建 Java 模块）
- 远程仓库：`origin` 当前为 `https://github.com/askwuxue/NamiAgent-java.git`（本机网络直连 `github.com:443` 通常超时，首次推送前建议核实并改为 SSH 地址 `git@github.com:askwuxue/NamiAgent-java.git`）

## 1. 背景与已定架构方向

- **是什么**：基于开源 Python 教程与本地可运行 Agent 项目「NamiAgent」（原基线 commit `13cdae0`），用 Java 21 逐课重写与学习。
- **已敲定的架构概要**（详见迁移技能文档，此处仅作现状锚点）：
  - **目录共存**：原仓库 `lessons/lesson-01..11`、`docs/01..18-*.md`、`web/index.html` 原样保留不删改。
  - **模块形态**：根 `pom.xml` Maven 多模块快照（极薄 `common` + `l01-minimal-loop` ~ `l11-memory` 每课独立快照 + `nami-web` 直接托管 `web/index.html`）。
  - **极简技术栈**：纯 JDK 21 标准库（`HttpClient`、`HttpServer`、虚拟线程、`ProcessBuilder`）+ Jackson 3（`tools.jackson.*`），运行期零 Spring 容器、第 8 课零 MCP SDK。

## 2. 当前已建成 Java 模块

暂无（当前处于 Python 原版基线状态，待启动 `[STAGE-0]`）。

## 3. 已知注意事项

- **远程地址协议**：推送前检查 `git remote -v`，HTTPS 443 不通时切 SSH。
- **公开仓库隐私保护**：若远端 `askwuxue/NamiAgent-java` 为公开 Fork 仓库，严禁在仓库文件或提交中写入真实 API Key、私人邮箱或敏感路径（通知脚本与个人记忆均已隔离在本地 `/Users/wuxue/project/dev-memory/`）。

## 4. 下一步

- 执行迁移方案中的 **`[STAGE-0]`（根 `pom.xml`、`mvnw` 与 `common` 薄基础层）**，随后从 **`[L01]`（`l01-minimal-loop`）** 开始逐课推进。
