# 第 11 课 · 哪些信息会带到下次会话

第 10 课让你审批计划。这一课把审批用在长期记忆上。**`remember` 修改长期记忆，`search_sessions` 只搜索已保存的对话**。拒绝记忆写入后，一句话仍然可能出现在历史记录中。

## 从 main 跟一条偏好

1. [AgentRunner.main](src/main/java/com/namiagent/lesson11/AgentRunner.java) 创建 [Session](src/main/java/com/namiagent/lesson11/Session.java)。看构造器如何注册两个新工具，再看 `AgentRunner.buildSystem` 调用 [Memory.memorySection](src/main/java/com/namiagent/lesson11/Memory.java)，把启动时的 `MEMORY.md` 内容加入第一条系统消息。
2. 模型请求 `remember` 时，沿 `run → loop → handleCall` 看 [PermissionManager.check](src/main/java/com/namiagent/lesson11/PermissionManager.java) 与 `renderCall`。每次修改都要核准。[SubAgentTools](src/main/java/com/namiagent/lesson11/SubAgentTools.java) 的 `NEVER_FOR_SUB` 禁止子 Agent 提议记忆。
3. 重点读 `Memory.remember → saveEntries`。批准后立即写文件，当前会话的系统消息保持原样。对比 `searchSessions`，它从 `sessions/*.json` 检索用户和助手的文字，最多返回五条片段。

可跳过沿用的 [计划工具](src/main/java/com/namiagent/lesson11/Planning.java) 和 [调度器](src/main/java/com/namiagent/lesson11/Scheduler.java)。

## 练习 · 区分写入、检索和加载

按[运行说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`，从仓库根目录启动。默认用终端，下面开启网页，将状态目录放在临时工作区之外。只用虚构信息。

```sh
work=$(mktemp -d)
state=$(mktemp -d)
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" NAMI_INSPECTOR=true \
  ./mvnw -pl :l11-memory -am compile exec:java
```

1. 发送「请调用 remember 新增偏好“演示色为青竹绿”」。先拒绝并要求停止。等本轮结束，再让模型调用 `search_sessions` 搜「青竹绿」。可能搜到刚才的提问，长期记忆文件仍未创建。
2. 再发同样的新增请求，核对内容后批准。展开本轮后续请求的 `messages`，第一条系统消息仍没有这条偏好。空闲时点「退出课程」，在原终端执行 `cat "$state/MEMORY.md"` 核对写入。
3. 保留 `work` 和 `state`，在同一终端只重跑上面的 Maven 命令（含环境变量）。打开新链接，发一句「你好」。这次查看第一条系统消息，应能看到「长期记忆」中的青竹绿。刷新旧页面不会重新创建会话。

原课的 [`memory.py`](../../lessons/lesson-11/memory.py) 分别处理长期偏好和会话记录检索。

[Python 原课](../../lessons/lesson-11/) · [配套教程](../../docs/11-memory.md) · [返回课程目录](../../README.md#java-lessons)
