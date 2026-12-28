param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^v?\d+\.\d+\.\d+(-[A-Za-z0-9._-]+)?$')]
    [string]$GeoReleaseTag,

    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[0-9a-fA-F]{64}$')]
    [string]$GeoIpSha256,

    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[0-9a-fA-F]{64}$')]
    [string]$GeoSiteSha256,

    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[0-9a-fA-F]{64}$')]
    [string]$MikanApkSha256,

    [switch]$SkipLibClash
)

$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

# Pinned MikanApp release tag and verified libbridge.so SHA-256 digests per ABI
$MikanTag = "v0.2.1-beta.1"
$PinnedLibBridgeSha256 = @{
    "arm64-v8a"   = "a0eda03b59c3e04b08071c62ba301748e704404c097addc3028588322e68519d"
    "armeabi-v7a" = "95deaea799a35a6da917cdc88cc7f259b821a1b0742acfe5f8dfeab0c3608dd"
    "x86_64"      = "44b582205b4d3e2db6807676c24a4cb885c3066949bdbd4275f8f2c39612d208"
}

function Assert-Sha256 {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string]$ExpectedHash,
        [Parameter(Mandatory = $true)][string]$Label
    )
    $actual = (Get-FileHash -Path $FilePath -Algorithm SHA256).Hash.ToLowerInvariant()
    $expected = $ExpectedHash.ToLowerInvariant()
    if ($actual -ne $expected) {
        Remove-Item -Force -ErrorAction SilentlyContinue $FilePath
        throw "SHA-256 verification failed for $Label ($FilePath): expected=$expected actual=$actual"
    }
    Write-Host "    [OK] SHA-256 verified for $Label ($($actual.Substring(0, 12))...)"
}

$RootDir = Split-Path -Parent $PSScriptRoot
$JniDir = Join-Path $RootDir "citrus-core\src\main\jniLibs"
$GeoDir = Join-Path $RootDir "app\src\main\assets\geo"
$Abis = @("arm64-v8a", "armeabi-v7a", "x86_64")
$StageDir = Join-Path $env:TEMP ("astat-fetch-" + [Guid]::NewGuid().ToString("N"))

New-Item -ItemType Directory -Force -Path $StageDir | Out-Null
New-Item -ItemType Directory -Force -Path $GeoDir | Out-Null
foreach ($abi in $Abis) {
    New-Item -ItemType Directory -Force -Path (Join-Path $JniDir $abi) | Out-Null
}

try {
    # Pin exact release tag (no floating /releases/latest)
    $GeoBase = "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/download/$GeoReleaseTag"
    $TmpGeoIp = Join-Path $StageDir "GeoIP.dat"
    $TmpGeoSite = Join-Path $StageDir "GeoSite.dat"

    Write-Host "==> Downloading GeoIP.dat & GeoSite.dat (runetfreedom @ $GeoReleaseTag)..."
    Invoke-WebRequest -Uri "$GeoBase/geoip.dat" -OutFile $TmpGeoIp
    Assert-Sha256 -FilePath $TmpGeoIp -ExpectedHash $GeoIpSha256 -Label "GeoIP.dat"

    Invoke-WebRequest -Uri "$GeoBase/geosite.dat" -OutFile $TmpGeoSite
    Assert-Sha256 -FilePath $TmpGeoSite -ExpectedHash $GeoSiteSha256 -Label "GeoSite.dat"

    Move-Item -Force -Path $TmpGeoIp -Destination (Join-Path $GeoDir "GeoIP.dat")
    Move-Item -Force -Path $TmpGeoSite -Destination (Join-Path $GeoDir "GeoSite.dat")

    $TempApk = Join-Path $StageDir "mikan-alpha-universal.apk"
    Write-Host "==> Downloading Citrus/Mihomo native libs from MikanApp $MikanTag..."
    Invoke-WebRequest -Uri "https://github.com/getmikan/MikanApp/releases/download/$MikanTag/mikan-alpha-universal.apk" `
        -OutFile $TempApk
    Assert-Sha256 -FilePath $TempApk -ExpectedHash $MikanApkSha256 -Label "mikan-alpha-universal.apk"

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $Zip = [System.IO.Compression.ZipFile]::OpenRead($TempApk)
    try {
        $libsToExtract = if ($SkipLibClash) { @("libbridge.so") } else { @("libbridge.so", "libclash.so") }
        foreach ($abi in $Abis) {
            foreach ($lib in $libsToExtract) {
                $entryPath = "lib/$abi/$lib"
                $entry = $Zip.GetEntry($entryPath)
                if ($null -eq $entry) {
                    throw "Missing entry in APK archive: $entryPath"
                }
                $tmpSo = Join-Path $StageDir "$abi-$lib"
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $tmpSo, $true)
                if ($lib -eq "libbridge.so") {
                    Assert-Sha256 -FilePath $tmpSo -ExpectedHash $PinnedLibBridgeSha256[$abi] -Label "$abi/libbridge.so"
                }
                $dest = Join-Path (Join-Path $JniDir $abi) $lib
                Move-Item -Force -Path $tmpSo -Destination $dest
                Write-Host "    Installed $entryPath -> $dest"
            }
        }
    }
    finally {
        $Zip.Dispose()
    }
}
finally {
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $StageDir
}

Write-Host "Done! Verified native libraries and Geo databases are ready."
