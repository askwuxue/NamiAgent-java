# 第 4 课 · 重启后怎样接着聊

第 3 课的对话随进程结束。本课把消息保存到文件，还要控制每次发给模型的内容有多长。**先跟一次保存与恢复，再看什么时候需要压缩。**

## 从 main 跟一次重启

1. [Agent.main](src/main/java/com/namiagent/lesson04/Agent.java) 取得会话目录。终端的 `runRepl` 和网页入口都用 `loadMessages`，交给 [Context.loadSession](src/main/java/com/namiagent/lesson04/Context.java) 读取 `default.json`。第一次运行时用 `newSession`。
2. 回到 `Agent.run`。本课只需重读 `client.create` 前后的判断和工具结果写回。模型返回的 `prompt_tokens` 存在 `TokenUsage` 中，供下一步判断，重启后从零累计。
3. 一轮完成后，终端先打印再调用 `Context.saveSession`。网页从 `runBrowserTurn` 保存。保存失败时，已完成的回答仍在内存里。

| 触发条件 | 重点看 Context 的方法 |
|---|---|
| 单个工具结果超过 4,000 字符 | `truncateToolResult` 保留首尾各 2,000 字符 |
| 上次输入超过 16,000 tokens，未超过 24,000 | `clearOldToolResults` 保留最近 3 条工具结果，较早的内容换成占位符 |
| 上次输入超过 24,000 tokens | `compact` 尝试总结旧对话，保留最近两轮。摘要请求不带工具 |

可跳过沿用的 [权限规则](src/main/java/com/namiagent/lesson04/PermissionManager.java) 和 [工具注册表](src/main/java/com/namiagent/lesson04/ToolRegistry.java)。

## 练习 · 退出后追问

按[启动说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`，从仓库根目录执行。会话目录单独放在工作区外，避免读到别课的记录。

```sh
work=$(mktemp -d)
state=$(mktemp -d)
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" NAMI_INSPECTOR=false \
  ./mvnw -pl :l04-context -am compile exec:java
```

1. 输入「本轮代号是海星，只回复收到」。回答结束后输入 `exit`，用 `cat "$state/sessions/default.json"` 查看刚保存的消息。
2. 在同一终端**只重跑最后两行启动命令**，复用原来的目录。问「刚才的代号是什么？」。检查模型请求里的 `messages` 是否包含上次的提问和回答。

短对话通常不会触发压缩。想观察阈值，可以关注终端打印的 `prompt_tokens`。

原课的 [`context.py`](../../lessons/lesson-04/context.py) 按用户消息划分轮次，压缩早期对话。

[Python 原课](../../lessons/lesson-04/) · [配套教程](../../docs/04-context.md) · [下一课 · 技能](../l05-skills/README.md)
