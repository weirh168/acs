# ACS-9 鸿蒙适配说明

## 先分清两种“鸿蒙”

- **HarmonyOS 4.x（含 4.2/4.3）**：手机端仍带 AOSP 兼容层，Android 12（API 31）。
  可以安装 Android APK；ACS-8/ACS-9 这类包能直接运行。
- **HarmonyOS 5.0+ / NEXT（纯血鸿蒙）**：移除 AOSP 兼容层，原生只支持 HAP
  （ArkTS/ArkUI）。APK 不是原生可执行格式；华为官方支持页面说明，
  通过微信/华为分享/浏览器收到的 APK 由“卓易通”处理，是否可安装/可运行以卓易通为准。

因此 **ACS-9 是面向 HarmonyOS 4.x/兼容版的 Android APK 适配版**，不是 HarmonyOS 5+
的 HAP 原生应用。要在纯血鸿蒙上做成原生 ACS，需要新建 ArkTS/ArkUI 工程并重写
通话、无障碍、沙箱、模型等能力，无法由现有 Android/Kotlin 工程直接“改包”得到。

## ACS-9 的华为/HarmonyOS 适配

- 新构建 `acs9`：包名 `com.wangzan101.mika.mod.a9`，应用名 `ACS-9`，继承 ACS-8
  的正式签名、R8、会员和内置 Key。
- 增加华为系统设置包 `com.huawei.systemmanager`：通知类别跳转、应用启动管理入口。
- 增加华为权限弹窗包 `com.huawei.android.internal.app`：系统覆盖层保护。
- 华为 TTS 引擎候选：`com.huawei.hiai`、`com.huawei.hms.tts`（找不到仍回退系统默认 TTS）。
- 华为短信包候选：`com.huawei.mms`、`com.huawei.android.mms`、`com.android.mms`。
- 运行与稳定“一键修复”在华为设备上会打开“应用启动管理”页面，需手动把 ACS-9
  设为手动管理并允许自启动/后台活动。
- 修复 Android 12 上直接使用 Android 13 `RECEIVER_NOT_EXPORTED` 的问题
  （`ProactiveRuntime`、`DeviceStateWatcher` 改为按 SDK 判断）。

## 安装/设置 HarmonyOS 4.x

1. 设置 → 安全 → 更多安全设置 → 安装外部来源应用：允许微信/文件管理。
2. 如果提示纯净模式拦截：设置 → 系统和更新 → 纯净模式 → 退出。
3. 安装 ACS-9 后：设置 → 应用 → 应用启动管理 → ACS-9 → 关闭自动管理，
   开启自启动、关联启动、后台活动。
4. 电池 → 更多电池设置 → 应用耗电管理：允许后台活动/忽略电池优化。
5. 无障碍服务、悬浮窗、后台弹窗、通知权限按 App 引导开启。

## 验证边界

当前开发机是 HONOR 70（Android 14/ MagicOS），不是 HarmonyOS 设备；
ACS-9 已在该机验证签名、安装、启动、预置提醒和技能列表，但**未在真实华为 HarmonyOS
4.x 设备上验证**。到目标华为手机上需要实测通话音频、无障碍、后台保活和自启动。

纯血 HarmonyOS 5+ 若通过卓易通安装 APK，自动接听、无障碍读屏、通话音频等系统级
能力通常受限；这些能力需要原生 HAP 才能可靠实现。

## 构建

```powershell
.\gradlew.bat :app:assembleAcs9 -Pacs9Arm64
```

参考：

- [华为：HarmonyOS 5 及以上应用下载安装介绍](https://consumer.huawei.com/cn/support/content/zh-cn16061787/)
- [华为：通过华为浏览器下载安装应用（APK 拉起卓易通）](https://consumer.huawei.com/cn/support/content/zh-cn16010239/)
- [HarmonyOS 版本与 AOSP/Android 对照（维基百科）](https://zh.wikipedia.org/wiki/%E9%B8%BF%E8%92%99%E6%93%8D%E4%BD%9C%E7%B3%BB%E7%BB%9F)
