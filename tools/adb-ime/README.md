# 独立小工具：不参与 ACS 的 Gradle 构建（根 settings 不 include 它）。
#
# 为什么需要它：ACS 的无障碍服务看不到自己的界面，而 `adb shell input text` 对中文/全角
# 会直接抛 NPE（系统实现只走 KeyCharacterMap）。这个输入法只做一件事——收到广播后把
# UTF-8 文本通过 commitText 提交到当前输入框，供自动化填中文用。
#
# 构建（在仓库根用同一个 wrapper，项目目录指向本目录）：
#   cd tools/adb-ime
#   ..\..\gradlew.bat :app:assembleDebug -Porg.gradle.java.installations.paths=<JDK17>,<JDK21>
# 产物：app/build/outputs/apk/debug/app-debug.apk
#
# 安装与启用（--user 0 不能省，这台荣耀有工作资料/分身用户）：
#   adb install -r app-debug.apk
#   adb shell ime enable --user 0 com.wangzan101.adbime/.AdbIme
#   adb shell ime set    --user 0 com.wangzan101.adbime/.AdbIme
#
# 提交文字：
#   adb shell am broadcast -a ADB_INPUT_TEXT  --es msg '用语音朗读通知主人吃药了！'
#   adb shell am broadcast -a ADB_INPUT_CLEAR
#   adb shell am broadcast -a ADB_INPUT_ENTER
#
# 用完切回用户自己的输入法（以百度为例）：
#   adb shell ime set --user 0 com.baidu.input_hihonor/com.baidu.input_honor.ImeService
#
# 卸载：
#   adb shell pm uninstall com.wangzan101.adbime
