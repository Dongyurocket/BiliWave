<#
.SYNOPSIS
    Synchronize BiliWave version across all Rust, Tauri/Node, and Android manifests.
.DESCRIPTION
    PowerShell 5.1 compatible version bump tool (G-P1-1 / WA-27):
      - Updates:
          1. Cargo.toml ([workspace.package].version)
          2. desktop/package.json (.version)
          3. desktop/package-lock.json (.version and .packages[""].version)
          4. desktop/src-tauri/Cargo.toml ([package].version)
          5. desktop/src-tauri/tauri.conf.json (.version)
          6. android/app/build.gradle.kts (versionName and versionCode)
          7. web/index.html (#aboutVersionBadge normalized to `--` if a stale hardcoded version is present)
      - Re-runs `scripts/check_versions.ps1 -SkipNativeSo` after updating to verify text manifests,
        then reminds the maintainer to rebuild both Android `.so` ABIs and re-run `check_versions.ps1`.
.EXAMPLE
    .\scripts\bump_version.ps1 -Version 2.1.0 -AndroidVersionCode 4
.EXAMPLE
    .\scripts\bump_version.ps1 -Version 2.0.2 -DryRun
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$Version,

    [int]$AndroidVersionCode = 0,

    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$CleanVersion = $Version.Trim().TrimStart('v', 'V')
if ($CleanVersion -notmatch '^\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?$') {
    throw "Invalid SemVer version '$Version'. Expected format: MAJOR.MINOR.PATCH (e.g. 2.0.1 or 2.1.0-rc.1)."
}

if ($PSBoundParameters.ContainsKey("AndroidVersionCode") -and $AndroidVersionCode -lt 1) {
    throw "-AndroidVersionCode must be a positive integer (>= 1)."
}

function Write-Utf8NoBom {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Content
    )
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $utf8NoBom)
}

function Update-TomlSectionVersion {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Section,
        [Parameter(Mandatory = $true)][string]$NewVersion,
        [switch]$Preview
    )
    $raw = [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
    $nl = if ($raw.Contains("`r`n")) { "`r`n" } else { "`n" }
    $hasTrailingNl = $raw.EndsWith("`n")
    $lines = $raw -split "\r?\n"
    if ($hasTrailingNl -and $lines.Length -gt 0 -and $lines[$lines.Length - 1] -eq "") {
        $lines = $lines[0..($lines.Length - 2)]
    }

    $inSection = $false
    $updated = $false
    for ($i = 0; $i -lt $lines.Length; $i++) {
        $trimmed = $lines[$i].Trim()
        if ($trimmed -match '^\[(.+)\]$') {
            $inSection = ($Matches[1].Trim() -eq $Section)
            continue
        }
        if ($inSection -and ($lines[$i] -match '^(\s*version\s*=\s*)"[^"]+"(.*)$')) {
            $lines[$i] = '{0}"{1}"{2}' -f $Matches[1], $NewVersion, $Matches[2]
            $updated = $true
            break
        }
    }

    if (-not $updated) {
        throw "Could not find key 'version' under [$Section] in $Path"
    }

    if (-not $Preview) {
        $out = ($lines -join $nl) + $(if ($hasTrailingNl) { $nl } else { "" })
        Write-Utf8NoBom -Path $Path -Content $out
    }
}

$RepoRoot = (Resolve-Path -LiteralPath (Split-Path -Parent $PSScriptRoot)).Path

$RootCargoPath = Join-Path $RepoRoot "Cargo.toml"
$DesktopPkgPath = Join-Path $RepoRoot "desktop\package.json"
$DesktopLockPath = Join-Path $RepoRoot "desktop\package-lock.json"
$TauriCargoPath = Join-Path $RepoRoot "desktop\src-tauri\Cargo.toml"
$TauriConfPath = Join-Path $RepoRoot "desktop\src-tauri\tauri.conf.json"
$AndroidGradlePath = Join-Path $RepoRoot "android\app\build.gradle.kts"
$WebIndexPath = Join-Path $RepoRoot "web\index.html"

