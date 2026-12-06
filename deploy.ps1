# Build the release APK (signed with the debug key; release runs the CPU mesh code much faster than a debuggable build); with -Install also install it on the TV and launch it.
#   .\deploy.ps1            build only
#   .\deploy.ps1 -Install   build, install on 10.0.0.149 and launch
# (ASCII only on purpose: Windows PowerShell 5.1 misreads UTF-8 scripts without a BOM.)
param([switch]$Install, [string]$Device = "10.0.0.149:5555")

$t = "C:\Users\Administrator\android-toolchain"
$env:JAVA_HOME = (Get-ChildItem $t -Directory -Filter "jdk-17*" | Select-Object -First 1).FullName
$env:ANDROID_HOME = "$t\sdk"
# Gradle needs a plain ASCII temp dir without 8.3 short names, or its loopback connection fails.
$env:TEMP = "$t\tmp"; $env:TMP = "$t\tmp"
$env:GRADLE_OPTS = "-Djava.io.tmpdir=$t\tmp -Djdk.net.unixdomain.tmpdir=$t\tmp"

Push-Location $PSScriptRoot
cmd /c "`"$t\gradle-8.7\bin\gradle.bat`" assembleRelease --console=plain -q 2>&1" | Select-String -NotMatch "deprecat"
$code = $LASTEXITCODE
if ($code -ne 0) { Pop-Location; Write-Output "BUILD FAILED"; exit 1 }
Write-Output "BUILD OK: app\build\outputs\apk\release\app-release.apk"

if ($Install) {
    $adb = "$t\sdk\platform-tools\adb.exe"
    & $adb connect $Device | Out-Null
    & $adb -s $Device install -r "app\build\outputs\apk\release\app-release.apk"
    & $adb -s $Device shell am start -n com.snellglass.tv/.MainActivity
}
Pop-Location
