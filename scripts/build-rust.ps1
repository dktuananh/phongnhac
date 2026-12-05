<#
.SYNOPSIS
  Build lõi Rust (musiccore) cho Android và sinh binding Kotlin.

.DESCRIPTION
  1. cargo ndk build → android/core-rust/src/main/jniLibs/<abi>/libmusiccore.so
  2. uniffi-bindgen (library mode) → android/core-rust/src/main/kotlin-generated/

.EXAMPLE
  powershell -File scripts/build-rust.ps1
  powershell -File scripts/build-rust.ps1 -DebugBuild -Abis arm64-v8a
#>
param(
    [switch]$DebugBuild,
    [string[]]$Abis = @('arm64-v8a', 'x86_64')
)

$ErrorActionPreference = 'Stop'

$root     = Split-Path -Parent $PSScriptRoot
$rustDir  = Join-Path $root 'rust'
$mainDir  = Join-Path $root 'android\core-rust\src\main'
$jniLibs  = Join-Path $mainDir 'jniLibs'
$genDir   = Join-Path $mainDir 'kotlin-generated'
$profile  = if ($DebugBuild) { 'debug' } else { 'release' }
$triples  = @{
    'arm64-v8a'   = 'aarch64-linux-android'
    'armeabi-v7a' = 'armv7-linux-androideabi'
    'x86_64'      = 'x86_64-linux-android'
    'x86'         = 'i686-linux-android'
}

function Assert-Tool($name, $hint) {
    if (-not (Get-Command $name -ErrorAction SilentlyContinue)) {
        throw "Thiếu '$name'. $hint"
    }
}

Assert-Tool 'cargo' 'Cài Rust: https://rustup.rs'
& cargo ndk --version *> $null
if ($LASTEXITCODE -ne 0) { throw "Thiếu cargo-ndk. Chạy: cargo install cargo-ndk" }

# Tìm NDK nếu chưa đặt ANDROID_NDK_HOME (lấy bản mới nhất trong SDK).
if (-not $env:ANDROID_NDK_HOME) {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $ndkRoot = Join-Path $sdk 'ndk'
    if (-not (Test-Path $ndkRoot)) {
        throw "Không thấy NDK trong $ndkRoot. Cài qua Android Studio → SDK Manager → SDK Tools → NDK (Side by side)."
    }
    $latest = Get-ChildItem $ndkRoot -Directory | Sort-Object { [version]($_.Name) } | Select-Object -Last 1
    $env:ANDROID_NDK_HOME = $latest.FullName
}
Write-Host "NDK: $env:ANDROID_NDK_HOME"

foreach ($abi in $Abis) {
    if (-not $triples.ContainsKey($abi)) { throw "ABI không hỗ trợ: $abi" }
}

Push-Location $rustDir
try {
    $cargoArgs = @('ndk')
    foreach ($abi in $Abis) { $cargoArgs += @('-t', $abi) }
    $cargoArgs += @('-o', $jniLibs, '--platform', '26', 'build', '-p', 'musiccore')
    if (-not $DebugBuild) { $cargoArgs += '--release' }

    Write-Host "==> cargo $($cargoArgs -join ' ')"
    & cargo @cargoArgs
    if ($LASTEXITCODE -ne 0) { throw "cargo ndk build thất bại" }

    $lib = Join-Path $rustDir "target\$($triples[$Abis[0]])\$profile\libmusiccore.so"
    if (-not (Test-Path $lib)) { throw "Không thấy $lib" }

    if (Test-Path $genDir) { Remove-Item -Recurse -Force $genDir }
    Write-Host "==> uniffi-bindgen generate (Kotlin) từ $lib"
    & cargo run -q -p uniffi-bindgen -- generate --library $lib --language kotlin --out-dir $genDir --no-format
    if ($LASTEXITCODE -ne 0) { throw "uniffi-bindgen thất bại" }

    # Strip bản .so trong jniLibs (bản trong target/ giữ nguyên để sinh binding).
    if (-not $DebugBuild) {
        $strip = Get-ChildItem (Join-Path $env:ANDROID_NDK_HOME 'toolchains\llvm\prebuilt') -Recurse -Filter 'llvm-strip.exe' |
            Select-Object -First 1
        if (-not $strip) { throw "Không thấy llvm-strip trong NDK" }
        Get-ChildItem $jniLibs -Recurse -Filter 'libmusiccore.so' | ForEach-Object {
            & $strip.FullName --strip-all $_.FullName
            if ($LASTEXITCODE -ne 0) { throw "llvm-strip thất bại: $($_.FullName)" }
            Write-Host ("    {0}: {1:N0} KB" -f $_.Directory.Name, ((Get-Item $_.FullName).Length / 1KB))
        }
    }
}
finally {
    Pop-Location
}

Write-Host ""
Write-Host "Xong. .so: $jniLibs"
Write-Host "      binding: $genDir"
