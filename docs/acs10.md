# ACS-10 新版本说明

ACS-10 是 ACS-9 的下一版 Android APK，包名 `com.wangzan101.mika.mod.a10`，
应用名 `ACS-10`，版本 `3.26-acs10`。它继承 ACS-9 的华为/HarmonyOS 4.x 适配、
ACS-8 的全部功能和正式签名。

## 关于“纯血鸿蒙原生版”

直接把 Android APK 改包、改名或改版本号，**不能**变成 HarmonyOS 5.0+/NEXT 的
原生应用。纯血鸿蒙移除了 AOSP/Android 运行时，只识别 HAP（ArkTS/ArkUI）；
一个 APK 无论包名、签名、版本号怎么改，都无法由纯血鸿蒙原生运行。

因此 ACS-10 的准确定位是：

- HarmonyOS 4.x / 兼容版：可直接安装 APK；
- HarmonyOS 5+ / NEXT：只能通过卓易通等 Android 兼容容器，且自动接听、无障碍、
  通话音频等系统级能力不能保证；真正的纯血鸿蒙版本必须另行开发 HAP。

如果只改包并把 APK 标成“纯血鸿蒙原生版”，结果会是：纯血设备装不上，或只能经
卓易通运行，属于错误标注。本项目不这样标注。

## 构建

```powershell
.\gradlew.bat :app:assembleAcs10 -Pacs10Arm64
```
