<#
.SYNOPSIS
    Build BiliWave Android native Rust library (.so) and APK with unit test, LICENSE/NOTICE, and SHA-256 verification.
.DESCRIPTION
    PowerShell 5.1 compatible Android build & packaging script (G-P1-3 / G-P0-2):
      1. Reads canonical version from root `Cargo.toml` and verifies `LICENSE` & `NOTICE` exist.
      2. Compiles `crates/biliwave-ffi` via `cargo ndk` for `arm64-v8a` (plus optional `x86_64`)
         into `android/app/src/main/jniLibs/<abi>/libbiliwave_ffi.so`.
      3. Runs Gradle `:app:testDebugUnitTest` (unless `-SkipTests`) and `:app:assembleRelease` or `:app:assembleDebug`.
         - Release builds require official Release signing credentials (env vars or `android/keystore.properties`),
           unless `-AllowUnsignedRelease` is explicitly passed for local R8 dry-run verification.
      4. Inspects the built APK ZIP to assert non-empty `assets/LICENSE`, `assets/NOTICE`, and `lib/arm64-v8a/libbiliwave_ffi.so`.
      5. Copies the APK to `dist/BiliWave_<ver>_android-arm64.apk` (or debug/unsigned suffix), prints SHA-256,
         and updates `dist/SHA256SUMS.txt` via `scripts/release_checksums.ps1`.
#>
[CmdletBinding()]
param(
    [ValidateSet("release", "debug")]
    [string]$BuildType = "release",

    [string[]]$Abis = @("arm64-v8a"),

    [switch]$IncludeX86_64,

    [string]$OutputDir = "dist",

    [switch]$SkipRust,

    [switch]$SkipTests,

    [switch]$AllowUnsignedRelease,

    [switch]$SkipChecksumUpdate
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

Add-Type -AssemblyName System.IO.Compression.FileSystem

$RepoRoot = (Resolve-Path -LiteralPath (Split-Path -Parent $PSScriptRoot)).Path
$AndroidDir = Join-Path $RepoRoot "android"
$FfiManifest = Join-Path $RepoRoot "crates\biliwave-ffi\Cargo.toml"
$JniLibsDir = Join-Path $AndroidDir "app\src\main\jniLibs"
$RootCargoPath = Join-Path $RepoRoot "Cargo.toml"

# 1. Read canonical version from root Cargo.toml
$Version = ""
$inWsPkg = $false
foreach ($line in (Get-Content -LiteralPath $RootCargoPath -Encoding UTF8)) {
    $trimmed = $line.Trim()
    if ($trimmed -match '^\[(.+)\]$') {
        $inWsPkg = ($Matches[1].Trim() -eq "workspace.package")
        continue
    }
    if ($inWsPkg -and ($trimmed -match '^version\s*=\s*"([^"]+)"')) {
        $Version = $Matches[1]
        break
    }
}
if ([string]::IsNullOrWhiteSpace($Version)) {
    throw "Unable to read [workspace.package].version from $RootCargoPath"
}

foreach ($legalFile in @("LICENSE", "NOTICE")) {
    $legalPath = Join-Path $RepoRoot $legalFile
    if (-not (Test-Path -LiteralPath $legalPath) -or ((Get-Item -LiteralPath $legalPath).Length -le 0)) {
        throw "Required legal file missing or empty: $legalPath"
    }
}

$ResolvedDistDir = if ([System.IO.Path]::IsPathRooted($OutputDir)) {
    $OutputDir
} else {
    Join-Path $RepoRoot $OutputDir
}
New-Item -ItemType Directory -Path $ResolvedDistDir -Force | Out-Null

# Resolve target ABIs
$TargetAbis = New-Object System.Collections.Generic.List[string]
foreach ($abi in $Abis) {
    foreach ($part in ($abi -split ',')) {
        $clean = $part.Trim()
        if (-not [string]::IsNullOrWhiteSpace($clean) -and (-not $TargetAbis.Contains($clean))) {
            $TargetAbis.Add($clean) | Out-Null
        }
    }
}
if ($IncludeX86_64 -and (-not $TargetAbis.Contains("x86_64"))) {
    $TargetAbis.Add("x86_64") | Out-Null
}
if ($TargetAbis.Count -eq 0) {
    $TargetAbis.Add("arm64-v8a") | Out-Null
}

# 2. Build Rust FFI native libraries via cargo ndk
if (-not $SkipRust) {
    Write-Host ("[android-build] Building biliwave-ffi native libraries for: {0}" -f ($TargetAbis -join ", "))
    Push-Location $RepoRoot
    try {
        foreach ($abi in $TargetAbis) {
            Write-Host "[android-build] cargo ndk -> $abi (release)"
            & cargo ndk --manifest-path $FfiManifest -t $abi -o $JniLibsDir build --release
            if ($LASTEXITCODE -ne 0) {
                throw "cargo ndk build failed for ABI '$abi' with exit code $LASTEXITCODE"
            }
            $soPath = Join-Path (Join-Path $JniLibsDir $abi) "libbiliwave_ffi.so"
            if (-not (Test-Path -LiteralPath $soPath) -or ((Get-Item -LiteralPath $soPath).Length -le 0)) {
                throw "Expected native library not produced: $soPath"
            }
        }
    }
    finally {
        Pop-Location
    }
} else {
    Write-Host "[android-build] -SkipRust specified; verifying prebuilt libbiliwave_ffi.so exists..."
    $primarySo = Join-Path (Join-Path $JniLibsDir "arm64-v8a") "libbiliwave_ffi.so"
    if (-not (Test-Path -LiteralPath $primarySo) -or ((Get-Item -LiteralPath $primarySo).Length -le 0)) {
        throw "Prebuilt native library missing at $primarySo. Re-run without -SkipRust."
    }
}

# 3. Run Gradle JVM unit tests and assemble APK
$GradleWrapper = Join-Path $AndroidDir "gradlew.bat"
if (-not (Test-Path -LiteralPath $GradleWrapper)) {
    throw "Gradle wrapper not found: $GradleWrapper"
}

$GradleArgs = New-Object System.Collections.Generic.List[string]
if (-not $SkipTests) {
    $GradleArgs.Add(":app:testDebugUnitTest") | Out-Null
}
if ($BuildType -eq "release") {
    $GradleArgs.Add(":app:assembleRelease") | Out-Null
    if ($AllowUnsignedRelease) {
        $GradleArgs.Add("-PbiliwaveAllowUnsignedRelease=true") | Out-Null
    }
} else {
    $GradleArgs.Add(":app:assembleDebug") | Out-Null
}
$GradleArgs.Add("--no-daemon") | Out-Null

Write-Host ("[android-build] Running Gradle: .\gradlew.bat {0}" -f ($GradleArgs -join " "))
Push-Location $AndroidDir
try {
    & $GradleWrapper @GradleArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle build failed with exit code $LASTEXITCODE"
    }
}
finally {
    Pop-Location
}

