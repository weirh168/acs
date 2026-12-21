# 生成 ACS-6 离线激活码的兼容入口；真正的签名实现是 make-license.py。
# 签名私钥不在 App 内；客户端只保存对应公钥。
param(
    [ValidateSet("T","M","P")] [string]$Plan = "T",
    [int]$Days = 0,
    [Parameter(Mandatory=$true)] [string]$Device,
    [int]$Count = 1
)
$script = Join-Path $PSScriptRoot "make-license.py"
$python = Get-Command python -ErrorAction SilentlyContinue
if (-not $python) {
    $python = Get-Command py -ErrorAction SilentlyContinue
}
if (-not $python) {
    Write-Error "找不到 python；请安装 Python 3 并安装 cryptography，或直接运行 tools/make-license.py"
    exit 1
}
$arguments = @($script, "--plan", $Plan, "--device", $Device, "--count", "$Count")
if ($Days -gt 0) { $arguments += @("--days", "$Days") }
if ($python.Name -eq "py.exe") {
    & $python.Source -3 @arguments
} else {
    & $python.Source @arguments
}
exit $LASTEXITCODE
