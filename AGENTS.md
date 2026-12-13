# NamiAgent-java 协作规则

各 AI Agent（ZCode / Antigravity / Codex 等）在每次会话自动加载本文件。这里只放规则；**本项目当前事实**写在 `docs/memory/` 里，**跨项目共用的个人记忆与 Java 知识台账**在 `/Users/wuxue/project/dev-memory/`，**课程迁移架构方案**按需存放在 `.agents/skills/nami-migration/`。

## 背景

本项目基于 Python 教程仓库 NamiAgent（`lessons/lesson-01` 至 `lesson-11` + `web/` 网页端），目标是用纯 Java 21 标准库 + Jackson 3 完成逐课快照重写，沿用与 `agent-java` 一致的学习方式，并复用共享的 Java 知识台账。
使用者是前端转后端的全栈工程师：Java 薄弱，熟悉 TypeScript，不熟悉 Python。

## 文件分层与按需加载策略（严防上下文爆炸）

| 作用域 | 文件路径 | 加载策略 | 用途 |
|---|---|---|---|
| 本项目现状 | `docs/memory/PROJECT.md` | **每次会话必读** | 项目**当前**真实状态、已建成模块与注意事项（轻量） |
| 本项目历史 | `docs/memory/CHANGELOG.md` | 会话开始只核对最新一条标题 | 每次较大更改一条，最新在最上面 |
| 跨项目纪律 | `/Users/wuxue/project/dev-memory/JAVA_LEARNING_RULES.md` | **每次会话必读** | 通用 Java 教学纪律、台账维护、核实原则、取舍通知、汇报顺序 |
| 跨项目台账 | `/Users/wuxue/project/dev-memory/USER.md` | **每次会话必读** | 使用者画像、偏好、本机环境、**Java 知识速查表**与待讲清单 |
| 台账详解库 | `/Users/wuxue/project/dev-memory/JAVA_DETAILS.md` | **按需按 `#编号` 局部读写** | 仅新增条目或重复提问需优化原条目时局部读取，**禁整份全读** |
| **课程迁移方案** | `.agents/skills/nami-migration/SKILL.md` 及 `references/` | **仅课程迁移任务按需加载（普通对话严禁读取！）** | 权威架构红线、Maven 坐标/包名、接口契约与逐课迁移规格 |

## 课程迁移方案触发边界（所有 Agent 必须遵守）

- **普通对话严禁加载**：当使用者只是提问 Java 语法、让讲解已有代码、排查局部小错或运行命令时，**严禁读取** `.agents/skills/nami-migration/` 下的任何文件，保持上下文精简。
- **迁移开发强制加载**：只要任务涉及**「搭建 Maven 基建 / 迁移或重写某一课（`common`、`l01`~`l11`）/ 开发 `nami-web` / 执行『完成下一个』『迁移第 X 课』」**，动手写代码前**必须**：
  1. 先激活/读取 `.agents/skills/nami-migration/SKILL.md` 与 `references/ARCHITECTURE.md`，严格遵守既定的多模块命名、零重型框架红线、`common` 薄边界与接口契约，禁止自行另起架构；
  2. 在 `references/LESSON_SPECS.md` 中用 `grep -n "^## \["` 定位当前目标模块锚点（如 `## [STAGE-0]`、`## [L01]`），**仅按行号局部读取当前这一课的规格**，禁止把 13 个模块规格一次性全读进上下文。

## 每次会话开始

1. 只读三份轻量文件：本项目的 `docs/memory/PROJECT.md`，以及共享库的 `/Users/wuxue/project/dev-memory/JAVA_LEARNING_RULES.md` 和 `/Users/wuxue/project/dev-memory/USER.md`。
2. 对照 `git log -1` 提交标题与 `docs/memory/CHANGELOG.md` 最新一条（初始未提交阶段除外）：若对不上，说明使用者在会话间改过代码，先看 diff 保留其实验改动并补记录，再做新任务。

## 使用者记忆、事实核实、取舍通知与汇报顺序

全部遵循 `/Users/wuxue/project/dev-memory/JAVA_LEARNING_RULES.md`：

- 讲 Java 或做改动后知识检查前先查共享 `USER.md` 速查表：已有概念不重复从头科普；新概念按「先整体后细节、从 `main` 顺着调用链讲、用 TypeScript 类比不用 Python 类比」讲解，并同步更新共享 `USER.md` 与 `JAVA_DETAILS.md`（例子标 `[NamiAgent-java]`）。
- 陈述本机工具/网络事实前先跑命令核实；多步任务遇取舍分歧立即停下，先调 `/Users/wuxue/project/dev-memory/scripts/notify-mail.sh` 发 `【NamiAgent-java】需要你确认` 邮件再等确认。
- 涉及新 Java 知识时，汇报按「1. 新的 Java 知识 → 2. 改了什么与验证 → 3. 更新了哪些记忆文件」输出。

## 项目记忆纪律

新增/调整模块、改动 `common`、新增依赖、改动接口/配置/构建文件或跨模块重构算「较大更改」。命中后在同一次提交里完成：

1. 原地更新 `docs/memory/PROJECT.md` 受影响章节（只记当前已建成状态）。
2. 在 `docs/memory/CHANGELOG.md` 顶部追加一条（含共享台账 `#编号`）。
3. 完成 Java 知识检查，并在暂存区扫描确认无 `sk-` 等真实密钥泄露。
