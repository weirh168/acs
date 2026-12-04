' 抖音桥的无窗口启动器:交给「启动」文件夹或计划任务调用。
' 为什么用 VBS:node 直接跑会弹一个黑框,这个脚本用 0 号窗口方式启动,不打扰人。
Option Explicit
Dim shell, fso, scriptDir, node, bridge
Set shell = CreateObject("WScript.Shell")
Set fso = CreateObject("Scripting.FileSystemObject")
scriptDir = fso.GetParentFolderName(WScript.ScriptFullName)
bridge = scriptDir & "\douyin-bridge.mjs"
node = "node"
' 端口可以用第一个参数覆盖
Dim port
port = "8788"
If WScript.Arguments.Count > 0 Then port = WScript.Arguments(0)
shell.CurrentDirectory = scriptDir
shell.Run """" & node & """ """ & bridge & """ --port " & port, 0, False
