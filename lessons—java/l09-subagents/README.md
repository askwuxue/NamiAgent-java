# 第 9 课 · 把独立调查交给子 Agent

第 8 课让一个 Agent 使用外部工具。这一课让它把几件事分给不同的子 Agent。**每个子任务单独维护对话，主会话只收结论**，这样读文件的中间结果就不会挤满主会话。

## 从 main 跟一次并行调用

1. [AgentRunner.java](src/main/java/com/namiagent/lesson09/AgentRunner.java) 的 `main` 创建 [Session](src/main/java/com/namiagent/lesson09/Session.java)。看构造器如何调用 `SubAgentTools.registerTools` 注册派发工具，再看 `schemas` 如何限制每个会话的可见工具。
2. 回到 `AgentRunner.run`。它把当前会话和模型客户端放进 [RunContext](src/main/java/com/namiagent/lesson09/RunContext.java)，再进入 `loop`。模型请求 `delegate_parallel` 时，经 `handleCall` 检查权限后调用注册的函数。
3. 重点看 [SubAgentTools.java](src/main/java/com/namiagent/lesson09/SubAgentTools.java) 的 `delegateParallel → spawn`。最多三个只读任务并行执行，各自带着新会话再跑一次 `AgentRunner.run`，父任务按提交顺序收集结果。
4. 对比单个任务的 `delegate`。默认的 `explore` 只读，`worker` 可申请写入，仍通过父会话的确认回调询问你。子 Agent 不能再派生子 Agent。

在 `pool.submit` 处，[CourseRuntime.wrap](../../common/src/main/java/com/namiagent/common/CourseRuntime.java) 把所属课程的运行环境传给新线程。每个子 Agent 仍有自己的 `RunContext`。可以跳过沿用的 [MCP 接入](src/main/java/com/namiagent/lesson09/McpManager.java) 和 [调度器](src/main/java/com/namiagent/lesson09/Scheduler.java)。

## 练习 · 两份文件，两条结论

按[运行说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`，从仓库根目录启动。默认用终端，下面显式开启网页，并把工作区和会话放在不同的临时目录。

```sh
work=$(mktemp -d)
state=$(mktemp -d)
printf '蓝鲸\n' > "$work/a.txt"
printf '海星\n' > "$work/b.txt"
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" NAMI_INSPECTOR=true \
  ./mvnw -pl :l09-subagents -am compile exec:java
```

> 调用一次 delegate_parallel。任务一只读 a.txt，任务二只读 b.txt，各自只返回文件里的动物名。按任务顺序汇总。

在面板中展开各次请求的 `messages`。两个子任务各自从自己的任务说明开始。找到主会话收到的 `delegate_parallel` 工具结果，即使第二个任务先完成，也应先列出子 Agent 1 的结论，再列子 Agent 2 的结论。

原课的 [`subagent.py`](../../lessons/lesson-09/subagent.py) 并行派发调查任务，按提交顺序汇总结论。

[Python 原课](../../lessons/lesson-09/) · [配套教程](../../docs/09-subagents.md) · [下一课 · 计划](../l10-planning/README.md)
