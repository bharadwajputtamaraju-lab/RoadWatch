# RoadWatch — Android Auto Developer Head Unit (DHU) Launcher (CivicDrive Labs)
# Official Google Android Auto Developer Testing Workflow:
# 1. Connect your Android phone via USB with USB Debugging enabled
# 2. On phone: Android Auto -> Settings -> Developer settings -> Start head unit server
# 3. Run this script to sideload the latest APK via ADB and launch the Android Auto car screen on PC!

$ErrorActionPreference = 'Stop'
$sdkDir = "$env:LOCALAPPDATA\Android\Sdk"
$adb = Join-Path $sdkDir "platform-tools\adb.exe"
$dhu = Join-Path $sdkDir "extras\google\auto\desktop-head-unit.exe"
$apk = Join-Path $PSScriptRoot "app\build\outputs\apk\debug\app-debug.apk"

if (-not (Test-Path $adb)) {
    Write-Error "ADB not found at $adb"
    exit 1
}

Write-Host "`n[1/4] Checking connected USB Android device..." -ForegroundColor Cyan
$devices = & $adb devices
Write-Host $devices
if ($devices -notmatch "\tdevice") {
    Write-Host "`nNo authorized USB Android phone detected!" -ForegroundColor Yellow
    Write-Host "Please:"
    Write-Host "  1. Connect your phone via USB cable"
    Write-Host "  2. Enable Settings -> Developer options -> USB debugging"
    Write-Host "  3. Tap 'Allow' on the USB Debugging prompt on your phone, then re-run this script."
    exit 1
}

if (Test-Path $apk) {
    Write-Host "`n[2/4] Installing RoadWatch (com.civicdrivelabs.roadwatch) via ADB..." -ForegroundColor Cyan
    & $adb install -r $apk
} else {
    Write-Host "`n[2/4] APK not found at $apk — skipping install." -ForegroundColor Yellow
}

Write-Host "`n[3/4] Forwarding Android Auto Head Unit Server port (tcp:5277)..." -ForegroundColor Cyan
& $adb forward tcp:5277 tcp:5277

if (-not (Test-Path $dhu)) {
    Write-Error "Android Auto Desktop Head Unit not found at $dhu"
    exit 1
}

Write-Host "`n[4/4] Launching Official Android Auto Desktop Head Unit (DHU)..." -ForegroundColor Green
Write-Host "TIP: Make sure 'Start head unit server' is running in Phone -> Android Auto -> Developer settings!" -ForegroundColor Yellow
& $dhu
