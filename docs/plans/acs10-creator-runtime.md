# ACS-10 Creator Runtime

## 目标

ACS-10 单独定位为 **Creator Runtime**，不再把“完整复刻 DSH 创造模式”塞进 ACS-8/ACS-9 的 Creator Mode v1。

分三个阶段：

1. **P0：受控脚本/插件运行时**
2. **P1：预设注册与模式选择**
3. **P2：声明式 UI 插槽**

## 非目标

- 不动态加载 DEX / 原生库 / 远程 Kotlin 代码
- 不修改运行中的 Agent Loop
- 不允许插件任意注入 Compose 界面
- 不默认开放网络、宿主文件系统或系统权限
- 不做多 Agent 调度平台

## P0：受控脚本/插件运行时

### 插件包

每个插件一个目录，至少包含 `plugin.json` 和入口脚本：

```json
{
  "id": "word-count",
  "name": "字数统计",
  "version": "0.1.0",
  "runtime": "python3",
  "entry": "main.py",
  "permissions": ["workspace_read"],
  "timeout_ms": 10000,
  "description": "统计工作区文本字数"
}
```

### 运行时约束

- 只运行受支持的脚本运行时，首版使用沙箱 Python
- 每个插件独立工作目录
- 超时强制停止
- 默认不能联网；需要显式权限
- 不能访问宿主 App 私有目录
- 安装、启用、运行、卸载都有明确状态
- 插件失败不拖垮主任务，错误原样返回

### 工具接口

- `plugin_list`
- `plugin_read`
- `plugin_install`（需要用户确认）
- `plugin_run`（按权限与清单校验）
- `plugin_remove`（需要用户确认）

### P0 验收

- 一个 `echo` 插件可安装、列举、运行、卸载
- 一个 `word-count` 插件可读取工作区文本并返回结果
- 超时插件被停止
- 未授权网络/路径访问被拒绝
- 插件不包含 DEX、原生库或宿主代码加载

## P1：预设注册

`preset.json` 至少包含：

```json
{
  "id": "code-review",
  "name": "代码审查",
  "system_prompt": "优先检查错误和测试缺口",
  "allowed_tools": ["read_file", "search_files"],
  "default": false
}
```

要求：

- 预设持久化、可列举、可启用/停用
- 预设只能收窄工具集合，不能越权
- 新任务开始时可选择预设
- 不改变已有会话的历史预设
- 预设不等于多 Agent

## P2：声明式 UI 插槽

首版只支持预定义槽位，例如：

- `home.actions`
- `settings.sections`
- `chat.drawer`

插件只能提交声明式数据：

```json
{
  "slot": "home.actions",
  "id": "word-count",
  "title": "字数统计",
  "action": "plugin_run:word-count"
}
```

宿主渲染，插件不能指定任意 Composable 或广播。

## 构建

- 使用现有 `acs10` 构建变体
- 产物命名：`ACS-10-<version>-acs10.apk`
- P0/P1/P2 完成后分别做一次真机验收

## 与 ACS-8/ACS-9 的关系

- ACS-8/ACS-9 保留当前 Creator Mode v1（技能、Workflow、Workflow 库、入口和开关）
- ACS-10 才引入 Creator Runtime
- 不把插件运行时反向塞回 ACS-8/ACS-9
