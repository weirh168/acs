# Workflow Creator 规格

创造模式只产出两类东西：

1. `workflow.json`：可执行的步骤定义
2. `skill-draft.md`：用户确认后才转正的 Skill 草稿

不产出原生插件、脚本、UI 修改或 Agent Loop 修改。

## workflow.json

```json
{
  "name": "weekly-report",
  "title": "周报整理",
  "version": 1,
  "requires": {
    "tools": ["write_file"],
    "scripts": []
  },
  "steps": [
    {
      "id": "collect",
      "title": "收集材料",
      "artifacts": ["materials.md"],
      "acceptance": "素材来自用户提供的文件或可点击来源",
      "check": {"type": "file", "path": "materials.md", "min_chars": 50}
    },
    {
      "id": "draft",
      "title": "写周报",
      "artifacts": ["report.md"],
      "acceptance": "包含本周完成、问题、下周计划",
      "check": {"type": "text", "path": "report.md", "min_chars": 100, "contains": ["本周", "下周"]}
    },
    {
      "id": "review",
      "title": "独立复核",
      "artifacts": ["review.json"],
      "acceptance": "独立复核 pass",
      "check": {"type": "review", "path": "review.json"}
    }
  ]
}
```

## 支持的检查类型

| type | 字段 | 作用 |
|---|---|---|
| `file` | `path`, `min_chars` | 文件存在且有内容 |
| `text` | `path`, `min_chars`, `contains` | 文本含关键词 |
| `json` | `path`, `value_path`, `min`, `requires` | JSON 字段存在或达到最小值 |
| `fact_table` | `path` | 事实表格式与来源 |
| `article_check` | `article`, `platform`, `factual` | 调用文章自检 |
| `review` | `path` | 独立复核 JSON |
| `confirm` | `path` | 用户确认 JSON |

所有产物路径都必须留在 run 目录内，不能是绝对路径或 `..`。

`requires` 声明用到的工具和脚本；`validate --capabilities <capabilities.json>` 会对照 `capability_list` 的输出，不存在就拒绝。`capabilities.json` 由创造模式先运行 `capability_list` 保存。

## 运行

```json
{
  "source": "skills/self-media",
  "script": "workflow.py",
  "args": ["validate", "--spec", "/workspace/内容草稿/workflows/weekly-report/workflow.json", "--capabilities", "/workspace/内容草稿/workflows/weekly-report/capabilities.json"]
}
```

试跑：

```json
{
  "source": "skills/self-media",
  "script": "workflow.py",
  "args": ["start", "--run", "weekly-report-trial", "--spec", "/workspace/内容草稿/workflows/weekly-report/workflow.json", "--capabilities", "/workspace/内容草稿/workflows/weekly-report/capabilities.json", "--workdir", "/workspace/内容草稿"]
}
```

之后每一步调用 `check --run ... --step ...`。成功才 `finish`、`draft`；不成功用 `reopen` 回退修改。

## 验收

- 结构：`validate` 通过
- 试跑：真实产物逐项 `check` 通过
- 复核：需要时真实调用 `spawn_agent`，`child_run_id` 为 UUID
- 沉淀：`finish` → `draft`；草稿内含流程定义，不自动启用；转正后可 `extract` 还原

## Workflow 库

转正后的个人技能会进入 Workflow 库：

```json
{"action": "list"}
```

返回带 `workflow-spec` 的条目；读取某条：

```json
{"action": "get", "name": "weekly-report"}
```

跨会话复用时，先用 `workflow_library` 读取流程定义，再写入当前工作区并用 `workflow.py extract`/`start`；不要把旧会话的工作区路径当成一定存在。
