param(
  [string]$Apk = "",
  [string]$Adb = "",
  [string]$Serial = ""
)

$ErrorActionPreference = "Stop"
$pkg = "com.wangzan101.mika.mod.a8"
$activity = "$pkg/com.wangzan101.mika.ui.MainActivity"

# ADB 在部分 Windows 会话里会因 TEMP 权限打不开 adb.log；脚本自己准备可写目录。
$temp = Join-Path $PSScriptRoot "adb-temp"
New-Item -ItemType Directory -Force -Path $temp | Out-Null
$env:TEMP = $temp
$env:TMP = $temp

function Find-First([string[]]$paths) {
  foreach ($p in $paths) {
    if ($p -and (Test-Path -LiteralPath $p)) { return (Resolve-Path -LiteralPath $p).Path }
  }
  return $null
}

if (-not $Apk) {
  $Apk = Find-First @(
    (Join-Path $PSScriptRoot "ACS-8-3.26-arm64-auto.apk"),
    "E:\hermes-data\workspace\acs-src\app\build\outputs\apk\acs8\app-arm64-v8a-acs8.apk"
  )
}
if (-not $Apk -or -not (Test-Path -LiteralPath $Apk)) { throw "找不到 APK：请把 ACS-8-3.26-arm64-auto.apk 和本脚本放同一目录。" }

if (-not $Adb) {
  $Adb = Find-First @(
    "E:\hermes-data\tools\platform-tools-latest\platform-tools\adb.exe",
    "E:\hermes-data\tools\platform-tools-r36\platform-tools\adb.exe",
    "E:\hermes-data\tools\platform-tools-r30\platform-tools\adb.exe",
    "C:\Users\Administrator\AppData\Local\Android\Sdk\platform-tools\adb.exe",
    (Get-Command adb -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source)
  )
}
if (-not $Adb -or -not (Test-Path -LiteralPath $Adb)) { throw "找不到 adb.exe。请安装 Android Platform-Tools 或把 adb 放进 PATH。" }

Write-Host "[1/7] 连接设备..." -ForegroundColor Cyan
& $Adb start-server | Out-Null
$devices = & $Adb devices -l
if ($LASTEXITCODE -ne 0) { throw "adb 启动失败：`n$devices" }
$lines = @($devices | Where-Object { $_ -match "^\S+\s+device(\s|$)" })
if (-not $Serial) {
  $usbLine = $lines | Where-Object { $_ -match "\busb:" } | Select-Object -First 1
  $picked = if ($usbLine) { $usbLine } elseif ($lines.Count -gt 0) { $lines[0] } else { $null }
  if (-not $picked) { throw "没有处于 device 状态的手机。请打开 USB 调试并点允许调试。" }
  $Serial = ($picked -split "\s+")[0]
}
Write-Host "      设备：$Serial"

Write-Host "[2/7] 安装/更新 APK..." -ForegroundColor Cyan
$install = & $Adb -s $Serial install -r $Apk 2>&1
$installText = ($install | Out-String)
Write-Host $installText.Trim()
if ($installText -notmatch "Success") { throw "APK 安装失败。若是签名冲突，请先卸载旧版 ACS-8 再运行本脚本。" }

Write-Host "[3/7] 授予运行时权限..." -ForegroundColor Cyan
$permissions = @(
  "android.permission.READ_PHONE_STATE",
  "android.permission.CALL_PHONE",
  "android.permission.READ_CALL_LOG",
  "android.permission.ANSWER_PHONE_CALLS",
  "android.permission.RECORD_AUDIO",
  "android.permission.POST_NOTIFICATIONS"
)
foreach ($p in $permissions) {
  & $Adb -s $Serial shell pm grant $pkg $p 2>$null | Out-Null
}

Write-Host "[4/7] 清理旧 helper，确保用新口令启动..." -ForegroundColor Cyan
& $Adb -s $Serial shell am force-stop $pkg | Out-Null
& $Adb -s $Serial shell "pkill -f '${pkg}:helper' 2>/dev/null; true" | Out-Null
& $Adb -s $Serial shell "rm -f /sdcard/Android/data/$pkg/files/usb-start.sh" | Out-Null
Start-Sleep -Milliseconds 800

Write-Host "[5/7] 打开 ACS-8..." -ForegroundColor Cyan
& $Adb -s $Serial shell input keyevent 224 2>$null | Out-Null
& $Adb -s $Serial shell wm dismiss-keyguard 2>$null | Out-Null
& $Adb -s $Serial shell am start -n $activity | Out-Null
$scriptPath = "/sdcard/Android/data/$pkg/files/usb-start.sh"
$found = $false
for ($i = 0; $i -lt 25; $i++) {
  $out = & $Adb -s $Serial shell "test -f $scriptPath && echo yes" 2>$null
  if (($out | Out-String) -match "yes") { $found = $true; break }
  Start-Sleep -Milliseconds 400
}
if (-not $found) { throw "App 没有生成 usb-start.sh。请确认 ACS-8 已安装并能正常打开。" }

Write-Host "[6/7] 通过 USB 启动内置 helper..." -ForegroundColor Cyan
$startOut = & $Adb -s $Serial shell sh $scriptPath 2>&1
Write-Host (($startOut | Out-String).Trim())
Start-Sleep -Seconds 4

Write-Host "[7/7] 校验 helper 和通话待命服务..." -ForegroundColor Cyan
$helperPid = ""
for ($i = 0; $i -lt 15; $i++) {
  $helperPid = ((& $Adb -s $Serial shell "pidof ${pkg}:helper" 2>$null) | Out-String).Trim()
  if ($helperPid) { break }
  Start-Sleep -Seconds 1
}
if (-not $helperPid) { throw "helper 没有启动。请确认手机已允许 USB 调试，并重新运行本脚本。" }
$serviceReady = $false
for ($i = 0; $i -lt 15; $i++) {
  $svc = & $Adb -s $Serial shell dumpsys activity services $pkg 2>$null | Out-String
  if ($svc -match "CallStandbyService") { $serviceReady = $true; break }
  Start-Sleep -Seconds 1
}
Write-Host "      helper pid：$helperPid"
Write-Host "      CallStandbyService：$serviceReady"
if (-not $serviceReady) { throw "helper 已启动，但 CallStandbyService 还没起来。请打开一次 ACS-8，再运行本脚本。" }

Write-Host ""
Write-Host "完成：APK 和一次性 USB 助手都已就绪。" -ForegroundColor Green
Write-Host "现在可以拔掉 USB，用手机流量自动接听；helper 被杀会自动重连。"
Write-Host "手机重启后，或系统同时清掉 helper 和守夜时，再插 USB 运行一次本脚本。"
