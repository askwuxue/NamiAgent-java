# 第 1 课 · 一次任务为什么会调用多次模型

从这里开始。模型提出「读取文件」的请求，Java 读取文件，把内容发回去，模型才能回答。**先看懂工具结果怎么回到下一次请求**，就能跟上后面的课程。

## 从 main 跟一次读取

本课只需打开 [MinimalAgent.java](src/main/java/com/namiagent/lesson01/MinimalAgent.java)。

1. `main` 有任务参数时只运行一次。无参并开启网页时，每次提问都单独调用 `run`。
2. 找到带 `for` 循环的 `run`。它从系统提示和本次问题创建 `messages`，用 `client.create` 请求模型，再追加模型的回复。
3. 回复带有工具调用时，顺着 `dispatchTool → readFile` 看下去。返回的文本经 `ChatMessage.tool` 带上调用编号，写回 `messages`，再进入下一轮。
4. 模型不再调用工具时，返回最终回答。最多循环 20 次。

第一遍可以跳过 `buildTool`、`runShell` 的实现和 [网页交互](../../common/src/main/java/com/namiagent/common/InspectorSession.java)。

从 `./nami` 进入本课时，相对文件名和命令都使用第 1 课的练习目录。下面的单课命令则使用执行命令时所在的目录。

## 练习 · 读取一份样例

按[启动说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`。从仓库根目录运行网页入口的命令是 `NAMI_INSPECTOR=true ./mvnw -pl :l01-minimal-loop -am compile exec:java`。

**本课没有路径限制，文件写入可以直接覆盖原文件，只有 shell 命令会逐条询问。** 建议从仓库根目录执行下面的练习，把启动目录切到临时目录。请提前通过环境变量设置 `API_KEY`，临时目录读不到仓库的 `.env`。

```sh
repo="$PWD"
work=$(mktemp -d)
printf '蓝鲸' > "$work/note.txt"
(cd "$work" && NAMI_INSPECTOR=false "$repo/mvnw" -f "$repo/pom.xml" \
  -pl :l01-minimal-loop -am compile exec:java -Dexec.args="只读取note.txt，告诉我文件内容。")
```

查看终端第一个 `read_file` 之后的模型请求，找到内容为「蓝鲸」的 `tool` 消息。终端出现 `[完成，共 … 步]` 后进程退出。

也可以在同一终端复用上面的目录，打开网页连续问两次。

```sh
(cd "$work" && NAMI_INSPECTOR=true "$repo/mvnw" -f "$repo/pom.xml" \
  -pl :l01-minimal-loop -am compile exec:java)
```

先发同一道读文件的题，再问「我上一题问了什么？」。展开第二题的首次请求，`messages` 里只有系统提示和第二题。点「退出课程」结束。

原课的 [`agent.py`](../../lessons/lesson-01/agent.py) 把三个工具和循环放在同一个文件里。

[Python 原课](../../lessons/lesson-01/) · [配套教程](../../docs/01-minimal-loop.md) · [下一课 · 工具系统](../l02-tools/README.md)
