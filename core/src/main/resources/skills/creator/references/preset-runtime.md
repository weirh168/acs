# Creator Runtime 预设登记（P1）

`preset.json` 登记一个预定义的执行方式：

```json
{
  "id": "code-review",
  "name": "代码审查",
  "system_prompt": "优先检查潜在错误和测试缺口。",
  "allowed_tools": ["read_file", "search_files"],
  "default": false
}
```

`allowed_tools` 会对照 `capability_list` 的输出做校验，不能写入不存在的工具。

## 命令

```json
{
  "source": "skills/creator",
  "script": "scripts/preset_runtime.py",
  "args": ["validate", "--file", "/workspace/presets/code-review.json", "--capabilities", "/workspace/capabilities.json"]
}
```

```json
{"args": ["save", "--file", "/workspace/presets/code-review.json"]}
{"args": ["list"]}
{"args": ["get", "--id", "code-review"]}
{"args": ["resolve", "--id", "code-review"]}
{"args": ["remove", "--id", "code-review"]}
```

`resolve` 返回系统提示词和允许工具列表；默认取 `default=true` 且未停用的预设。默认目录是全局沙箱目录 `/opt/mika/presets`。

## 当前边界

P1.5 已把登记表接到 ACS：任务开始时会读取选中的预设，把 `allowed_tools` 作为工具白名单，把 `system_prompt` 放在任务目标前；`plugins`、`workflows` 是关联信息，会随预设注入任务目标。UI 的“预设”栏可以选择、启停预设；“管理”里能勾选启用/停用。预设只收窄工具，不会放大默认能力。
