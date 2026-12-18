# 第 6 课 · 同一套 Agent 如何接收不同渠道的消息

第 5 课把一次对话保存在本机。本课把消息、权限和工具表放进 `Session`，终端、网页和 Telegram 都调用同一个 `AgentRunner.run`。沿着两个入口读，弄清楚**谁保存对话、谁回答确认请求**。

## 先跟一轮本机对话

1. 从 [AgentRunner.main](src/main/java/com/namiagent/lesson06/AgentRunner.java) 进入。终端走 `runTerminal`，网页走 `runBrowserTurn`。两种入口都复用名为 `default` 的本机会话。
2. 打开 [Session](src/main/java/com/namiagent/lesson06/Session.java) 的构造方法，看它怎样恢复消息、注册工具，并把当前渠道的确认方法交给权限管理器。
3. 回到 `AgentRunner.run`，跟到 `handleCall` 再看结果如何写回 `session.messages()`。一轮结束后，调用方负责 `save()`。

按[启动说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`，在仓库根目录执行。下例用两个临时目录隔离练习文件和会话记录。

```bash
work=$(mktemp -d)
state=$(mktemp -d)
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" NAMI_INSPECTOR=false \
  ./mvnw -pl :l06-chat-apps -am compile exec:java
```

先输入「我选蓝色」，再问「我刚才选的颜色是什么？」。观察第二次模型请求里的 `messages`，能看到第一轮问答。输入 `exit` 后可检查 `$state/sessions/default.json`。把 `false` 换成 `true`，在同一终端复用这两个目录启动网页，还能接着追问。

## 再跟一条 Telegram 私聊

[TelegramBot.main](src/main/java/com/namiagent/lesson06/TelegramBot.java) 检查白名单，`runForever` 通过 [TelegramChannel.poll](src/main/java/com/namiagent/lesson06/TelegramChannel.java) 接收消息。`handleMessage` 先核对用户 ID，按聊天 ID 找到 `tg-<chatId>` 会话，再调用同一个 `run`。需要批准时，`makeChatAsk` 在聊天里等回复，120 秒超时即拒绝。网页面板只供查看。

可选的真实入口还需要 `TG_BOT_TOKEN` 和 `TG_ALLOWED_USERS`（逗号分隔的用户 ID）。只授权可信账号，在准备好上述目录和凭据后执行。

```bash
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" \
  ./mvnw -pl :l06-chat-apps -am compile exec:java -Dexec.mainClass=com.namiagent.lesson06.TelegramBot
```

**可跳过** [Context](src/main/java/com/namiagent/lesson06/Context.java) 和 [SkillsManager](src/main/java/com/namiagent/lesson06/SkillsManager.java) 的内部实现。

原课的 [`bot.py`](../../lessons/lesson-06/bot.py) 按聊天区分会话，把消息交给同一个执行循环。

[Python 原课](../../lessons/lesson-06/) · [配套教程](../../docs/06-chat-apps.md) · [下一课 · 定时任务与心跳](../l07-scheduler-heartbeat/README.md)
