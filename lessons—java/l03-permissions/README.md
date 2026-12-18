# 第 3 课 · 工具执行前，谁来决定是否放行

第 2 课能直接执行模型提出的操作。本课在执行前加了三道检查。**跟着一次被拒绝的写入走完一轮**，就能看到拒绝理由怎样回到模型。

## 从 main 跟一次写入

1. [Agent.main](src/main/java/com/namiagent/lesson03/Agent.java) 读取工作区并注册工具。网页把 `browserAsk` 交给权限管理器，终端则用同一个读取器接收问题和确认回复。
2. 在 `run` 找到 `handleCall`。它先解析工具参数，再调用 [PermissionManager.check](src/main/java/com/namiagent/lesson03/PermissionManager.java)。这里按顺序看三关。

   | 检查 | 结果 |
   |---|---|
   | 硬性限制 | 文件路径越界或命令命中禁止规则时直接拒绝 |
   | 风险等级 | 工作区内的 `read_file` 等安全操作直接通过。授权过的写入可在本次会话复用决定 |
   | 人工确认 | `renderCall` 展示实际参数。只有 `write_file` 可选「本次会话一直允许」，执行命令需逐次确认 |

3. 回到 `handleCall`。通过后才走 `registry.execute`。拒绝时，`run` 仍用 `ChatMessage.tool` 写回带有 `[权限拒绝]` 的结果。

[内置工具](src/main/java/com/namiagent/lesson03/BuiltinTools.java) 只看文件访问前的路径复查。可以跳过沿用的 [ToolRegistry](src/main/java/com/namiagent/lesson03/ToolRegistry.java)。工作区限制文件工具，执行 shell 命令前仍须仔细核实。

## 练习 · 拒绝写入并说明理由

按[启动说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`，从仓库根目录执行。默认用终端，这里开启网页。

```sh
work=$(mktemp -d)
NAMI_WORKSPACE="$work" NAMI_INSPECTOR=true \
  ./mvnw -pl :l03-permissions -am compile exec:java
```

> 只调用一次 write_file，把“蓝鲸”写入 note.txt。被拒绝后停止，不要换其他工具。

看到文件名和内容后，填写「只读练习」并拒绝。展开下一次模型请求的 `messages`，找到包含这条理由的工具结果。空闲时点「退出课程」，在原终端运行 `ls -A "$work"`，应当看不到 `note.txt`。

原课的 [`permissions.py`](../../lessons/lesson-03/permissions.py) 在执行工具之前检查硬性限制、风险和用户决定。

[Python 原课](../../lessons/lesson-03/) · [配套教程](../../docs/03-permissions.md) · [下一课 · 上下文](../l04-context/README.md)
