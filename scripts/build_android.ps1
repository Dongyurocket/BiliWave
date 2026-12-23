<#
.SYNOPSIS
    Build BiliWave Android native Rust library (.so) and APK with unit test, LICENSE/NOTICE, and SHA-256 verification.
.DESCRIPTION
    PowerShell 5.1 compatible Android build & packaging script (G-P1-3 / G-P0-2 / WA-11):
      1. Reads canonical version from root `Cargo.toml` and verifies `LICENSE` & `NOTICE` exist.
      2. Compiles `crates/biliwave-ffi` via `cargo ndk` into
         `android/app/src/main/jniLibs/<abi>/libbiliwave_ffi.so`
         (defaults: `debug` -> `arm64-v8a, x86_64` matching `build.gradle.kts`;
          `release` -> `arm64-v8a`, plus `x86_64` with `-IncludeX86_64`).
         Verifies every requested ABI `.so` is freshly built and embeds the canonical version string.
      3. Runs `uniffi-bindgen` against the host `biliwave-ffi` cdylib (unless `-SkipBindgen`)
         to keep `android/app/src/main/java/uniffi/biliwave_ffi/biliwave_ffi.kt` synchronized
         with `crates/biliwave-ffi` (use `-CheckBindgenOnly` to fail on drift without overwriting).
      4. Runs Gradle `:app:testDebugUnitTest` (unless `-SkipTests`) and `:app:assembleRelease` or `:app:assembleDebug`.
         - Release builds require official Release signing credentials (env vars or `android/keystore.properties`),
           unless `-AllowUnsignedRelease` is explicitly passed for local R8 dry-run verification.
      5. Inspects the built APK ZIP to assert non-empty `assets/LICENSE`, `assets/NOTICE`,
         and all expected ABI `lib/<abi>/libbiliwave_ffi.so` entries.
      6. Copies the APK to `dist/BiliWave_<ver>_android-arm64.apk` (or debug/unsigned suffix), prints SHA-256,
         and updates `dist/SHA256SUMS.txt` via `scripts/release_checksums.ps1`.