# Determine target Android versionCode
$GradleRaw = [System.IO.File]::ReadAllText($AndroidGradlePath, [System.Text.Encoding]::UTF8)
$CurrentAndroidVer = ""
$CurrentAndroidCode = 0
if ($GradleRaw -match 'versionName\s*=\s*"([^"]+)"') {
    $CurrentAndroidVer = $Matches[1]
}
if ($GradleRaw -match 'versionCode\s*=\s*(\d+)') {
    $CurrentAndroidCode = [int]$Matches[1]
}
if ($CurrentAndroidCode -lt 1) {
    throw "Could not parse existing versionCode from $AndroidGradlePath"
}

$TargetAndroidCode = if ($PSBoundParameters.ContainsKey("AndroidVersionCode")) {
    $AndroidVersionCode
} elseif ($CurrentAndroidVer -ne $CleanVersion) {
    $CurrentAndroidCode + 1
} else {
    $CurrentAndroidCode
}

Write-Host ("BiliWave Version Bump -> {0} (Android versionCode: {1} -> {2}){3}" -f $CleanVersion, $CurrentAndroidCode, $TargetAndroidCode, $(if ($DryRun) { " [DRY RUN]" } else { "" }))

# 1. Cargo.toml
Update-TomlSectionVersion -Path $RootCargoPath -Section "workspace.package" -NewVersion $CleanVersion -Preview:$DryRun
Write-Host "  [update] Cargo.toml"

# 2. desktop/src-tauri/Cargo.toml
Update-TomlSectionVersion -Path $TauriCargoPath -Section "package" -NewVersion $CleanVersion -Preview:$DryRun
Write-Host "  [update] desktop/src-tauri/Cargo.toml"

# 3. desktop/package.json (targeted regex preserves formatting & key order)
$PkgRaw = [System.IO.File]::ReadAllText($DesktopPkgPath, [System.Text.Encoding]::UTF8)
$PkgRegex = [regex]'(?m)(^\s*"version"\s*:\s*)"[^"]+"'
if (-not $PkgRegex.IsMatch($PkgRaw)) {
    throw "Could not locate version field in $DesktopPkgPath"
}
$PkgUpdated = $PkgRegex.Replace($PkgRaw, ('$1"' + $CleanVersion + '"'), 1)
if (-not $DryRun) {
    Write-Utf8NoBom -Path $DesktopPkgPath -Content $PkgUpdated
}
Write-Host "  [update] desktop/package.json"

# 4. desktop/package-lock.json (root version + packages[""].version)
$LockRaw = [System.IO.File]::ReadAllText($DesktopLockPath, [System.Text.Encoding]::UTF8)
$LockRootRegex = [regex]'(?m)(^  "version"\s*:\s*)"[^"]+"'
$LockSelfRegex = [regex]'(?ms)("packages"\s*:\s*\{\s*""\s*:\s*\{[^}]*?"version"\s*:\s*)"[^"]+"'
if (-not $LockRootRegex.IsMatch($LockRaw)) {
    throw "Could not locate root version field in $DesktopLockPath"
}
if (-not $LockSelfRegex.IsMatch($LockRaw)) {
    throw 'Could not locate packages[""].version field in ' + $DesktopLockPath
}
$LockUpdated = $LockRootRegex.Replace($LockRaw, ('$1"' + $CleanVersion + '"'), 1)
$LockUpdated = $LockSelfRegex.Replace($LockUpdated, ('$1"' + $CleanVersion + '"'), 1)
if (-not $DryRun) {
    Write-Utf8NoBom -Path $DesktopLockPath -Content $LockUpdated
}
Write-Host "  [update] desktop/package-lock.json"

