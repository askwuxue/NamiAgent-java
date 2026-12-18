# 第 10 课 · 先审计划，再决定是否写入

第 9 课能并行调查。这一课给主任务和子任务加上只读阶段。**`update_plan` 记录进度，`submit_plan` 请求批准**。更新进度不会解锁写入。

## 从 main 跟一次计划审批

1. [AgentRunner.java](src/main/java/com/namiagent/lesson10/AgentRunner.java) 的 `main` 创建 [Session](src/main/java/com/namiagent/lesson10/Session.java)，构造器调用 `Planning.registerTools` 注册两个工具。
2. 输入 `/plan 任务` 后，`AgentRunner.prepareInput` 调用 [Planning.enterPlanMode](src/main/java/com/namiagent/lesson10/Planning.java)，把会话设为 `plan`，再交给 `run`。普通多行网页输入按原文传递。
3. 跟到 `handleCall` 里的 [PermissionManager.check](src/main/java/com/namiagent/lesson10/PermissionManager.java)。计划模式只放行安全工具和计划审批。写入会直接被拦下，[子任务](src/main/java/com/namiagent/lesson10/SubAgentTools.java)也继承这个限制。
4. 重点看 `Planning.submitPlan`。只有你批准后才执行这个方法，切回 `normal`。对比 `updatePlan`，它按 `STATUS` 校验步骤、折叠旧版本，最多只允许一步进行中。

可跳过沿用的 [MCP 接入](src/main/java/com/namiagent/lesson10/McpManager.java) 和 [上下文压缩](src/main/java/com/namiagent/lesson10/Context.java)。

## 练习 · 两次审批分别管什么

按[运行说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`，从仓库根目录启动。默认用终端，下面开启网页，在独立的工作区和状态目录练习。

```sh
work=$(mktemp -d)
state=$(mktemp -d)
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" NAMI_INSPECTOR=true \
  ./mvnw -pl :l10-planning -am compile exec:java
```

> /plan 请先调用 submit_plan 提交计划。计划获批后，只用 write_file 将“练习”写入 draft.txt。

1. 第一次拒绝 `submit_plan`，填写「改成 note.txt，重新提交计划」。此时仍然只读。若模型已结束本轮，追问「请重新提交修改后的计划」。
2. 确认新计划只涉及 `note.txt` 后批准。接下来 `write_file` 仍会单独询问。拒绝这次写入并要求停止。
3. 空闲时点「退出课程」，在同一终端执行 `ls -A "$work"`，两个文件都不应出现。

原课的 [`planning.py`](../../lessons/lesson-10/planning.py) 把进度更新和计划审批分开处理。

[Python 原课](../../lessons/lesson-10/) · [配套教程](../../docs/10-planning.md) · [下一课 · 长期记忆](../l11-memory/README.md)
