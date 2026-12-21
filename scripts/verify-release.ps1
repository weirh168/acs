param(
    [string]$Device = "AMHV022706000322",
    [string]$Adb = "adb",
    [string]$Version = "3.26-acs10"
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    if (git status --porcelain) { throw "working tree is not clean" }
    $env:JAVA_TOOL_OPTIONS = "-Dfile.encoding=UTF-8"
    & .\gradlew.bat :core:test --console=plain
    if ($LASTEXITCODE -ne 0) { throw "core tests failed" }
    & .\gradlew.bat :app:assembleAcs10 -Pacs10Arm64 --console=plain
    if ($LASTEXITCODE -ne 0) { throw "release build failed" }
    $apk = "app\build\outputs\apk\acs10\app-arm64-v8a-acs10.apk"
    $dist = "..\dist\ACS-10-$Version.apk"
    Copy-Item $apk $dist -Force
    $hash = (Get-FileHash $dist -Algorithm SHA256).Hash
    "$hash  ACS-10-$Version.apk" | Set-Content "..\dist\ACS-10-$Version.sha256" -Encoding ascii
    & $Adb -s $Device install -r $dist
    if ($LASTEXITCODE -ne 0) { throw "device install failed" }
    git tag -f -a "v$Version" -m "ACS-10 $Version release"
    Write-Output "release $Version verified: $hash"
} finally {
    Pop-Location
}
