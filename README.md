<div align="center">

<img src="assets/logo.png" alt="NamiAgent logo" width="120">

# NamiAgent

**零基础入门 AI Agent 的基础教程**<br>
不只是教程，也是一个能在本地跑起来的 Agent，自带网页端，每一步都看得见

[![test](https://github.com/aa1143/NamiAgent/actions/workflows/test.yml/badge.svg)](https://github.com/aa1143/NamiAgent/actions/workflows/test.yml)
[![Python](https://img.shields.io/badge/Python-3.10+-3776AB?logo=python&logoColor=white)](https://www.python.org/)
[![Code License](https://img.shields.io/badge/Code-MIT-green)](LICENSE)
[![Docs License](https://img.shields.io/badge/Docs-CC%20BY--NC%204.0-lightgrey)](LICENSE-docs)
[![教程](https://img.shields.io/badge/%E5%9B%BE%E6%96%87%E6%95%99%E7%A8%8B-namiai.tech-FFD84D)](https://namiai.tech/agent/)
[![GitHub stars](https://img.shields.io/github/stars/aa1143/NamiAgent?style=social)](https://github.com/aa1143/NamiAgent/stargazers)
[![X](https://img.shields.io/badge/@antiAIvo-000000?logo=x&logoColor=white)](https://x.com/antiAIvo)

[图文教程](https://namiai.tech/agent/) · [快速开始](#快速开始) · [Java 课程阅读指南](#java-lessons) · [在线可视化](https://namiai.tech/matrix/agent/) · [作者 𝕏](https://x.com/antiAIvo)

<table>
<tr>
<td width="50%"><img src="assets/web-hello.gif" alt="NamiAgent 网页端：写 hello.py 并运行。左边是每一步的思考和工具调用，右边是这一次发给模型的完整上下文" width="100%"></td>
<td width="50%"><img src="assets/web-memory.gif" alt="新会话里说一句你好，我是纳米：长期记忆在 system 里，模型的思考过程里能看到它用上了这条记忆" width="100%"></td>
</tr>
<tr>
<td align="center"><sub>写 hello.py 并运行：写文件、跑命令前弹窗确认</sub></td>
<td align="center"><sub>长期记忆：新会话里它还记得你是谁</sub></td>
</tr>
</table>

</div>

Agent 没有什么神秘的，核心就是一个 while 循环：调模型、执行工具、把结果写回上下文，再调模型。

**它是教程**：从 100 行的最小循环开始，一课加一个能力：工具、权限、上下文管理、Skills、MCP、子 Agent、计划、记忆。最后拆解 Claude Code、Codex 等主流 Agent 是怎么做的。内容是我自己一步步学习、动手实践后整理出来的。

**它也是一个能用的本地 Agent**：在你指定的工作区里读写文件、执行命令、接入 MCP、记住你是谁；写文件、跑命令前都会先问你。`python web/app.py` 打开网页端，左边看它每一步怎么想、调了什么工具，右边看每次发给模型的完整上下文。

- **每课一个可运行的快照**：`lessons/lesson-01` 到 `lesson-11`，每个目录都是学完这一课时的完整代码，可以直接运行，也可以对比相邻两课的差异
- **不绑定厂商**：使用 OpenAI 兼容接口，默认用 DeepSeek，换模型只需要改两个环境变量
- **测试不花钱**：第 3 课起每课都有测试，第 11 课共 49 个，用假模型跑，不需要 API Key
- **只依赖 `openai` 一个包**：没有任何 Agent 框架
- **本地网页端**：在浏览器里看每一步，上下文怎么变长、模型怎么想、调了什么工具，一目了然（[见下文](#网页端在浏览器里看-agent-的每一步)）

> 先学 [NamiGPT](https://github.com/aa1143/NamiGPT) 搞懂模型本身，再学 NamiAgent 搞懂模型外面那一圈。

## 课程目录

### 第一部分：手写核心

| 课 | 文章 | 代码 | 这一课新增 |
|---|---|---|---|
| 01 | [最小循环](docs/01-minimal-loop.md) | [lesson-01](lessons/lesson-01/) | `agent.py`：三个工具 + 一个 while 循环 |
| 02 | [工具系统](docs/02-tools.md) | [lesson-02](lessons/lesson-02/) | `tools.py`：注册表、统一执行器 |
| 03 | [权限](docs/03-permissions.md) | [lesson-03](lessons/lesson-03/) | `permissions.py`：硬规则 → 风险分级 → 人工确认 |
| 04 | [上下文管理](docs/04-context.md) | [lesson-04](lessons/lesson-04/) | `context.py`：截断 → 清理 → 摘要，会话持久化 |
| 05 | [Skills](docs/05-skills.md) | [lesson-05](lessons/lesson-05/) | `skills.py`：AGENTS.md 常驻，技能按需加载 |
| 06 | [接入聊天软件](docs/06-chat-apps.md) | [lesson-06](lessons/lesson-06/) | `telegram.py`、`bot.py`：常驻、聊天确认、白名单 |
| 07 | [定时任务与心跳](docs/07-scheduler-heartbeat.md) | [lesson-07](lessons/lesson-07/) | `scheduler.py`：无人值守的预授权、心跳 |

### 第二部分：补上主流能力

| 课 | 文章 | 代码 | 这一课新增 |
|---|---|---|---|
| 08 | [MCP](docs/08-mcp.md) | [lesson-08](lessons/lesson-08/) | `mcp_client.py`：stdio MCP 客户端 |
| 09 | [子 Agent 与多 Agent](docs/09-subagents.md) | [lesson-09](lessons/lesson-09/) | `subagent.py`：独立上下文，并行只读 |
| 10 | [计划](docs/10-planning.md) | [lesson-10](lessons/lesson-10/) | `planning.py`：待办清单、由代码强制只读的计划模式 |
| 11 | [记忆](docs/11-memory.md) | [lesson-11](lessons/lesson-11/) | `memory.py`：长期记忆（每条确认）、会话检索 |

### 第三部分：拆解主流 Agent（只有文章，没有新代码）

| 课 | 文章 |
|---|---|
| 12 | [拆解 Claude Code](docs/12-claude-code.md) |
| 13 | [拆解 Codex](docs/13-codex.md) |
| 14 | [拆解 Pi](docs/14-pi.md) |
| 15 | [拆解 Grok Bot](docs/15-grok-bot.md) |
| 16 | [拆解 DeepSeek Harness](docs/16-deepseek-harness.md) |
| 17 | [拆解 OpenClaw 与 Hermes](docs/17-openclaw-hermes.md) |
| 18 | [总对照表](docs/18-comparison.md) |

> 第三部分写的是截至 2026 年 10 月的情况。这些产品更新很快，细节请以各自官方文档为准。

## 配套可视化

[Agent 是怎么工作的](https://namiai.tech/matrix/agent/)：10 章逐格播放，看上下文每转一圈怎么变长、在哪里出问题，以及各种 Agent 技巧到底在上下文里做了什么。下面是其中第 3 章，配合第 1 课看效果最好：

<p align="center"><img src="assets/agent-loop.gif" alt="逐格播放 Agent Loop：左边是代码跑到哪一行，右边是此刻的上下文" width="100%"></p>

## 快速开始

需要 Python 3.10+。

```bash
git clone https://github.com/aa1143/NamiAgent.git
cd NamiAgent
pip install -r requirements.txt

export API_KEY=你的模型密钥
# 默认用 DeepSeek；换其他 OpenAI 兼容模型：
# export BASE_URL=https://...   MODEL=模型名

export NAMI_WORKSPACE=~/agent-workspace   # 第 3 课起，Agent 只能操作这个目录
mkdir -p $NAMI_WORKSPACE

cd lessons/lesson-05
python agent.py
```

跑测试（不需要 API Key）：

```bash
cd lessons/lesson-11 && pytest -q
```

<a id="java-lessons"></a>

## Java 课程阅读指南

**学习状态 · 已完成（2026-12-27）**　Java 版 Agent 流程学习支线已完成第 1 课「最小循环」至第 11 课「长期记忆」。复习时可用[逐课自测清单](docs/agent-exam/README.md)对照教程和源码。

在 macOS 或 Linux 上准备 JDK 21，在环境变量或仓库根目录的 `.env` 设置 `API_KEY`。兼容服务还可以设置 `BASE_URL` 和 `MODEL`。从仓库根目录启动一次即可选课。

```sh
./nami
```

启动器编译一次，自动尝试打开默认浏览器。若没有自动打开，点终端打印的本机链接。链接持有者可以提问和确认操作，请勿分享。打开目录和切课本身都不请求模型。统一入口始终使用网页，单课调试命令见[下方说明](#java-single)。

首次点选某课会启动该课。之后用顶部的课程选择器或「上一课」「下一课」切换。所有标签共享当前课程。生成、执行工具、审批或保存时，请等本轮结束。目标课启动失败时仍可在原课继续，排除故障后重新选课。

全部 11 课都放在 [lessons—java/](lessons—java/)，每课都可以独立运行。打开对应指南，从 `main` 跟一次调用，再用临时目录做练习。学过前一课时，按指南只读本课发生变化的方法即可。

| 课程 | 带着这个问题读 |
|---|---|
| [01 · 最小循环](lessons—java/l01-minimal-loop/README.md) | 读一次文件为什么需要多次调用模型？ |
| [02 · 工具注册表](lessons—java/l02-tools/README.md) | 工具说明、实际执行和结果怎样对应？ |
| [03 · 权限](lessons—java/l03-permissions/README.md) | 拒绝写入后，模型能看到什么？ |
| [04 · 上下文](lessons—java/l04-context/README.md) | 程序重启后如何继续，长对话怎样压缩？ |
| [05 · 技能](lessons—java/l05-skills/README.md) | 技能目录和正文分别什么时候发给模型？ |
| [06 · 聊天渠道](lessons—java/l06-chat-apps/README.md) | 同一个执行循环怎样服务不同的聊天？ |
| [07 · 定时任务与心跳](lessons—java/l07-scheduler-heartbeat/README.md) | 谁在无人值守时授权，什么情况下保持静默？ |
| [08 · MCP](lessons—java/l08-mcp/README.md) | 如何发现另一个进程的工具并调用它？ |
| [09 · 子 Agent](lessons—java/l09-subagents/README.md) | 并行调查如何隔离对话、按序汇总结论？ |
| [10 · 计划](lessons—java/l10-planning/README.md) | 批准计划后，写文件为什么还要确认？ |
| [11 · 长期记忆](lessons—java/l11-memory/README.md) | 搜到历史对话和记住一条偏好有什么区别？ |

### 试试从第 3 课切到第 4 课再回来

1. 在第 3 课输入「将蓝色写入本课的 color.txt」。检查操作并批准，展开一次调用的 `messages` 和 `tools`，再输入一行草稿，先别发。
2. 点「下一课」，在第 4 课写入同名文件，内容改为绿色。第 4 课会单独询问权限。
3. 回到第 3 课，检查草稿、调用和展开位置。把草稿换成「刚才我让你写的是什么颜色？请读文件核对」。应该仍是蓝色。切课不会重新执行写入。

同一标签页切回来时保留各课草稿、轮次开合和阅读位置。刷新或关闭后重新打开原链接可恢复当前课、最近问答和仍可重放的调用，草稿和展开位置只留在原页面。每课独立保留最近 10 个结束组，历史约 8 MiB，处理中的调用会保留。第 2 课按整轮保留，其他课按单次模型请求保留，较早的轮次可能只剩部分请求。第 1 课每个问题仍是独立任务。

### 练习目录与退出

进入课程后，顶部第一行可切课、看连接状态或退出全部课程。第二行显示已启动课数和当前练习目录。长路径会保留末尾的课程目录名，点「练习目录」可查看完整路径，再点一次收起。

| 统一入口的默认位置 | 内容 |
|---|---|
| `~/.nami-agent/launcher/work/lesson-03/` | 第 3 课练习文件，页面也会显示实际路径 |
| `~/.nami-agent/launcher/work/lesson-05/skills/示例/SKILL.md` | 第 5 课的技能文件，在首次进入前放好 |
| `~/.nami-agent/launcher/state/lesson-04/sessions/default.json` | 第 4 课的持久化会话 |
| `~/.nami-agent/launcher/state/lesson-08/mcp.json` | 第 8 课的 MCP 配置，只配置可信程序，首次进入时会启动它们 |
| `~/.nami-agent/launcher/state/lesson-11/MEMORY.md` | 第 11 课的记忆 |

如设 `NAMI_WORKSPACE` 或 `NAMI_STATE_DIR`，分别用它替换工作路径或状态路径中的 `~/.nami-agent`，保留后面的 `launcher/work/lesson-XX` 和 `launcher/state/lesson-XX`。相对路径从仓库根解析。原单课文件不会自动迁入。**前两课文件读写不受路径限制，第 2 课还可直接运行命令。** 独立目录无法隔离任意 shell 命令。

编译完成后，`./nami` 只运行 **一个 JVM、一个本机 HTTP 端口**。第一次选中某课才创建它的会话，最多同时保留 11 份。切课只切换页面订阅，原来的对话和工具连接继续保留。shell 命令和 MCP 服务仍可启动独立的外部进程。

关闭标签不会停止课程。空闲时点「退出全部」或在终端按 Ctrl+C 关闭所有受管会话并释放端口。完整退出后，只有第 4～11 课按原规则读取已保存的会话，面板历史、草稿和临时授权不会写盘。修改源代码后需要退出再运行 `./nami`。

如果端口冲突，请取消或改用其他 `NAMI_INSPECTOR_PORT`。若提示目录不可用，请检查目录权限、软链接、路径重叠，或先退出正在使用相同目录的启动器。某课异常退出后，该课内存记录可能丢失，重新选择可启动新实例。如果整个 JVM 崩溃，所有课程尚未保存的内容都可能丢失。

<a id="java-single"></a>

## 单独运行一课与实时调用面板

前两课在临时目录单独启动时，请用环境变量传入配置。运行 `./mvnw verify` 可在不调用真实模型的情况下验证全部课程。

从仓库根目录启动课程。用 `-pl :模块名` 选课，保留模块名前的英文冒号，就不用输入目录路径。第 2 课默认使用网页，其他课可以在命令前加 `NAMI_INSPECTOR=true`。

```sh
./mvnw -pl :l02-tools -am compile exec:java
NAMI_INSPECTOR=true ./mvnw -pl :l03-permissions -am compile exec:java
```

打开终端打印的「实时面板」链接，在页面底部提问。**Enter 发送，Shift + Enter 换行**，也可以粘贴多行代码后点「发送」。中文输入法选词时按 Enter 不会提交。每次请求的完整 JSON 最多 64 KiB。处理中可以编辑下一条，等本轮结束后再发送。

- 顶部概览中的问题和回答各自最多预览 6 行，长问题可滚动。长回答点「展开全文」阅读，再点「收起」恢复预览。正在查看的模型响应若与本轮回答相同，概览只显示状态，正文在「调用详情」里看。向上滚动阅读时，新片段不会把你拉回末尾。
- 左侧「调用过程」按提问先后从上到下分组，新一轮追加在底部并自动展开。点击轮次可分别展开或收起，多轮可以同时打开。组内按发起顺序列出仍保留的模型请求，单次请求包含多个工具也只算一次。只读入口缺少轮次时按请求发起顺序逐条列出调用。
- 点击具体调用，或展开右侧的 `messages`、`tools`，即可固定详情。点轮次标题不会切换详情。输入区仍显示当前进度和待确认操作。点「跟随最新调用」回到最新请求。
- 需要确认时，先核对命令、目标文件或计划等内容，再允许或拒绝。第 3 课起可填写拒绝理由，只有支持的操作才显示「本次会话一直允许」。每项限时 120 秒，超时会拒绝。第 2 课显示实际执行结果，其他课的「已回传」也可能是拒绝或失败。
- 刷新或重开同一链接可以接着看。断线或报错后请先核对本轮进度，已执行的工具操作可能仍然有效。关闭标签页不会停止课程，空闲时点「退出课程」释放端口。网页中的 `exit` 和 `quit` 按普通问题发送。

**第 1、2 课没有工作区路径保护，请在隔离的练习目录实验。** 第 1 课每条 shell 命令都要确认，文件读写沿用原规则。第 2 课可以直接写文件、执行 shell 命令。第 3 课起可设 `NAMI_WORKSPACE`，shell 仍可能访问工作区以外的文件。

### 第 1 课的两种用法

```sh
# 无参开启网页，可连续提交，每次都从新上下文开始
NAMI_INSPECTOR=true ./mvnw -pl :l01-minimal-loop -am compile exec:java

# 带任务参数只执行一次，确认和回答留在终端
./mvnw -pl :l01-minimal-loop -am compile exec:java -Dexec.args="用一句话说明什么是工具调用"
```

第 2～11 课保留多轮上下文。第 4 课起继续按各课规则保存和恢复会话。第 10、11 课支持 `/plan 任务`，批准计划后，具体操作仍要按权限规则确认。第 11 课的记忆修改逐项确认，下一次会话加载新的记忆快照。

### 切换输入方式

| `NAMI_INSPECTOR` | 第 2 课 | 第 1 课无参 | 第 3～11 课本机入口 |
|---|---|---|---|
| 未配置 | 网页 | 显示带参用法 | 终端 |
| `true` | 网页 | 网页 | 网页 |
| `false` | 终端逐段输出 | 显示带参用法 | 终端 |

在仓库根目录的 `.env` 中设置 `NAMI_INSPECTOR=true` 可让 11 课的本机交互入口都使用网页。非空环境变量优先。依赖标准输入的脚本可以显式关闭面板。

```sh
NAMI_INSPECTOR=false ./mvnw -pl :l02-tools -am compile exec:java
```

面板只监听 `127.0.0.1`，默认自动分配端口，可用 `NAMI_INSPECTOR_PORT=8765` 固定端口。配置无效、端口占用或页面资源缺失时会提示一次，回到原终端入口。每次启动生成新链接，**持有交互链接的人可提交任务或确认操作，请勿分享**。近期调用和当前交互状态只保留在进程内。第 1 课带参任务、Telegram 和定时任务的面板只供查看，授权和输出仍由原通道处理。

## 网页端：在浏览器里看 Agent 的每一步

页首的两张动图就是网页端的真实运行录屏。

```bash
python web/app.py --demo    # 演示模式：脚本化的假模型，不需要 API Key，先看看效果
python web/app.py           # 用真实模型，和命令行版一样读 API_KEY / BASE_URL / MODEL
```

macOS 也可以直接双击 `web/start.command`：自动建虚拟环境、装依赖、让你粘贴 API Key（直接回车就是演示模式），然后打开浏览器。Agent 的工作区默认是 `~/agent-workspace`。

然后打开 http://localhost:8765 ：

- **左边**：每一次调用模型、模型的思考过程、调用了什么工具、工具返回了什么
- **右边**：这一次发给模型的完整上下文。每一块是谁写的、大概占多少 token，转一圈就长一截
- **权限确认**：写文件、跑命令这类有副作用的操作会弹窗，要你点头才执行（第 3 课的规则）
- 开头写 `/plan ` 让它先出计划，批准后再动手（第 10 课）

网页端直接导入 `lessons/lesson-11` 的 Agent，**没有改课程代码**，只换了三个接口：模型客户端（把每次发出去的上下文推给浏览器）、`handle_call`（把工具调用推给浏览器）、权限确认的 `ask`（终端 `input()` 换成弹窗）。只用 Python 标准库，不需要装 Web 框架。

DeepSeek 默认开启思考模式，模型返回的思考过程（`reasoning_content`）会单独显示。带工具调用时，这段思考要原样放回上下文再发给 API，右边的上下文面板里也能看到它。界面里展示的思考只是模型写出来的文字，不等于模型内部真实的计算过程。

## 环境变量

| 变量 | 作用 | 默认值 |
|---|---|---|
| `API_KEY` | 模型密钥 | 必填 |
| `BASE_URL` | OpenAI 兼容接口地址 | `https://api.deepseek.com` |
| `MODEL` | 模型名 | `deepseek-flash` |
| `NAMI_WORKSPACE` | Agent 的工作区（第 3 课起） | 启动时所在的目录 |
| `NAMI_STATE_DIR` | 会话记录、定时任务等状态（第 4 课起），放在工作区之外 | `~/.nami-agent` |

第 6 课起的 `bot.py` 还需要 `TG_BOT_TOKEN` 和 `TG_ALLOWED_USERS`，见第 6 课。第 8 课起可以接入 MCP 服务器，配置放在 `~/.nami-agent/mcp.json`，格式见第 8 课。

## 安全提醒

这是教学代码，Agent 会真的执行命令、读写文件。第 3 课的权限机制能挡住误操作和低成本的越界，**挡不住有意的攻击**（第 3 课第八节专门讲了它防不住什么）。

请在专门的工作区目录里运行，不要把工作区指向你的主目录。

## 这个仓库不是什么

NamiAgent 是一个**看得懂的最小 Agent**，不是生产级框架，也不打算和 Claude Code、Codex 比功能。目标是让你读完之后，再看任何 Agent 产品，都知道它在上下文里做了什么。

## 相关

- [NamiGPT](https://github.com/aa1143/NamiGPT)：从零手写 GPT-2
- [图解大模型](https://namiai.tech/matrix/)：推理、训练、Agent 三部分逐格可视化
- [从零手写 Agent 图文版](https://namiai.tech/agent/)

## License

代码采用 [MIT](LICENSE)，`docs/` 下的文章采用 [CC BY-NC 4.0](LICENSE-docs)。
