# 第 7 课 · 定时任务和心跳

第 6 课收到消息才运行。这一课让机器人在轮询间隙检查到期任务。先弄清楚**任务属于哪个聊天**，再看用户离线时谁能批准操作。

## 从入口跟到任务到期

1. 从 [TelegramBot.main](src/main/java/com/namiagent/lesson07/TelegramBot.java) 进入 `runForever → handleMessage`。处理一条消息时，机器人临时设置当前聊天 ID。`/tasks` 也只列出这个聊天的任务。
2. [Session](src/main/java/com/namiagent/lesson07/Session.java) 只需看新增的 `Scheduler.registerTools`。模型调用 `schedule_task` 并获准后，[Scheduler.scheduleTask](src/main/java/com/namiagent/lesson07/Scheduler.java) 取得聊天 ID，`add` 把规则和下次运行时间写进状态目录的 `tasks.json`。
3. 回到 `TelegramBot.runDueTasks`。它先用 `markStarted` 从当前时间计算下次运行时间，再创建临时会话，不补跑停机期间错过的次数。需要确认的操作由 `makeTaskAsk` 按预授权处理，只有 `fetch_url` 和 `write_file` 可预授权，`run_shell` 始终不行。

**心跳什么时候静默？** 仅当任务类型是 `heartbeat`，且回复去掉首尾空白后正好等于 `HEARTBEAT_OK`。多一句说明也会发回聊天。

## 练习一 · 为什么本机建不了任务

按[启动说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`，在仓库根目录执行。练习使用独立的工作区和状态目录。

```bash
work=$(mktemp -d)
state=$(mktemp -d)
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" NAMI_INSPECTOR=false \
  ./mvnw -pl :l07-scheduler-heartbeat -am compile exec:java
```

[AgentRunner.main](src/main/java/com/namiagent/lesson07/AgentRunner.java) 也创建 `Session`，但本机终端和网页都没有聊天 ID。输入「仅调用 schedule_task，每 5 分钟列一次当前目录，不预授权任何工具」。只在参数符合预期时回复 `y`。查看下一次请求中的工具结果，应包含「只能在消息渠道里创建定时任务」，不会创建任务。输入 `exit` 退出。

## 练习二 · 模拟聊天和时间推进

在根目录执行下面的命令，无需机器人账号和模型密钥。

```bash
./mvnw -pl :l07-scheduler-heartbeat -am test -Dtest=SchedulerTest -Dsurefire.failIfNoSpecifiedTests=false
```

测试在模拟聊天中批准心跳任务，每次把时钟向前拨 5 分钟。第一次检查无事，不发消息。第二次检测到变化，只向原聊天发一条消息。真实聊天的凭据和白名单见[第 6 课](../l06-chat-apps/README.md)，本课主类是 `com.namiagent.lesson07.TelegramBot`。

**可跳过** [TelegramChannel](src/main/java/com/namiagent/lesson07/TelegramChannel.java) 的收发细节和 [Context](src/main/java/com/namiagent/lesson07/Context.java) 的压缩实现。

原课的 [`scheduler.py`](../../lessons/lesson-07/scheduler.py) 记录任务所属的聊天和下次执行时间。

[Python 原课](../../lessons/lesson-07/) · [配套教程](../../docs/07-scheduler-heartbeat.md) · [下一课 · MCP](../l08-mcp/README.md)
