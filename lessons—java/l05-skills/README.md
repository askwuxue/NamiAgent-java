# 第 5 课 · 技能说明什么时候交给模型

第 4 课会恢复旧对话。本课在启动时刷新系统提示，加入项目说明和技能目录。**模型先看到技能简介，调用 `load_skill` 后才得到正文。**

## 从 main 跟一次技能加载

1. [Agent.main](src/main/java/com/namiagent/lesson05/Agent.java) 创建 [SkillsManager](src/main/java/com/namiagent/lesson05/SkillsManager.java)，调用 `registerTool` 注册 `load_skill`。
2. 跟到 `loadMessages → buildSystem`。即使恢复了旧会话，也会更新第一条系统消息。`projectNotes` 读取工作区 `AGENTS.md` 的前 3,000 字符，`skillsSection → discover` 产生技能目录。缺少 `description` 的技能会跳过。
3. 在 `run → handleCall` 看到模型请求后，回到 `SkillsManager.loadSkill`。它把正文作为以 `[skill]` 开头的工具结果返回。

只需补看两处变化。[Context.clearOldToolResults](src/main/java/com/namiagent/lesson05/Context.java) 跳过技能结果，[PermissionManager](src/main/java/com/namiagent/lesson05/PermissionManager.java) 禁止 `write_file` 改写技能目录。可跳过 [ToolRegistry](src/main/java/com/namiagent/lesson05/ToolRegistry.java) 和上课的摘要算法。

## 练习 · 在两次请求之间找出正文

按[启动说明](../../README.md#java-lessons)准备 Java 21 和 `API_KEY`，从仓库根目录执行。这里把练习文件和会话记录分开，显式开启网页。

```sh
work=$(mktemp -d)
state=$(mktemp -d)
printf '请用中文回答。\n' > "$work/AGENTS.md"
mkdir -p "$work/skills/card"
cat > "$work/skills/card/SKILL.md" <<'SKILL'
---
name: card
description: 生成动物名片
---
第一行用「海洋馆」作为标题，第二行写动物名。
SKILL
NAMI_WORKSPACE="$work" NAMI_STATE_DIR="$state" NAMI_INSPECTOR=true \
  ./mvnw -pl :l05-skills -am compile exec:java
```

> 请调用 load_skill 加载 card，给蓝鲸做一张动物名片。不要读写其他文件。

先看首次请求的系统消息，能找到「生成动物名片」。再看工具返回后的请求，`messages` 中新增的 `tool` 消息里才会出现「海洋馆」。点「退出课程」结束。

原课的 [`skills.py`](../../lessons/lesson-05/skills.py) 先列出技能简介，再按需读取正文。

[Python 原课](../../lessons/lesson-05/) · [配套教程](../../docs/05-skills.md) · [下一课 · 聊天渠道](../l06-chat-apps/README.md)
