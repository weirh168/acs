---
name: creator
display: 创造模式
description: 用对话把一个任务做法整理成可复用、可验收的 Workflow Skill 草稿
aliases: ["创造模式", "创建工作流", "创建Workflow", "Workflow Creator", "工作流创造器", "workflow-creator"]
terms: ["创造模式", "工作流", "Workflow", "创建", "验收", "复核", "模板"]
---
## 入口

用户说“用创造模式”“帮我创建一个工作流”“以后这类任务按这个流程做”时用本技能。目标是把一次性的做法写成可复用的 Workflow Skill，不生成原生插件、不改 ACS 界面或 Agent Loop。

## 步骤

1. 先运行 `capability_list`，看清当前可用的技能、脚本和工具；把结果保存成 `/workspace/内容草稿/workflows/<slug>/capabilities.json`。需要细节时用 `skill_read` 读对应技能；不要假设不存在的工具存在。
2. 先调用 `workflow_library action=list`（可用 `query` 过滤）查已有 Workflow；有相近的先复用或让用户确认更新，不要默认重复创建。然后把任务拆成 3–7 个有顺序的步骤：每步写清 id、标题、产物文件、验收标准。只使用 `capability_list` 里真实存在的工具和脚本。
3. 写 Workflow 草稿到 `/workspace/内容草稿/workflows/<slug>/workflow.json`。在顶层 `requires` 写明用到的 `tools` 和 `scripts`。步骤检查只能用：
   - `file`：产物存在且达到最短长度
   - `text`：产物包含指定关键词
   - `json`：JSON 产物含指定字段或数值
   - `fact_table`：事实表格式与来源检查
   - `article_check.py`：调用文章自检
   - `review`：独立复核结果
   - `confirm`：用户确认记录
4. 运行 `workflow.py validate --spec <workflow.json> --capabilities <capabilities.json>`。工具/脚本不存在或结构不通过就改，直到通过。
5. 试跑：用 `workflow.py start --run <slug>-trial --spec <workflow.json> --capabilities <capabilities.json>` 建 run，按步骤写产物并逐个 `check`；有风险的内容要 `review`，需要人工确认的节点要 `confirm`。只有真实试跑通过才继续。
6. 试跑成功后运行 `workflow.py finish` 和 `workflow.py draft`，生成 `skill-draft.md`。草稿内含 `<!-- workflow-spec -->` 流程定义；用户确认并用 `skill_save` 转正后，可用 `workflow.py extract --markdown <技能文件> --out <workflow.json> --capabilities <capabilities.json>` 还原后复用。把草稿、workflow.json 路径和试跑结果交给用户；用户明确确认后才转正，不要自动启用。
7. 转正后的 Workflow 可以用 `workflow_library action=list` 查看，用 `action=get` 读取指定条目的流程定义；跨会话优先从这里取，不要假设旧工作区还在。

## ACS-10：受控脚本插件运行时（P0）

需要创建**脚本插件**而不是 Workflow 时，使用 `skills/creator` 的 `scripts/plugin_runtime.py`：

- 插件包放在工作区，必须有 `plugin.json` 和 Python 入口
- 用 `install` 安装到插件目录，用 `list` 查看，用 `run` 执行，用 `remove` 卸载
- 默认安装到全局 `/opt/mika/plugins`，预设在任意对话中都能解析到它
- 只支持 `python3`，不加载 DEX、原生库或宿主代码
- 首版权限只接受 `workspace_read`、`workspace_write`
- 详细清单和命令见 `references/plugin-runtime.md`

仍不能用它修改 ACS 界面、Agent Loop 或把预设应用到当前任务；这些属于 ACS-10 后续阶段。

## ACS-10 P1：预设登记

用 `skills/creator` 的 `scripts/preset_runtime.py` 登记预设：

- `preset.json` 包含 id、name、system_prompt、allowed_tools、default
- 先用 `capability_list` 保存能力清单，再用 `validate --capabilities` 校验工具是否真实存在
- `save` 保存，`list` 列举，`get` 读取，`resolve` 解析系统提示词和工具列表
- 默认登记目录是 `/opt/mika/presets`；ACS 任务开始时会应用选中的预设：allowed_tools 作为工具白名单，system_prompt 和关联的 `plugins`/`workflows` 注入任务目标
- 详细说明见 `references/preset-runtime.md`

## 容易出错的地方

- 先查 `capability_list`，不要凭记忆写工具名或脚本名。
- 不生成原生插件、DLL、DEX、WebView 注入或任何修改 ACS 运行时的代码；本模式只创建 Workflow 和技能文档。
- 不跳过 `validate`；不跳过 `check`；不能把未试跑的草稿说成已验证。
- 没有真实任务素材时只能生成草稿，不能伪造试跑通过。
- `review` 必须真实调用 `spawn_agent` 并带真实 UUID `child_run_id`；工具不可用就停下，不伪造。
- 发布、付款、删除仍走用户确认；`confirm` 只能在用户明确说可以后运行。

## 怎样算办成

`workflow.json` 通过 `validate`；至少有一次真实试跑，所有必需步骤 `check` 通过，需要复核的步骤有真实 `spawn_agent` 结果；`finish` 返回 completed；生成 `skill-draft.md`；草稿未自动启用。回答里给出草稿路径、步骤清单和试跑结果。

## 什么时候停下交给用户

用户没有确认草稿时只交付草稿，不调用 `skill_save`；试跑缺少真实素材或需要发布、付款、删除时停下；`spawn_agent` 不可用就报告无法完成独立复核。
外部 Workflow 引擎可通过 `scripts/workflow_exec.py` 执行、扫描和恢复未完成 run。
备份运行时可通过 `scripts/backup_runtime.py` 创建、预览和恢复备份。
