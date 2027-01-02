param(
    [Parameter(Mandatory = $false)]
    [string]$FossGolangDir = "",
    [string]$NdkDir = "$env:LOCALAPPDATA\Android\Sdk\ndk\28.2.13676358",
    [string]$Abis = "arm64-v8a,armeabi-v7a,x86_64"
)

if ([string]::IsNullOrWhiteSpace($FossGolangDir)) {
    throw "Pass -FossGolangDir pointing to MikanApp/core/src/foss/golang configured with Citrus-WebRTC"
}

$ErrorActionPreference = "Stop"
$TunGo = Join-Path (Split-Path -Parent (Split-Path -Parent $FossGolangDir)) "main\golang\native\tun.go"
if (Test-Path $TunGo) {
    $tunText = Get-Content -Raw $TunGo
    if ($tunText -notmatch "func startTun\(fd C\.int,\s*stack,\s*gateway,\s*portal,\s*dns C\.c_string,\s*callback unsafe\.Pointer\)") {
        throw "ABI mismatch guard: $TunGo startTun must use the 6-arg signature matching prebuilt libbridge.so (fd, stack, gateway, portal, dns, callback) — otherwise calling startTun segfaults dereferencing callback as C.c_string congestion."
    }
}
$AbiList = $Abis.Split(",") | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
$RootDir = Split-Path -Parent $PSScriptRoot
$JniDir = Join-Path $RootDir "citrus-core\src\main\jniLibs"
$Toolchain = Join-Path $NdkDir "toolchains\llvm\prebuilt\windows-x86_64\bin"

if (-not (Test-Path $Toolchain)) {
    throw "Android NDK LLVM toolchain not found at $Toolchain"
}

$AbiMap = @{
    "arm64-v8a"   = @{ GOARCH = "arm64"; GOARM = "";  CC = "aarch64-linux-android26-clang.cmd" }
    "armeabi-v7a" = @{ GOARCH = "arm";   GOARM = "7"; CC = "armv7a-linux-androideabi26-clang.cmd" }
    "x86_64"      = @{ GOARCH = "amd64"; GOARM = "";  CC = "x86_64-linux-android26-clang.cmd" }
}

Push-Location $FossGolangDir
try {
    foreach ($abi in $AbiList) {
        $cfg = $AbiMap[$abi]
        $outDir = Join-Path $JniDir $abi
        New-Item -ItemType Directory -Force -Path $outDir | Out-Null
        $outSo = Join-Path $outDir "libclash.so"

        Write-Host "==> Building libclash.so for $abi (GOARCH=$($cfg.GOARCH))..."
        $env:CGO_ENABLED = "1"
        $env:GOOS = "android"
        $env:GOARCH = $cfg.GOARCH
        if ($cfg.GOARM -ne "") { $env:GOARM = $cfg.GOARM } else { Remove-Item Env:GOARM -ErrorAction SilentlyContinue }
        $env:CC = Join-Path $Toolchain $cfg.CC
        $env:CGO_LDFLAGS = "-Wl,-z,max-page-size=16384"

        go build -buildmode=c-shared -tags "foss,with_gvisor,cmfa" -trimpath `
            -ldflags="-s -w -checklinkname=0 -X 'github.com/metacubex/mihomo/constant.Version=v1.0.0-beta.5-webrtc'" `
            -o $outSo cfa/native
        if ($LASTEXITCODE -ne 0) {
            throw "go build failed for $abi (exit $LASTEXITCODE)"
        }
        $hFile = Join-Path $outDir "libclash.h"
        Remove-Item -Force -ErrorAction SilentlyContinue $hFile
        $len = (Get-Item $outSo).Length
        Write-Host "    Built $outSo ($len bytes)"
    }
}
finally {
    Pop-Location
    Remove-Item Env:GOARM, Env:CGO_LDFLAGS -ErrorAction SilentlyContinue
}
Write-Host "Done building native WebRTC libclash.so!"
