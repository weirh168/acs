# Creator Runtime 脚本插件

ACS-10 的第一阶段：受控 Python 脚本/插件运行时。它只执行 `plugin.json` 声明的 Python 入口，不加载 DEX、原生库或宿主代码。

## 插件包

```text
echo/
├── plugin.json
└── main.py
```

`plugin.json`：

```json
{
  "id": "echo",
  "name": "Echo",
  "version": "0.1.0",
  "runtime": "python3",
  "entry": "main.py",
  "permissions": ["workspace_read"],
  "timeout_ms": 3000,
  "description": "回显参数"
}
```

首版支持的权限只有 `workspace_read`、`workspace_write`；遇到其他权限会拒绝安装。插件运行在 ACS 沙箱内，工作目录是插件的 `work/`，不能访问宿主 App 私有目录。

## 运行方式

使用 `run_bundled_script`：

```json
{
  "source": "skills/creator",
  "script": "scripts/plugin_runtime.py",
  "args": ["install", "--package", "/workspace/plugins/echo"]
}
```

```json
{"args": ["list"]}
```

```json
{"args": ["run", "--name", "echo", "hello"]}
```

```json
{"args": ["remove", "--name", "echo"]}
```

需要换插件根目录时加 `--home /workspace/...`。默认根目录是全局 `/opt/mika/plugins`，因此不同对话和预设可以引用同一个插件。

## 边界

- 只运行 `python3` 脚本
- 不加载原生库、DEX 或远程代码
- 入口和清单验证通过才安装
- 超时由运行时强制停止
- 权限目前是清单级声明；沙箱是安全边界
- 插件的预设注册、UI 插槽属于后续阶段

## 声明式 UI 插槽（P2）

插件目录可以放一个 `ui.json`：

```json
{
  "slot": "home.actions",
  "id": "echo",
  "title": "Echo 插件",
  "subtitle": "让助手运行 Echo 脚本",
  "action": "prompt:请运行 echo 插件并回报输出"
}
```

首版只支持 `home.actions` 槽位，`action` 只支持 `prompt:`：宿主把文本填进输入框，由用户确认发送。插件不能提交 Composable、原生代码或任意 Android Intent。

客户端 UI API v1 支持一次提交多项，`schema` 可选：

```json
{
  "schema": "acs-ui/1",
  "items": [
    {"slot": "composer.chips", "id": "echo-chip", "title": "Echo", "action": "prompt:请运行 echo 插件"}
  ]
}
```

槽位固定为 `home.actions`、`composer.chips`、`settings.sections`、`detail.sections`；
插件仍然只能提交声明式数据，不能提交 React/Composable 或任意代码。

## 自定义工具

`plugin.json` 可以声明 `tools`：

```json
{
  "tools": [{
    "name": "summary",
    "description": "Summarize text",
    "input_schema": {
      "type": "object",
      "properties": {"text": {"type": "string", "description": "Text to summarize"}},
      "required": ["text"]
    },
    "timeout_ms": 5000
  }]
}
```

宿主在任务开始时读取 `/opt/mika/plugins/*/plugin.json`，把每个工具注册成
`plugin_<插件id>_<工具名>`。模型调用时宿主只运行沙箱里的
`plugin_runtime.py run --name <id> --tool <tool> --args-json <json>`，
插件代码仍在 Python 沙箱中，不加载进 App 或 Agent Loop。

## 生命周期和热更新

- `install` 成功后触发插件的 `activate` 钩子
- `remove` 前触发 `deactivate` 钩子
- `hook --name <id> --event <event>` 可手动触发钩子
- `tool_before` / `tool_after` 会在每次 Agent 工具调用前后派发，参数通过
  `ACS_TOOL_NAME` / `ACS_TOOL_ARGS` 提供；插件只读观察，不能改变工具参数或结果
- 宿主每次刷新 UI/开始任务都会重新读取 manifest，文件更新后下一次读取生效，不需要杀进程

## 宿主 API（v1）

插件运行时设置这些只读环境变量，插件可在 Python 中用 `os.environ` 读取：

```text
ACS_HOST_API=1
ACS_HOST_API_VERSION=1
ACS_PLUGIN_ID
ACS_PLUGIN_HOME
ACS_WORKSPACE
ACS_EVENT               activate / deactivate / run
ACS_TOOL_NAME           仅自定义工具调用
ACS_TOOL_ARGS           仅自定义工具调用，JSON 字符串
ACS_PLUGIN_RUNTIME      当前 plugin_runtime.py 的绝对路径
```

首版 API 是只读上下文和工具参数，不开放任意宿主对象、Android Intent、网络或原生调用。

## Host Plugin Protocol v1

`plugin.json` 可以增加：

```json
{
  "host": {
    "protocol": "acs-host/1",
    "prompts": ["这个插件的系统级提示片段"],
    "services": [{"name": "echo-service", "description": "只读声明"}]
  }
}
```

预设设置 `"compose_host": true` 时，会把预设 `plugins` 中关联 Host 插件的
提示片段加入系统提示词，并把它们的自定义工具合并进 `allowed_tools`；
没有显式 `compose_host` 时保持原来的严格白名单。

Host `services` 可以进一步声明方法：

```json
{
  "services": [{"name": "echo-service", "methods": [
    {"name": "ping", "description": "Ping", "input_schema": {"type": "object", "properties": {}}}
  ]}]
}
```

宿主把它注册为 `plugin_<id>_<service>_<method>` 工具，执行时调用
`plugin_runtime.py host --name <id> --service <service> --method <method> --args-json <json>`；
插件入口通过 `ACS_HOST_SERVICE` / `ACS_HOST_METHOD` / `ACS_HOST_ARGS` 读取请求。
