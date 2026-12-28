param(
    [string]$VkTurnDir = $(if ($env:VKTURN_BRIDGE_DIR) { $env:VKTURN_BRIDGE_DIR } else { Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) "vkturn-bridge" }),
    [string]$NdkDir = $(
        if ($env:ANDROID_NDK_HOME) { $env:ANDROID_NDK_HOME }
        elseif ($env:ANDROID_NDK_ROOT) { $env:ANDROID_NDK_ROOT }
        elseif ($env:ANDROID_HOME) { Join-Path $env:ANDROID_HOME "ndk\28.2.13676358" }
        else { Join-Path $env:LOCALAPPDATA "Android\Sdk\ndk\28.2.13676358" }
    ),
    [string]$Abis = "arm64-v8a,armeabi-v7a,x86_64"
)

$ErrorActionPreference = "Stop"
$AbiList = $Abis.Split(",") | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
$RootDir = Split-Path -Parent $PSScriptRoot
$JniDir = Join-Path $RootDir "app\src\main\jniLibs"
$Toolchain = Join-Path $NdkDir "toolchains\llvm\prebuilt\windows-x86_64\bin"

if (-not (Test-Path $Toolchain)) {
    throw "Android NDK LLVM toolchain not found at $Toolchain"
}
if (-not (Test-Path $VkTurnDir)) {
    throw "vkturn-bridge source directory not found at $VkTurnDir"
}

$AbiMap = @{
    "arm64-v8a"   = @{ GOARCH = "arm64"; GOARM = "";  CC = "aarch64-linux-android26-clang.cmd" }
    "armeabi-v7a" = @{ GOARCH = "arm";   GOARM = "7"; CC = "armv7a-linux-androideabi26-clang.cmd" }
    "x86_64"      = @{ GOARCH = "amd64"; GOARM = "";  CC = "x86_64-linux-android26-clang.cmd" }
}

Push-Location $VkTurnDir
try {
    foreach ($abi in $AbiList) {
        $cfg = $AbiMap[$abi]
        $outDir = Join-Path $JniDir $abi
        New-Item -ItemType Directory -Force -Path $outDir | Out-Null
        $outSo = Join-Path $outDir "libvkturn.so"

        Write-Host "==> Building libvkturn.so for $abi (GOARCH=$($cfg.GOARCH))..."
        $env:CGO_ENABLED = "1"
        $env:GOOS = "android"
        $env:GOARCH = $cfg.GOARCH
        if ($cfg.GOARM -ne "") { $env:GOARM = $cfg.GOARM } else { Remove-Item Env:GOARM -ErrorAction SilentlyContinue }
        $env:CC = Join-Path $Toolchain $cfg.CC
        $env:CGO_LDFLAGS = "-Wl,-z,max-page-size=16384"

        go build -buildmode=c-shared -trimpath -ldflags="-s -w -checklinkname=0" -o $outSo ./cmd/vkturn-jni
        if ($LASTEXITCODE -ne 0) {
            throw "go build failed for $abi (exit $LASTEXITCODE)"
        }
        Remove-Item -Force -ErrorAction SilentlyContinue (Join-Path $outDir "libvkturn.h")
        $len = (Get-Item $outSo).Length
        Write-Host "    Built $outSo ($len bytes)"
    }
}
finally {
    Pop-Location
    Remove-Item Env:GOARM, Env:CGO_LDFLAGS, Env:GOOS, Env:GOARCH, Env:CC, Env:CGO_ENABLED -ErrorAction SilentlyContinue
}
Write-Host "Done building isolated libvkturn.so (libclash.so / libbridge.so untouched)!"
