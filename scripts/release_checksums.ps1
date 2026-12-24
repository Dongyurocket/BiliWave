<#
.SYNOPSIS
    Generate unified SHA256SUMS.txt for BiliWave release artifacts in dist/.
.DESCRIPTION
    PowerShell 5.1 compatible release checksum aggregator (G-P1-3):
      - Scans `dist/` for release binaries/packages matching `BiliWave_<Version>_*`
        (Windows NSIS setup EXE, Portable ZIP, macOS DMG, Android APK/AAB)
        covering Windows + macOS + Android, or all versions when `-AllVersions` is set.
      - Writes `<sha256>  <filename>` entries in deterministic lexicographical order using UTF-8 (no BOM) and LF.
      - Fails if no matching release artifacts are found.
#>
[CmdletBinding()]
param(
    [string]$OutputDir = "dist",
    [string]$Version = "",
    [string]$FileName = "SHA256SUMS.txt",
    [switch]$AllVersions
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function Write-Utf8NoBom {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Content
    )
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $utf8NoBom)
}

$RepoRoot = (Resolve-Path -LiteralPath (Split-Path -Parent $PSScriptRoot)).Path

if ([string]::IsNullOrWhiteSpace($Version) -and (-not $AllVersions)) {
    $RootCargoPath = Join-Path $RepoRoot "Cargo.toml"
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
        throw "Unable to determine version from $RootCargoPath. Pass -Version explicitly."
    }
}

$ResolvedDistDir = if ([System.IO.Path]::IsPathRooted($OutputDir)) {
    $OutputDir
} else {
    Join-Path $RepoRoot $OutputDir
}

if (-not (Test-Path -LiteralPath $ResolvedDistDir)) {
    throw "Output directory not found: $ResolvedDistDir"
}

$AllowedExts = @(".exe", ".zip", ".dmg", ".apk", ".aab", ".msi")
$Pattern = if ($AllVersions) {
    "^BiliWave_.+"
} else {
    "^BiliWave_" + [regex]::Escape($Version.Trim().TrimStart('v', 'V')) + "_"
}

$Artifacts = @(Get-ChildItem -LiteralPath $ResolvedDistDir -File |
    Where-Object {
        ($AllowedExts -contains $_.Extension.ToLowerInvariant()) -and
        ($_.Name -match $Pattern)
    } |
    Sort-Object -Property Name)

if ($Artifacts.Count -eq 0) {
    throw "No release artifacts matching '$Pattern' found in $ResolvedDistDir"
}

$Rows = New-Object System.Collections.Generic.List[object]
$Lines = New-Object System.Collections.Generic.List[string]

foreach ($file in $Artifacts) {
    $hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $Lines.Add(("{0}  {1}" -f $hash, $file.Name)) | Out-Null
    $Rows.Add([PSCustomObject]@{
        name   = $file.Name
        bytes  = [int64]$file.Length
        mb     = [math]::Round($file.Length / 1MB, 2)
        sha256 = $hash
    }) | Out-Null
}

$OutPath = Join-Path $ResolvedDistDir $FileName
Write-Utf8NoBom -Path $OutPath -Content (($Lines -join "`n") + "`n")

Write-Host ("Generated {0} ({1} artifact(s)):" -f $OutPath, $Rows.Count)
$Rows | Format-Table -Property name, bytes, mb, sha256 -AutoSize
exit 0
