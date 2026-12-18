# 第 2 课 · 用注册表管理工具

第 1 课在 `dispatchTool` 里逐个判断工具名。这一课把工具说明和执行方法登记在同一张表里，主循环只按名字查表。**每次提问复用同一份消息列表**，所以可以接着追问。

## 从 main 跟一次工具调用

1. [Agent.main](src/main/java/com/namiagent/lesson02/Agent.java) 创建注册表。进入 [BuiltinTools.registerAll](src/main/java/com/namiagent/lesson02/BuiltinTools.java)，看 `read_file` 怎样把参数说明和读取方法一起交给 [ToolRegistry.register](src/main/java/com/namiagent/lesson02/ToolRegistry.java)。
2. 回到 `main`，`newSession` 创建一次消息列表。每次收到问题就走 `runTurn → run`，用 `registry.getSchemas()` 把工具说明连同对话发给模型。
3. 在 `run` 的内层循环里看每一个工具调用。解析参数后，`ToolRegistry.execute` 查表执行。错误也会转成文本，超长结果只保留前 8000 个字符并注明截断。
4. 回到 `run`，看 `ChatMessage.tool(call.id(), result)` 怎样把每份结果和原调用配对，下一步再交给模型。

第一遍可跳过 `runShell`、`fetchUrl` 的细节，以及处理流式显示的 [LiveOutput](../../common/src/main/java/com/namiagent/interaction/LiveOutput.java)。

## 练习 · 列目录，读文件，再追问

按[启动说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`。从仓库根目录启动的命令是 `./mvnw -pl :l02-tools -am compile exec:java`，默认使用网页。

用 `./nami` 切回第 2 课时，注册表和消息列表会一起保留。工具中的 `.` 指向本课的练习目录，下面的单课命令则使用启动目录。

**本课没有路径限制，写文件和执行 shell 命令都不需要确认。** 建议从仓库根目录执行下面的练习，改在临时目录启动。请提前通过环境变量设置 `API_KEY`，临时目录读不到仓库的 `.env`。

```sh
repo="$PWD"
work=$(mktemp -d)
printf '蓝鲸' > "$work/note.txt"
(cd "$work" && "$repo/mvnw" -f "$repo/pom.xml" -pl :l02-tools -am compile exec:java)
```

打开终端打印的「实时面板」链接，依次发送两条消息。

> 只用 list_dir 查看当前目录，再用 read_file 读取 note.txt。
>
> 刚才读的文件名是什么？

看第一轮的工具结果，目录列表应有 `note.txt`，读取结果应为「蓝鲸」。展开第二轮的 `messages`，可以找到上一轮的工具结果。网页显示回答时，终端不会再打印一份。

点「退出课程」后，可在同一终端用以下命令切换到终端逐段输出，输入 `exit` 退出。

```sh
(cd "$work" && NAMI_INSPECTOR=false "$repo/mvnw" -f "$repo/pom.xml" -pl :l02-tools -am compile exec:java)
```

原课的 [`tools.py`](../../lessons/lesson-02/tools.py) 把工具注册和执行放在同一张表里。

[Python 原课](../../lessons/lesson-02/) · [配套教程](../../docs/02-tools.md) · [下一课 · 权限](../l03-permissions/README.md)
