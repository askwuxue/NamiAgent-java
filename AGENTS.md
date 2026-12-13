# NamiAgent-java 协作规则

ZCode / Antigravity 在每次会话自动加载本文件。这里只放规则；**本项目专属事实**写在 `docs/memory/` 里，**跨项目共用的个人记忆与 Java 知识台账**统一存放在 `/Users/wuxue/project/dev-memory/`。

## 背景

本项目基于 Python 教程仓库 NamiAgent（`lessons/lesson-01` 至 `lesson-11` + `web/` 可视化网页端），目标是用 Java 完成重写与实践，沿用与 `agent-java` 一致的学习方式，并直接复用已在 `agent-java` 积累的 Java 知识台账。
使用者是前端转后端的全栈工程师：Java 薄弱，熟悉 TypeScript，不熟悉 Python。

## 记忆文件（两层架构）

| 作用域 | 文件 | 加载策略 | 内容 | 什么时候更新 |
|---|---|---|---|---|
| 本项目 | `docs/memory/PROJECT.md` | **每次会话必读** | 项目记忆：背景、架构与目录约定、模块/课程映射、技术要点、已知问题、现状与下一步 | 项目有较大更改时 |
| 本项目 | `docs/memory/CHANGELOG.md` | 会话开始核对最新一条 | 变更记录：每次较大更改一条，最新的在最上面 | 项目有较大更改时 |
| 跨项目共享 | `/Users/wuxue/project/dev-memory/JAVA_LEARNING_RULES.md` | **每次会话必读** | 跨项目通用的 Java 教学纪律、台账维护规则、事实核实、取舍通知与汇报顺序 | 通用学习与协作方式调整时 |
| 跨项目共享 | `/Users/wuxue/project/dev-memory/USER.md` | **每次会话必读** | 使用者记忆：画像、讲解偏好、工作方式、本机环境、**Java 知识速查表**与**待讲清单** | 使用者问了 Java 相关问题，或画像、偏好、环境有新变化时 |
| 跨项目共享 | `/Users/wuxue/project/dev-memory/JAVA_DETAILS.md` | **按需按 `#编号` 局部读写** | Java 知识台账每条概念的完整详解（是什么、TS 对应、`[项目名]` 例子、易错点） | 新增台账条目，或重复提问已有概念需换角度优化时（**禁止会话开始整份全读**） |

## 每次会话开始

1. 先读本项目的 `docs/memory/PROJECT.md`，以及共享库的 `/Users/wuxue/project/dev-memory/JAVA_LEARNING_RULES.md` 和 `/Users/wuxue/project/dev-memory/USER.md`。
2. 把 `git log -1` 的提交标题和 `docs/memory/CHANGELOG.md` 最新一条对照（初始基线阶段除外）。对不上，说明使用者在会话之间自己改过代码或文档：先看 diff 弄清改了什么，保留使用者的实验性改动并补齐记录，再开始做新任务。

## 使用者记忆、事实核实、取舍通知与汇报顺序

全部遵循共享库的 `/Users/wuxue/project/dev-memory/JAVA_LEARNING_RULES.md`，核心要点：

- 回答 Java 问题或做改动后的知识检查前，先查共享 `USER.md` 速查表：
  - 台账已有的概念（如已在 `[agent-java]` 学过的语法/库）：不重复从零科普，一句话点出对应台账 `#编号` 及其在本项目的作用即可；若使用者主动重复提问，或本项目出现了新的典型用法/易错点，再按需更新 `JAVA_DETAILS.md`（标注 `[NamiAgent-java]`）。
  - 台账没有的新概念：按「先整体后细节、从 `main` 顺着调用链讲、用 TypeScript 类比不用 Python 类比」讲解，并同步写入共享 `USER.md` 与 `JAVA_DETAILS.md`（例子标 `[NamiAgent-java]`）。
- 陈述本机工具/网络/环境事实前，必须先跑命令当场核实。
- 多步骤推进中途遇到需要取舍的地方（如模块划分、原 Python 代码保留策略、依赖选型、行为歧义），立即停下等确认，并先调用 `/Users/wuxue/project/dev-memory/scripts/notify-mail.sh` 发送主题以 `【NamiAgent-java】需要你确认` 开头的通知邮件。
- 涉及新 Java 知识时，汇报按「1. 新的 Java 知识 → 2. 改了什么与验证 → 3. 更新了哪些记忆文件」顺序输出。

## 项目记忆纪律

以下任一情况算本项目的「较大更改」：

- 新增、删除、重命名模块或包
- 改动公共基础组件
- 新增或升级依赖
- 改动 HTTP / WebSocket / SSE 接口、配置项、环境变量、工具协议
- 构建文件变化（如 `pom.xml`、启动脚本等）
- 跨课/跨模块重构

错别字、注释、单个类内部的小修不算。拿不准就记。

命中后，在同一次提交里完成：

1. 更新 `docs/memory/PROJECT.md` 里受影响的部分（原地改写当前状态，不追加历史）。
2. 在 `docs/memory/CHANGELOG.md` 顶部追加一条：日期、类型、提交标题、变更内容、影响范围、验证方式、涉及的 Java 知识（标注共享台账 `#编号`）。
3. 做 Java 知识检查：列出这次改动用到的 Java 概念，逐个对照共享 `USER.md` 速查表；台账里没有的先讲再补入共享台账。
4. 提交前在暂存区检查是否误含真实 API 密钥（如 `sk-`）或私人敏感信息。

只回答 Java 问题、没有本项目代码改动时，共享记忆的修改直接落在 `/Users/wuxue/project/dev-memory` 仓库内，不污染本项目工作区。
