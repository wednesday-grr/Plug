$ErrorActionPreference = "Stop"
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$clang = "$sdk\ndk\27.2.12479018\toolchains\llvm\prebuilt\windows-x86_64\bin\clang++.exe"
$adb = "$sdk\platform-tools\adb.exe"
$root = Split-Path $PSScriptRoot -Parent
$out = Join-Path $PSScriptRoot "build"
New-Item -ItemType Directory -Force $out | Out-Null
& $clang --target=aarch64-linux-android23 -O2 -std=c++17 -static-libstdc++ -Wall -Wextra `
    "$PSScriptRoot\beatgrid_selftest.cpp" "$root\src\main\cpp\beatgrid\beat_engine.cpp" -o "$out\beatgrid_selftest"
if ($LASTEXITCODE -ne 0) { throw "compile failed" }
& $adb push "$out\beatgrid_selftest" /data/local/tmp/ | Out-Null
& $adb shell chmod +x /data/local/tmp/beatgrid_selftest
& $adb shell /data/local/tmp/beatgrid_selftest