# 4. Locate produced APK
$ApkOutputDir = Join-Path $AndroidDir ("app\build\outputs\apk\{0}" -f $BuildType)
$ExpectedApkCandidates = if ($BuildType -eq "release") {
    if ($AllowUnsignedRelease) {
        @(
            (Join-Path $ApkOutputDir "app-release.apk"),
            (Join-Path $ApkOutputDir "app-release-unsigned.apk")
        )
    } else {
        @((Join-Path $ApkOutputDir "app-release.apk"))
    }
} else {
    @((Join-Path $ApkOutputDir "app-debug.apk"))
}

$BuiltApkPath = $null
foreach ($candidate in $ExpectedApkCandidates) {
    if (Test-Path -LiteralPath $candidate) {
        $BuiltApkPath = (Resolve-Path -LiteralPath $candidate).Path
        break
    }
}
if (-not $BuiltApkPath) {
    throw "Built APK not found under $ApkOutputDir"
}

# 5. Verify APK contents: non-empty assets/LICENSE, assets/NOTICE, and arm64-v8a .so
$Zip = [System.IO.Compression.ZipFile]::OpenRead($BuiltApkPath)
try {
    $requiredEntries = @(
        "assets/LICENSE",
        "assets/NOTICE",
        "lib/arm64-v8a/libbiliwave_ffi.so"
    )
    foreach ($entryName in $requiredEntries) {
        $entry = $Zip.GetEntry($entryName)
        if ($null -eq $entry) {
            throw "APK verification failed: missing required entry '$entryName' in $BuiltApkPath"
        }
        if ($entry.Length -le 0) {
            throw "APK verification failed: entry '$entryName' is empty in $BuiltApkPath"
        }
    }
    $licenseEntry = $Zip.GetEntry("assets/LICENSE")
    $reader = New-Object System.IO.StreamReader($licenseEntry.Open(), [System.Text.Encoding]::UTF8)
    try {
        $licenseText = $reader.ReadToEnd()
    }
    finally {
        $reader.Dispose()
    }
    if (($licenseText -notmatch "MIT License") -or ($licenseText -notmatch "Dongyurocket")) {
        throw "APK verification failed: assets/LICENSE does not contain expected MIT License & Dongyurocket attribution."
    }
}
finally {
    $Zip.Dispose()
}

# 6. Copy to dist/ and compute SHA-256
$IsUnsignedApk = $BuiltApkPath.EndsWith("-unsigned.apk", [System.StringComparison]::OrdinalIgnoreCase)
$DestName = if ($BuildType -eq "debug") {
    "BiliWave_${Version}_android-debug.apk"
} elseif ($IsUnsignedApk) {
    "BiliWave_${Version}_android-arm64-unsigned.apk"
} else {
    "BiliWave_${Version}_android-arm64.apk"
}

$DestPath = Join-Path $ResolvedDistDir $DestName
Copy-Item -LiteralPath $BuiltApkPath -Destination $DestPath -Force

$DestInfo = Get-Item -LiteralPath $DestPath
$DestSha = (Get-FileHash -LiteralPath $DestPath -Algorithm SHA256).Hash.ToLowerInvariant()

Write-Host ""
Write-Host ("BiliWave v{0} Android ({1}) build & verification complete:" -f $Version, $BuildType)
Write-Host ("  APK      : {0}" -f $DestPath)
Write-Host ("  Size     : {0:N0} bytes ({1} MB)" -f $DestInfo.Length, ([math]::Round($DestInfo.Length / 1MB, 2)))
Write-Host ("  SHA-256  : {0}" -f $DestSha)
Write-Host "  Legal    : assets/LICENSE & assets/NOTICE verified non-empty"
Write-Host "  Native   : lib/arm64-v8a/libbiliwave_ffi.so verified"

if (-not $SkipChecksumUpdate) {
    $ChecksumsScript = Join-Path $PSScriptRoot "release_checksums.ps1"
    if (Test-Path -LiteralPath $ChecksumsScript) {
        & $ChecksumsScript -OutputDir $ResolvedDistDir -Version $Version
        if ($LASTEXITCODE -ne 0) {
            throw "release_checksums.ps1 failed with exit code $LASTEXITCODE"
        }
    }
}
exit 0
