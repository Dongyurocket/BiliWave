<#
.SYNOPSIS
    Verify all BiliWave version manifests match the single source of truth (root Cargo.toml).
.DESCRIPTION
    PowerShell 5.1 compatible version consistency gate (G-P1-1):
      - Reads the canonical version from root `Cargo.toml` (`[workspace.package].version`)
        or compares against `-ExpectedVersion` when supplied (e.g. from a release tag).
      - Checks:
          1. Cargo.toml ([workspace.package].version)
          2. crates/biliwave-core/Cargo.toml (version.workspace = true or exact match)
          3. crates/biliwave-server/Cargo.toml (version.workspace = true or exact match)
          4. crates/biliwave-ffi/Cargo.toml (version.workspace = true or exact match)
          5. desktop/package.json (.version)
          6. desktop/package-lock.json (.version and .packages[""].version)
          7. desktop/src-tauri/Cargo.toml ([package].version)
          8. desktop/src-tauri/tauri.conf.json (.version)
          9. android/app/build.gradle.kts (versionName + positive integer versionCode)
         10. android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libbiliwave_ffi.so
             (embedded `biliwave-core <version> (UniFFI + rustls-tls)` marker; skip via -SkipNativeSo)
         11. web/index.html (#aboutVersionBadge must be `--` or match canonical version)
         12. desktop/src-tauri/icons/icon.icns (exists and non-empty for macOS bundle)
         13. desktop/src-tauri/tauri.macos.conf.json (valid JSON; must not override an inconsistent version)
      - Exits 0 if all manifests match; exits 1 with a drift summary otherwise.
#>
[CmdletBinding()]
param(
    [string]$ExpectedVersion = "",
    [switch]$SkipNativeSo,
    [switch]$Json
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function Get-TomlSectionKey {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Section,
        [Parameter(Mandatory = $true)][string]$Key
    )
    if (-not (Test-Path -LiteralPath $Path)) {
        return $null
    }
    $lines = Get-Content -LiteralPath $Path -Encoding UTF8
    $inSection = $false
    foreach ($line in $lines) {
        $trimmed = $line.Trim()
        if ($trimmed -match '^\[(.+)\]$') {
            $inSection = ($Matches[1].Trim() -eq $Section)
            continue
        }
        if ($inSection) {
            $pattern = '^{0}\s*=\s*"([^"]+)"' -f [regex]::Escape($Key)
            if ($trimmed -match $pattern) {
                return $Matches[1]
            }
            $wsPattern = '^{0}\.workspace\s*=\s*true\b' -f [regex]::Escape($Key)
            if ($trimmed -match $wsPattern) {
                return "workspace"
            }
        }
    }
    return $null
}

$RepoRoot = (Resolve-Path -LiteralPath (Split-Path -Parent $PSScriptRoot)).Path

$RootCargoPath = Join-Path $RepoRoot "Cargo.toml"
$CoreCargoPath = Join-Path $RepoRoot "crates\biliwave-core\Cargo.toml"
$ServerCargoPath = Join-Path $RepoRoot "crates\biliwave-server\Cargo.toml"
$FfiCargoPath = Join-Path $RepoRoot "crates\biliwave-ffi\Cargo.toml"
$DesktopPkgPath = Join-Path $RepoRoot "desktop\package.json"
$DesktopLockPath = Join-Path $RepoRoot "desktop\package-lock.json"
$TauriCargoPath = Join-Path $RepoRoot "desktop\src-tauri\Cargo.toml"
$TauriConfPath = Join-Path $RepoRoot "desktop\src-tauri\tauri.conf.json"
$TauriMacosConfPath = Join-Path $RepoRoot "desktop\src-tauri\tauri.macos.conf.json"
$MacosIconPath = Join-Path $RepoRoot "desktop\src-tauri\icons\icon.icns"
$AndroidGradlePath = Join-Path $RepoRoot "android\app\build.gradle.kts"
$WebIndexPath = Join-Path $RepoRoot "web\index.html"

function Get-EmbeddedCoreVersionMarker {
    param([Parameter(Mandatory = $true)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) {
        return $null
    }
    $bytes = [System.IO.File]::ReadAllBytes($Path)
    if ($bytes.Length -eq 0) {
        return "<empty>"
    }
    $ascii = [System.Text.Encoding]::ASCII.GetString($bytes)
    $match = [regex]::Match($ascii, 'biliwave-core [0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)? \(UniFFI \+ rustls-tls\)')
    if ($match.Success) {
        return $match.Value
    }
    return "<marker not found>"
}

$RootVersion = Get-TomlSectionKey -Path $RootCargoPath -Section "workspace.package" -Key "version"
if ([string]::IsNullOrWhiteSpace($RootVersion)) {
    throw "Failed to read [workspace.package].version from $RootCargoPath"
}

$CanonicalVersion = if (-not [string]::IsNullOrWhiteSpace($ExpectedVersion)) {
    $ExpectedVersion.Trim().TrimStart('v', 'V')
} else {
    $RootVersion
}

$Results = New-Object System.Collections.Generic.List[object]

function Add-Check {
    param(
        [string]$File,
        [string]$Field,
        [string]$Actual,
        [string]$Expected,
        [bool]$Match
    )
    $Results.Add([PSCustomObject]@{
        file     = $File
        field    = $Field
        actual   = if ($null -eq $Actual) { "<missing>" } else { $Actual }
        expected = $Expected
        status   = if ($Match) { "OK" } else { "DRIFT" }
        ok       = $Match
    }) | Out-Null
}

# 1. Root Cargo.toml
Add-Check -File "Cargo.toml" -Field "[workspace.package].version" -Actual $RootVersion -Expected $CanonicalVersion -Match ($RootVersion -eq $CanonicalVersion)

# 2-4. Workspace member Cargo.toml files
foreach ($member in @(
    @{ Rel = "crates/biliwave-core/Cargo.toml"; Path = $CoreCargoPath },
    @{ Rel = "crates/biliwave-server/Cargo.toml"; Path = $ServerCargoPath },
    @{ Rel = "crates/biliwave-ffi/Cargo.toml"; Path = $FfiCargoPath }
)) {
    $val = Get-TomlSectionKey -Path $member.Path -Section "package" -Key "version"
    $resolved = if ($val -eq "workspace") { "$RootVersion (workspace)" } else { $val }
    $isOk = (($val -eq "workspace") -and ($RootVersion -eq $CanonicalVersion)) -or ($val -eq $CanonicalVersion)
    Add-Check -File $member.Rel -Field "[package].version" -Actual $resolved -Expected $CanonicalVersion -Match $isOk
}

# 5. desktop/package.json
$DesktopPkgVer = $null
if (Test-Path -LiteralPath $DesktopPkgPath) {
    $pkgJson = Get-Content -LiteralPath $DesktopPkgPath -Raw -Encoding UTF8 | ConvertFrom-Json
    $DesktopPkgVer = [string]$pkgJson.version
}
Add-Check -File "desktop/package.json" -Field "version" -Actual $DesktopPkgVer -Expected $CanonicalVersion -Match ($DesktopPkgVer -eq $CanonicalVersion)

# 6. desktop/package-lock.json (root & packages[""])
# Note: Windows PowerShell 5.1 ConvertFrom-Json rejects empty-string JSON keys like `packages[""]`,
# so use ConvertFrom-Json -AsHashtable on PS 6+ and JavaScriptSerializer on PS 5.1.
$LockRootVer = $null
$LockSelfVer = $null
if (Test-Path -LiteralPath $DesktopLockPath) {
    $lockRaw = Get-Content -LiteralPath $DesktopLockPath -Raw -Encoding UTF8
    if ($PSVersionTable.PSVersion.Major -ge 6) {
        $lockDict = $lockRaw | ConvertFrom-Json -AsHashtable
    } else {
        Add-Type -AssemblyName System.Web.Extensions
        $serializer = New-Object System.Web.Script.Serialization.JavaScriptSerializer
        $serializer.MaxJsonLength = [int]::MaxValue
        $lockDict = $serializer.DeserializeObject($lockRaw)
    }
    if ($null -ne $lockDict) {
        if ($lockDict.ContainsKey("version")) {
            $LockRootVer = [string]$lockDict["version"]
        }
        if ($lockDict.ContainsKey("packages") -and ($null -ne $lockDict["packages"])) {
            $pkgs = $lockDict["packages"]
            if ($pkgs.ContainsKey("") -and ($null -ne $pkgs[""]) -and $pkgs[""].ContainsKey("version")) {
                $LockSelfVer = [string]$pkgs[""]["version"]
            }
        }
    }
}
Add-Check -File "desktop/package-lock.json" -Field "version" -Actual $LockRootVer -Expected $CanonicalVersion -Match ($LockRootVer -eq $CanonicalVersion)
Add-Check -File "desktop/package-lock.json" -Field 'packages[""].version' -Actual $LockSelfVer -Expected $CanonicalVersion -Match ($LockSelfVer -eq $CanonicalVersion)

# 7. desktop/src-tauri/Cargo.toml
$TauriCargoVer = Get-TomlSectionKey -Path $TauriCargoPath -Section "package" -Key "version"
Add-Check -File "desktop/src-tauri/Cargo.toml" -Field "[package].version" -Actual $TauriCargoVer -Expected $CanonicalVersion -Match ($TauriCargoVer -eq $CanonicalVersion)

# 8. desktop/src-tauri/tauri.conf.json
$TauriConfVer = $null
if (Test-Path -LiteralPath $TauriConfPath) {
    $tauriJson = Get-Content -LiteralPath $TauriConfPath -Raw -Encoding UTF8 | ConvertFrom-Json
    $TauriConfVer = [string]$tauriJson.version
}
Add-Check -File "desktop/src-tauri/tauri.conf.json" -Field "version" -Actual $TauriConfVer -Expected $CanonicalVersion -Match ($TauriConfVer -eq $CanonicalVersion)

# 9. android/app/build.gradle.kts (versionName & versionCode)
$AndroidVersionName = $null
$AndroidVersionCode = $null
if (Test-Path -LiteralPath $AndroidGradlePath) {
    $gradleRaw = Get-Content -LiteralPath $AndroidGradlePath -Raw -Encoding UTF8
    if ($gradleRaw -match 'versionName\s*=\s*"([^"]+)"') {
        $AndroidVersionName = $Matches[1]
    }
    if ($gradleRaw -match 'versionCode\s*=\s*(\d+)') {
        $AndroidVersionCode = [int]$Matches[1]
    }
}
Add-Check -File "android/app/build.gradle.kts" -Field "versionName" -Actual $AndroidVersionName -Expected $CanonicalVersion -Match ($AndroidVersionName -eq $CanonicalVersion)
$VersionCodeOk = ($null -ne $AndroidVersionCode) -and ($AndroidVersionCode -ge 1)
Add-Check -File "android/app/build.gradle.kts" -Field "versionCode" -Actual ([string]$AndroidVersionCode) -Expected ">= 1" -Match $VersionCodeOk

# 10. Android jniLibs .so embedded core version markers (LD-16 / WA-11)
if (-not $SkipNativeSo) {
    $ExpectedSoMarker = "biliwave-core $CanonicalVersion (UniFFI + rustls-tls)"
    foreach ($abi in @("arm64-v8a", "x86_64")) {
        $soRel = "android/app/src/main/jniLibs/$abi/libbiliwave_ffi.so"
        $soPath = Join-Path $RepoRoot ("android\app\src\main\jniLibs\{0}\libbiliwave_ffi.so" -f $abi)
        $actualMarker = Get-EmbeddedCoreVersionMarker -Path $soPath
        Add-Check -File $soRel -Field "embedded core version" -Actual $actualMarker -Expected $ExpectedSoMarker -Match ($actualMarker -eq $ExpectedSoMarker)
    }
}

# 11. web/index.html #aboutVersionBadge placeholder / version alignment (WA-27)
$AboutBadgeVal = $null
$AboutBadgeOk = $false
if (Test-Path -LiteralPath $WebIndexPath) {
    $htmlRaw = Get-Content -LiteralPath $WebIndexPath -Raw -Encoding UTF8
    $badgeMatch = [regex]::Match($htmlRaw, '<[^>]*\bid\s*=\s*"aboutVersionBadge"[^>]*>([^<]*)</[^>]+>')
    if ($badgeMatch.Success) {
        $AboutBadgeVal = $badgeMatch.Groups[1].Value.Trim()
        $AboutBadgeOk = ($AboutBadgeVal -eq "--") -or ($AboutBadgeVal -eq $CanonicalVersion) -or ($AboutBadgeVal -eq ("v" + $CanonicalVersion))
    }
}
Add-Check -File "web/index.html" -Field "#aboutVersionBadge" -Actual $AboutBadgeVal -Expected ("-- or v{0}" -f $CanonicalVersion) -Match $AboutBadgeOk

# 12. desktop/src-tauri/icons/icon.icns (macOS app icon must exist and be non-empty)
$MacosIconActual = "<missing>"
$MacosIconOk = $false
if (Test-Path -LiteralPath $MacosIconPath) {
    $iconLen = (Get-Item -LiteralPath $MacosIconPath).Length
    $MacosIconActual = "{0} bytes" -f $iconLen
    $MacosIconOk = ($iconLen -gt 0)
}
Add-Check -File "desktop/src-tauri/icons/icon.icns" -Field "file size" -Actual $MacosIconActual -Expected "> 0 bytes" -Match $MacosIconOk

# 13. desktop/src-tauri/tauri.macos.conf.json (valid JSON and no conflicting version override)
$MacosConfActual = "<missing>"
$MacosConfOk = $false
if (Test-Path -LiteralPath $TauriMacosConfPath) {
    try {
        $macosJson = Get-Content -LiteralPath $TauriMacosConfPath -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($null -eq $macosJson) {
            $MacosConfActual = "<empty JSON>"
            $MacosConfOk = $false
        } elseif ($macosJson.PSObject.Properties.Name -contains "version" -and ($null -ne $macosJson.version)) {
            $MacosConfActual = [string]$macosJson.version
            $MacosConfOk = ($MacosConfActual -eq $CanonicalVersion)
        } else {
            $MacosConfActual = "<inherited>"
            $MacosConfOk = $true
        }
    } catch {
        $MacosConfActual = "<invalid JSON>"
        $MacosConfOk = $false
    }
}
Add-Check -File "desktop/src-tauri/tauri.macos.conf.json" -Field "version" -Actual $MacosConfActual -Expected ("<inherited> or {0}" -f $CanonicalVersion) -Match $MacosConfOk

$Drifted = @($Results | Where-Object { -not $_.ok })
$AllOk = ($Drifted.Count -eq 0)

if ($Json) {
    $report = [PSCustomObject]@{
        canonicalVersion   = $CanonicalVersion
        androidVersionCode = $AndroidVersionCode
        passed             = $AllOk
        driftCount         = $Drifted.Count
        manifests          = $Results.ToArray()
    }
    $report | ConvertTo-Json -Depth 5
} else {
    Write-Host ("BiliWave Version Consistency Check (Canonical: {0}, Android versionCode: {1})" -f $CanonicalVersion, $AndroidVersionCode)
    $Results | Format-Table -Property file, field, actual, expected, status -AutoSize
    if ($AllOk) {
        Write-Host "[OK] All version manifests are aligned to $CanonicalVersion."
    } else {
        Write-Error ("Version drift detected in {0} entry/entries. Run .\scripts\bump_version.ps1 -Version {1} to synchronize." -f $Drifted.Count, $CanonicalVersion)
    }
}

if (-not $AllOk) {
    exit 1
}
exit 0
