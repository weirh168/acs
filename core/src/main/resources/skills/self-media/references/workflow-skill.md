# Workflow Skill（先试点 self-media）

Workflow Skill 把“技能”从一份提示词升级为**有顺序、有验收、可复核、可沉淀**的流程。首个试点是 self-media 的自媒体内容链路：

```text
雷达 → ContentBrief → 事实表 → 文章 → article_check → 独立复核 → 发布确认
```

模板和事实仍按 `references/toutiao-templates.md`、`references/fact-check.md`；Workflow 只负责流程和验收，不替代它们。

## 文件位置

- 流程定义：`data/workflow.json`
- 运行脚本：`scripts/workflow.py`
- 每次运行的目录：`/workspace/内容草稿/workflows/<run>/`

## 通用 workflow.json

`workflow.py` 不只识别 self-media 的固定步骤。任意 Workflow 都可以在步骤里写 `check`，支持：

| check.type | 字段 | 验收 |
|---|---|---|
| `file` | `path`, `min_chars` | 文件存在且有内容 |
| `text` | `path`, `min_chars`, `contains` | 文本含关键词 |
| `json` | `path`, `value_path`, `min`, `requires` | JSON 字段存在或达到最小值 |
| `fact_table` | `path` | 事实表格式与来源 |
| `article_check` | `article`, `platform`, `factual` | 调用 `article_check.py` |
| `review` | `path` | 独立复核 JSON |
| `confirm` | `path` | 用户确认 JSON |

`workflow.py start --spec <workflow.json>` 会把 spec 复制进 run 目录；`--spec` 不传时默认用 self-media 的流程。先运行 `workflow.py validate --spec <workflow.json>` 做结构检查；有 `requires` 时加 `--capabilities`；试跑时每个 `check` 都按 spec 里的 `check` 执行。

创造模式生成的 spec 模板见创造模式技能里的 workflow-creator 规格文件。

## 能力绑定校验

spec 可以写：

```json
{
  "requires": {
    "tools": ["read_file", "write_file"],
    "scripts": [{"source": "skills/self-media", "script": "scripts/workflow.py"}]
  }
}
```

先运行 `capability_list` 并把结果保存成文件，再运行：

```bash
workflow.py validate --spec workflow.json --capabilities capabilities.json
```

不存在的工具或不可运行脚本会被拒绝；`start` 也可以带 `--capabilities`，但通常先 `validate` 即可。

`draft` 生成的 `skill-draft.md` 会把完整 spec 放在 `<!-- workflow-spec -->` 标记后的 JSON 块里。用户确认并用 `skill_save` 保存后，可用 `workflow.py extract --markdown <技能文件> --out <workflow.json> --capabilities <capabilities.json>` 还原 spec，再作为 Workflow 库条目使用。

转正后的条目可以用 `workflow_library action=list` 查看，`action=get` 读取；这是跨会话复用 Workflow 的入口。

## 启动

```json
{
  "source": "skills/self-media",
  "script": "scripts/workflow.py",
  "args": ["start", "--run", "20261219-toutiao-ai", "--platform", "toutiao", "--workdir", "/workspace/内容草稿"]
}
```

可选 `--factual`：事实型文章让 `article_check` 要求至少 2 个可点击来源；纯方法稿不加。`--run` 只能用字母、数字、点、下划线、短横线。

## 阶段与产物

所有产物放在 `/workspace/内容草稿/workflows/<run>/`：

| 步骤 | 产物 | 验收 |
|---|---|---|
| radar | `radar.json` | `summary.items > 0`，保留来源和失败源 |
| brief | `content-brief.md` | 有来源、事实和内容结构 |
| fact_table | `fact-table.md` | 已核实事实有可点击来源；没有来源写待核实 |
| article | `article.md` | 标题、导语、3–6 个小节、结尾 |
| article_check | `article-check.json` | `article_check.py` 返回 `ok=true` |
| review | `review.json` | 独立复核，`verdict=pass`，`issues=[]` |
| publish_confirmation | `publish-confirmation.json` | 用户明确确认；可选 |

每完成一步才运行下一次 `check`：

```json
{
  "source": "skills/self-media",
  "script": "scripts/workflow.py",
  "args": ["check", "--run", "20261219-toutiao-ai", "--step", "radar", "--workdir", "/workspace/内容草稿"]
}
```

`check` 会拒绝跳步、拒绝未通过的 article_check；失败时先改产物，再重跑。

复核不通过时不能硬改 `review.json` 冒充通过；用 `reopen` 退回上游重新检查：

```json
{
  "source": "skills/self-media",
  "script": "scripts/workflow.py",
  "args": ["reopen", "--run", "20261219-toutiao-ai", "--to", "article_check", "--reason", "复核不通过：标题夸大", "--workdir", "/workspace/内容草稿"]
}
```

`reopen` 会把目标步骤及之后的步骤退回 pending，删除旧的 `article-check.json`/`publish-confirmation.json`，并把旧 `review.json` 归档为 `review-failed-<时间>.json`。修改后按顺序重新 `check`。

## 独立复核（P1）

1. 运行 `workflow.py review-request --run <run>` 生成 `review-request.md`。
2. 用 `spawn_agent`（独立上下文、只读）读取该文件，按请求返回 JSON：`reviewer`、`child_run_id`、`verdict`、`checked`、`issues`；`child_run_id` 必须取 `spawn_agent` 结果里的真实 `childRunId`（UUID）。
3. 把 JSON 写成文件，运行 `workflow.py record-review --run <run> --file <path>`。
4. 运行 `check --step review`。

`reviewer` 不能写 `self/author/writer`；作者不能自审。`spawn_agent` 复核必须带 UUID 形式的 `child_run_id`，用于追溯独立上下文。`spawn_agent` 工具不可用时必须停下来说明“无法完成独立复核”，不能自己写一份 `pass` 冒充。独立复核只检查事实、标题兑现、夸大和结构，不替代 `article_check`。

## 人工确认（P1）

用户明确说“可以发布/发吧”后，才运行：

```json
{
  "source": "skills/self-media",
  "script": "scripts/workflow.py",
  "args": ["confirm", "--run", "20261219-toutiao-ai", "--confirmed-by", "user", "--quote", "用户原话", "--workdir", "/workspace/内容草稿"]
}
```

然后 `check --step publish_confirmation`。这只是记录确认；真正的发布工具仍受发布前确认约束。付款、删除同样沿用现有确认关卡。

## 结束与沉淀（P2）

1. `workflow.py finish --run <run>` 汇总必需步骤；`publish_confirmation` 可选。
2. `workflow.py draft --run <run>` 生成 `skill-draft.md`，**不会自动启用**。
3. 用户确认草稿后，才用 `skill_save` 转正；没有确认就只保留草稿。

ACS 原有的 `SkillDrafter` 也会在成功任务后自动起草待确认技能；`draft` 只是给 Workflow 额外一份可读草稿。两者都不自动启用。

## 非目标

- 不调度 Hermes、Codex、OpenCode 等外部 Harness
- 不做多 Agent 团队/组织权限
- 不让作者自审、不跳步、不自动发布
- 不把运行脚本当成模型：脚本只验收，不判断内容好坏；独立复核才判断