# 5. desktop/src-tauri/tauri.conf.json
$TauriRaw = [System.IO.File]::ReadAllText($TauriConfPath, [System.Text.Encoding]::UTF8)
$TauriRegex = [regex]'(?m)(^\s*"version"\s*:\s*)"[^"]+"'
if (-not $TauriRegex.IsMatch($TauriRaw)) {
    throw "Could not locate version field in $TauriConfPath"
}
$TauriUpdated = $TauriRegex.Replace($TauriRaw, ('$1"' + $CleanVersion + '"'), 1)
if (-not $DryRun) {
    Write-Utf8NoBom -Path $TauriConfPath -Content $TauriUpdated
}
Write-Host "  [update] desktop/src-tauri/tauri.conf.json"

# 6. android/app/build.gradle.kts
$GradleVerRegex = [regex]'(?m)(^\s*versionName\s*=\s*)"[^"]+"'
$GradleCodeRegex = [regex]'(?m)(^\s*versionCode\s*=\s*)\d+'
if (-not $GradleVerRegex.IsMatch($GradleRaw) -or -not $GradleCodeRegex.IsMatch($GradleRaw)) {
    throw "Could not locate versionName/versionCode in $AndroidGradlePath"
}
$GradleUpdated = $GradleVerRegex.Replace($GradleRaw, ('${1}"' + $CleanVersion + '"'), 1)
$GradleUpdated = $GradleCodeRegex.Replace($GradleUpdated, ('${1}' + $TargetAndroidCode), 1)
if (-not $DryRun) {
    Write-Utf8NoBom -Path $AndroidGradlePath -Content $GradleUpdated
}
Write-Host "  [update] android/app/build.gradle.kts"

# 7. web/index.html (#aboutVersionBadge must stay `--` placeholder rather than stale hardcoded vX.Y.Z)
if (Test-Path -LiteralPath $WebIndexPath) {
    $WebHtmlRaw = [System.IO.File]::ReadAllText($WebIndexPath, [System.Text.Encoding]::UTF8)
    $BadgeRegex = [regex]'(<[^>]*\bid\s*=\s*"aboutVersionBadge"[^>]*>)([^<]*)(</[^>]+>)'
    $BadgeMatch = $BadgeRegex.Match($WebHtmlRaw)
    if (-not $BadgeMatch.Success) {
        throw "Could not locate #aboutVersionBadge element in $WebIndexPath"
    }
    $CurrentBadge = $BadgeMatch.Groups[2].Value.Trim()
    if ($CurrentBadge -ne "--") {
        $WebHtmlUpdated = $BadgeRegex.Replace($WebHtmlRaw, '${1}--${3}', 1)
        if (-not $DryRun) {
            Write-Utf8NoBom -Path $WebIndexPath -Content $WebHtmlUpdated
        }
        Write-Host ("  [update] web/index.html (#aboutVersionBadge: '{0}' -> '--')" -f $CurrentBadge)
    } else {
        Write-Host "  [ok]     web/index.html (#aboutVersionBadge already '--')"
    }
}

if ($DryRun) {
    Write-Host ""
    Write-Host "[DRY RUN] No files were modified."
    exit 0
}

Write-Host ""
$CheckScript = Join-Path $PSScriptRoot "check_versions.ps1"
& $CheckScript -ExpectedVersion $CleanVersion -SkipNativeSo
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

Write-Host ""
Write-Host "Next steps after bumping to v${CleanVersion} (REQUIRED before check_versions.ps1 passes in full):"
Write-Host "  1. Refresh Cargo lockfiles: cargo check --workspace; cargo check --manifest-path desktop/src-tauri/Cargo.toml"
Write-Host "  2. Rebuild BOTH arm64-v8a & x86_64 Android .so + UniFFI bindings (so embedded core string matches ${CleanVersion}):"
Write-Host "       .\scripts\build_android.ps1 -BuildType debug"
Write-Host "     (or for signed release + emulator x86_64 sync: .\scripts\build_android.ps1 -BuildType release -IncludeX86_64)"
Write-Host "  3. Re-run full version & .so verification gate: .\scripts\check_versions.ps1"
Write-Host "  4. Rebuild Windows release & checksums: .\scripts\build_windows.ps1"
exit 0