#>
[CmdletBinding()]
param(
    [ValidateSet("release", "debug")]
    [string]$BuildType = "release",

    [string[]]$Abis = @(),

    [switch]$IncludeX86_64,

    [string]$OutputDir = "dist",

    [switch]$SkipRust,

    [switch]$SkipBindgen,

    [switch]$CheckBindgenOnly,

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
$KotlinBindingsPath = Join-Path $AndroidDir "app\src\main\java\uniffi\biliwave_ffi\biliwave_ffi.kt"
$RootCargoPath = Join-Path $RepoRoot "Cargo.toml"

function Test-SoEmbeddedCoreVersion {
    param(
        [Parameter(Mandatory = $true)][string]$SoPath,
        [Parameter(Mandatory = $true)][string]$ExpectedVersion
    )
    if (-not (Test-Path -LiteralPath $SoPath)) {
        throw "Native library missing: $SoPath"
    }
    $soItem = Get-Item -LiteralPath $SoPath
    if ($soItem.Length -le 0) {
        throw "Native library is empty: $SoPath"
    }
    $expectedMarker = "biliwave-core $ExpectedVersion (UniFFI + rustls-tls)"
    $bytes = [System.IO.File]::ReadAllBytes($SoPath)
    $ascii = [System.Text.Encoding]::ASCII.GetString($bytes)
    if (-not $ascii.Contains($expectedMarker)) {
        $foundMatch = [regex]::Match($ascii, 'biliwave-core [0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)? \(UniFFI \+ rustls-tls\)')
        $foundDesc = if ($foundMatch.Success) { $foundMatch.Value } else { "<not found>" }
        throw ("Native library version mismatch in {0}: found '{1}', expected '{2}'. Re-run without -SkipRust." -f $SoPath, $foundDesc, $expectedMarker)
    }
}

function Resolve-CargoTargetDir {
    param([Parameter(Mandatory = $true)][string]$BaseDir)
    $envDir = $env:CARGO_TARGET_DIR
    if (-not [string]::IsNullOrWhiteSpace($envDir)) {
        if ([System.IO.Path]::IsPathRooted($envDir)) {
            return $envDir
        }
        return (Join-Path $BaseDir $envDir)
    }
    return (Join-Path $BaseDir "target")
}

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

# Resolve target ABIs (WA-11: debug defaults to arm64-v8a + x86_64 matching build.gradle.kts)
$RequestedAbis = if ($PSBoundParameters.ContainsKey("Abis") -and $Abis -and $Abis.Count -gt 0) {
    $Abis
} elseif ($BuildType -eq "debug") {
    @("arm64-v8a", "x86_64")
} else {
    @("arm64-v8a")
}

$TargetAbis = New-Object System.Collections.Generic.List[string]
foreach ($abi in $RequestedAbis) {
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
    if ($BuildType -eq "debug") {
        $TargetAbis.Add("arm64-v8a") | Out-Null
        $TargetAbis.Add("x86_64") | Out-Null
    } else {
        $TargetAbis.Add("arm64-v8a") | Out-Null
    }
}

# 2. Build Rust FFI native libraries via cargo ndk
if (-not $SkipRust) {
    Write-Host ("[android-build] Building biliwave-ffi native libraries for: {0}" -f ($TargetAbis -join ", "))
    Push-Location $RepoRoot
    try {
        foreach ($abi in $TargetAbis) {
            $soPath = Join-Path (Join-Path $JniLibsDir $abi) "libbiliwave_ffi.so"
            $buildStartUtc = [DateTime]::UtcNow.AddSeconds(-2)
            Write-Host "[android-build] cargo ndk -> $abi (release)"
            & cargo ndk --manifest-path $FfiManifest -t $abi -o $JniLibsDir build --release
            if ($LASTEXITCODE -ne 0) {
                throw "cargo ndk build failed for ABI '$abi' with exit code $LASTEXITCODE"
            }
            if (-not (Test-Path -LiteralPath $soPath)) {
                throw "Expected native library not produced: $soPath"
            }
            $soItem = Get-Item -LiteralPath $soPath
            if ($soItem.Length -le 0) {
                throw "Produced native library is empty: $soPath"
            }
            if ($soItem.LastWriteTimeUtc -lt $buildStartUtc) {
                throw "Native library '$soPath' timestamp ($($soItem.LastWriteTimeUtc.ToString('o'))) predates this build; refusing stale artifact."
            }
            Test-SoEmbeddedCoreVersion -SoPath $soPath -ExpectedVersion $Version
            Write-Host ("[android-build] Verified fresh .so ({0}, {1:N0} bytes, core {2})" -f $abi, $soItem.Length, $Version)
        }
    }
    finally {
        Pop-Location
    }
} else {
    Write-Host ("[android-build] -SkipRust specified; verifying prebuilt libbiliwave_ffi.so for: {0}" -f ($TargetAbis -join ", "))
    foreach ($abi in $TargetAbis) {
        $prebuiltSo = Join-Path (Join-Path $JniLibsDir $abi) "libbiliwave_ffi.so"
        Test-SoEmbeddedCoreVersion -SoPath $prebuiltSo -ExpectedVersion $Version
    }
}

# 2.5. Synchronize / verify UniFFI Kotlin bindings (WA-11)
if (-not $SkipBindgen) {
    Write-Host "[android-build] Checking UniFFI Kotlin bindings via uniffi-bindgen..."
    $tmpBindgenDir = Join-Path ([System.IO.Path]::GetTempPath()) ("biliwave-uniffi-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tmpBindgenDir -Force | Out-Null
    Push-Location $RepoRoot
    try {
        & cargo build -p biliwave-ffi --lib
        if ($LASTEXITCODE -ne 0) {
            throw "Failed to build host biliwave-ffi cdylib for uniffi-bindgen (exit code $LASTEXITCODE)"
        }
        $cargoTargetDir = Resolve-CargoTargetDir -BaseDir $RepoRoot
        $hostLibCandidates = @(
            (Join-Path $cargoTargetDir "debug\biliwave_ffi.dll"),
            (Join-Path $cargoTargetDir "debug\libbiliwave_ffi.so"),
            (Join-Path $cargoTargetDir "debug\libbiliwave_ffi.dylib")
        )
        $hostLibPath = $null
        foreach ($cand in $hostLibCandidates) {
            if (Test-Path -LiteralPath $cand) {
                $hostLibPath = (Resolve-Path -LiteralPath $cand).Path
                break
            }
        }
        if (-not $hostLibPath) {
            throw "Host biliwave-ffi cdylib not found under $(Join-Path $cargoTargetDir 'debug') for uniffi-bindgen."
        }

        & cargo run -p biliwave-ffi --features cli --bin uniffi-bindgen -- generate --library $hostLibPath --crate biliwave_ffi --language kotlin --no-format --out-dir $tmpBindgenDir
        if ($LASTEXITCODE -ne 0) {
            throw "uniffi-bindgen failed with exit code $LASTEXITCODE"
        }

        $generatedKt = Join-Path $tmpBindgenDir "uniffi\biliwave_ffi\biliwave_ffi.kt"
        if (-not (Test-Path -LiteralPath $generatedKt) -or ((Get-Item -LiteralPath $generatedKt).Length -le 0)) {
            throw "uniffi-bindgen did not produce expected Kotlin bindings at $generatedKt"
        }

        $generatedNorm = ([System.IO.File]::ReadAllText($generatedKt, [System.Text.Encoding]::UTF8)) -replace "`r`n", "`n"
        $existingNorm = if (Test-Path -LiteralPath $KotlinBindingsPath) {
            ([System.IO.File]::ReadAllText($KotlinBindingsPath, [System.Text.Encoding]::UTF8)) -replace "`r`n", "`n"
        } else {
            ""
        }

        if ($generatedNorm -ne $existingNorm) {
            if ($CheckBindgenOnly) {
                throw "UniFFI Kotlin bindings drifted at $KotlinBindingsPath. Re-run scripts/build_android.ps1 without -CheckBindgenOnly to regenerate."
            }
            $ktParent = Split-Path -Parent $KotlinBindingsPath
            if (-not (Test-Path -LiteralPath $ktParent)) {
                New-Item -ItemType Directory -Path $ktParent -Force | Out-Null
            }
            Copy-Item -LiteralPath $generatedKt -Destination $KotlinBindingsPath -Force
            Write-Host "[android-build] Updated UniFFI Kotlin bindings: $KotlinBindingsPath"
        } else {
            Write-Host "[android-build] UniFFI Kotlin bindings verified up to date."
        }
    }
    finally {
        Pop-Location
        if (Test-Path -LiteralPath $tmpBindgenDir) {
            Remove-Item -LiteralPath $tmpBindgenDir -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
} else {
    Write-Host "[android-build] -SkipBindgen specified; skipping uniffi-bindgen sync check."
    if (-not (Test-Path -LiteralPath $KotlinBindingsPath) -or ((Get-Item -LiteralPath $KotlinBindingsPath).Length -le 0)) {
        throw "Kotlin UniFFI bindings missing or empty at $KotlinBindingsPath. Re-run without -SkipBindgen."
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

# 5. Verify APK contents: non-empty assets/LICENSE, assets/NOTICE, and expected ABI .so entries
$ExpectedApkAbis = if ($BuildType -eq "debug") {
    @("arm64-v8a", "x86_64")
} else {
    @("arm64-v8a")
}
$Zip = [System.IO.Compression.ZipFile]::OpenRead($BuiltApkPath)
try {
    $requiredEntries = New-Object System.Collections.Generic.List[string]
    $requiredEntries.Add("assets/LICENSE") | Out-Null
    $requiredEntries.Add("assets/NOTICE") | Out-Null
    foreach ($abi in $ExpectedApkAbis) {
        $requiredEntries.Add(("lib/{0}/libbiliwave_ffi.so" -f $abi)) | Out-Null
    }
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
Write-Host ("  Native   : {0} verified" -f (($ExpectedApkAbis | ForEach-Object { "lib/$_/libbiliwave_ffi.so" }) -join ", "))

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
