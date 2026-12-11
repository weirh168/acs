# 语音同传（Live interpretation）

面对面实时同传：说话 → 对方语言的文字 + 可选译音；也能当外语视频的悬浮字幕。
基于百炼 realtime（`qwen3.8-livetranslate-flash-realtime`）+ CosyVoice（方言配音）。

## 这个 PR 做了什么

| 层 | 内容 |
| --- | --- |
| 引擎 | `LiveTranslate`（建链/重连/封段）、`InterpretAudio`（上行 AGC + 回声门）、`InterpretRuntime`（进程内状态机） |
| 界面 | 设置页、全屏对话板（上半屏倒转给对方）、悬浮字幕（可拖动、位置记忆）、首页两格入口、拍照翻译 |
| 模型工具 | `translate_start` / `translate_stop` / `translate_transcript`（core 端口 + 能力组入口） |
| 语言 | 29 种可出声 + 31 种仅文本，来自实测脚本，不是抄文档 |
| 方言配音 | 第二个服务 CosyVoice v3-flash：粤语 / 四川话 / 东北话 / 陕西话 / 闽南话 |
| 文案 | 48 条 × 11 语种（默认英文 + zh/ja/ko/es/ru/pt/ar/fa/in/zh-Hant） |

41 个文件，+3.7k 行。

## 真机验证过的

- 填 Key → 建会话 0.4 秒就绪；中→韩、英→中 双向都通
- 换方向（重开会话，段落不清空）
- 译音外放 + 回声门（播报时上行填零，结束后 350ms 释放）
- 悬浮字幕长按锁定后，按在字幕上会落到下面的 App（窗口 NOT_TOUCHABLE），从设置页「锁定穿透」那一行解开
- 悬浮字幕可拖动、位置跨会话保留（真机：拖动后窗口坐标 50,1739 → 87,1896，重开仍是 87,2082）
- 首页「语音同传」/「拍照翻译」两格；拍照翻译走系统相机与相册
- 方言配音合成成功并播放（`方言配音：合成成功 468571 字节`）
- 数据全程保留：`firstInstallTime` 始终 2026-12-01，`pm install -r` 原地升级

## 三个坑（都写在代码注释里了）

1. **能力组收着时只发入口工具**。没声明 `entry` 的组，模型看不见里面的工具——我第一次就漏了，语音说"帮我开同传"纹丝不动。
2. **短指令走瘦身工具表**（≤16 字的 UI 指令），不在 `SLIM_VERBS` 里的动词会被滤掉。同一个现象的第二道闸。
3. **CosyVoice 的 WebSocket 少带 `Authorization` 就是 401**，编译和文档都看不出来，只有跑起来才现形。

## 已知边界

- 官方能力表写「源语种指定：不支持」，但接口接受 `input_audio_transcription.language`；所以做成可选、默认自动，不承诺效果
- 同传的 `input_image_buffer` 是给语音翻译做上下文的，**单发图片不产生任何输出**（实测 0 事件），拍照翻译因此走看图能力而不是同传链路
- 方言配音比字幕慢半拍（要等整句译完再合成），这是链路决定的，不是延迟问题
- 回声门是软件半双工（播报时上行填零），不是硬件 AEC；外放音量很大时仍可能漏回声

## 测试

```
:app:testAcs3UnitTest --tests "*InterpretLangsTest*"   11 条
:app:testAcs3UnitTest --tests "*InterpretAudioTest*"   10 条
```

语言表的数字（29/31）与探测脚本 `tools/probe_live_translate_langs.py` 的结果绑定，改表要重跑脚本。
