<#
.SYNOPSIS
    agy-mobile 开发环境自检脚本：确认新机器具备构建条件。

.DESCRIPTION
    逐项检查并给出结论（PASS / WARN / FAIL）：
      1. JDK 版本（需 17）
      2. Android SDK（platform 34 + build-tools 34）
      3. Gradle wrapper 可用
      4. 原生二进制 libagy.so 是否就位（ARM64 ELF 校验）
      5. 单元测试是否全绿
      6. 设备 ABI（接了手机才检查）

.EXAMPLE
    .\scripts\verify_handover.ps1
    .\scripts\verify_handover.ps1 -SkipTests      # 只查环境
    .\scripts\verify_handover.ps1 -Binary "<path-to-agy-android>"   # 顺便就位二进制
#>
[CmdletBinding()]
param(
    [switch]$SkipTests,
    [string]$Binary,
    [switch]$Install
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Continue"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $RepoRoot

$script:fail = 0
$script:warn = 0

function Write-Result {
    param([string]$Name, [string]$Status, [string]$Detail = "")
    $color = switch ($Status) {
        "PASS" { "Green" }
        "WARN" { "Yellow" }
        "FAIL" { "Red" }
        default { "Gray" }
    }
    Write-Host ("[{0}] {1,-26} {2}" -f $Status, $Name, $Detail) -ForegroundColor $color
    if ($Status -eq "FAIL") { $script:fail++ }
    if ($Status -eq "WARN") { $script:warn++ }
}

Write-Host "`n=== agy-mobile 开发环境自检 ===" -ForegroundColor Cyan
Write-Host "仓库: $RepoRoot`n"

# 1) JDK
try {
    $javaOut = & java -version 2>&1 | Out-String
    if ($javaOut -match '"(\d+)') {
        $major = [int]$Matches[1]
        if ($major -eq 17) { Write-Result "JDK" "PASS" "17" }
        elseif ($major -gt 17) { Write-Result "JDK" "WARN" "$major（项目按 17 配置，高版本通常可用但未验证）" }
        else { Write-Result "JDK" "FAIL" "$major（需要 17）" }
    } else { Write-Result "JDK" "FAIL" "无法解析 java -version" }
} catch { Write-Result "JDK" "FAIL" "java 不在 PATH" }

# 2) Android SDK
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME }
       elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT }
       elseif (Test-Path (Join-Path $RepoRoot "local.properties")) {
           ((Get-Content (Join-Path $RepoRoot "local.properties") | Where-Object { $_ -match '^sdk\.dir=' }) -replace '^sdk\.dir=', '' -replace '\\:', ':' -replace '\\\\', '\')
       } else { "" }

if ($sdk -and (Test-Path $sdk)) {
    $plat = Test-Path (Join-Path $sdk "platforms\android-34")
    $bt = Test-Path (Join-Path $sdk "build-tools\34.0.0")
    if ($plat -and $bt) { Write-Result "Android SDK" "PASS" "$sdk (android-34 + build-tools 34.0.0)" }
    else { Write-Result "Android SDK" "FAIL" "$sdk 缺少 platform 34 或 build-tools 34.0.0" }
} else { Write-Result "Android SDK" "FAIL" "未找到 SDK（设 ANDROID_HOME 或写 local.properties 的 sdk.dir）" }

# 3) Gradle wrapper
$wrapper = Join-Path $RepoRoot "gradlew.bat"
if (Test-Path $wrapper) { Write-Result "Gradle wrapper" "PASS" "gradlew.bat 就位" }
else { Write-Result "Gradle wrapper" "FAIL" "缺少 gradlew.bat" }

# 4) 原生二进制
if ($Binary) {
    Write-Host "`n-- 就位二进制: $Binary" -ForegroundColor Gray
    & (Join-Path $PSScriptRoot "prepare_agy_binary.ps1") -SourcePath $Binary -Force
}

$lib = Join-Path $RepoRoot "app\src\main\jniLibs\arm64-v8a\libagy.so"
if (Test-Path $lib) {
    $size = (Get-Item $lib).Length
    $hash = (Get-FileHash $lib -Algorithm SHA256).Hash
    & (Join-Path $PSScriptRoot "prepare_agy_binary.ps1") -VerifyOnly | Out-Null
    if ($LASTEXITCODE -eq 0) {
        Write-Result "libagy.so" "PASS" ("{0:N0} bytes  SHA256 {1}…" -f $size, $hash.Substring(0, 16))
    } else {
        Write-Result "libagy.so" "FAIL" "ELF/架构校验未通过"
    }
} else {
    Write-Result "libagy.so" "FAIL" "缺失 —— 先跑 .\scripts\prepare_agy_binary.ps1 -SourcePath <agy-android>"
}

# 5) 单测
if (-not $SkipTests) {
    Write-Host "`n-- 运行单测（约 1–3 分钟）" -ForegroundColor Gray
    & .\gradlew.bat :app:testDebugUnitTest --console=plain -q
    if ($LASTEXITCODE -eq 0) {
        $xmls = Get-ChildItem (Join-Path $RepoRoot "app\build\test-results\testDebugUnitTest\*.xml") -ErrorAction SilentlyContinue
        $total = 0; $bad = 0
        foreach ($f in $xmls) {
            [xml]$x = Get-Content $f.FullName
            $total += [int]$x.testsuite.tests
            $bad += [int]$x.testsuite.failures + [int]$x.testsuite.errors
        }
        Write-Result "单元测试" "PASS" ("{0} 个类 / {1} 个用例 / 失败 {2}" -f $xmls.Count, $total, $bad)
    } else {
        Write-Result "单元测试" "FAIL" "见 app\build\reports\tests\testDebugUnitTest\index.html"
    }
} else {
    Write-Result "单元测试" "WARN" "已跳过（-SkipTests）"
}

# 6) 设备
$adb = Get-Command adb -ErrorAction SilentlyContinue
if ($adb) {
    $devices = (& adb devices) 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match '\s+device$' }
    if ($devices) {
        $abi = (& adb shell getprop ro.product.cpu.abi) 2>$null
        if ("$abi".Trim() -eq "arm64-v8a") { Write-Result "测试设备" "PASS" "arm64-v8a 已连接" }
        else { Write-Result "测试设备" "FAIL" "ABI=$abi（需要 arm64-v8a 真机）" }
        if ($Install) {
            & .\gradlew.bat :app:assembleDebug --console=plain -q
            if ($LASTEXITCODE -eq 0) {
                & adb install -r "app\build\outputs\apk\debug\app-debug.apk"
                Write-Result "安装 APK" "PASS" "app-debug.apk"
            } else { Write-Result "安装 APK" "FAIL" "assembleDebug 失败" }
        }
    } else { Write-Result "测试设备" "WARN" "未连接设备（装上 ARM64 真机后重跑）" }
} else { Write-Result "测试设备" "WARN" "adb 不在 PATH" }

# 总结
Write-Host "`n=== 结论 ===" -ForegroundColor Cyan
if ($script:fail -eq 0 -and $script:warn -eq 0) {
    Write-Host "全部通过，可以开始接手。" -ForegroundColor Green
} elseif ($script:fail -eq 0) {
    Write-Host "$script:warn 项待确认（WARN 不阻塞开发，但上线前要解决）。" -ForegroundColor Yellow
} else {
    Write-Host "$script:fail 项失败 —— 先按上面的提示补齐，再读 docs\HANDOVER.md。" -ForegroundColor Red
}
exit $script:fail
