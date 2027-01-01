<#
.SYNOPSIS
    Build BiliWave Windows Tauri v2 release binary, NSIS installer, portable ZIP, and SHA256SUMS.
.DESCRIPTION
    PowerShell 5.1 compatible build and packaging script implementing ADR-004:
      1. Runs `npx tauri build --bundles nsis` inside `desktop/`.
      2. Copies the NSIS installer to `dist/BiliWave_<ver>_x64-setup.exe`.
      3. Assembles `dist/BiliWave_<ver>_x64-portable.zip` containing `BiliWave.exe`,
         empty `portable.flag`, `LICENSE`, `NOTICE`, and `README-portable.txt`.
      4. Emits `dist/SHA256SUMS.txt` and `dist/build-manifest.json`.
#>
[CmdletBinding()]
param(
    [string]$OutputDir = "dist",
    [switch]$SkipBuild,
    [switch]$SkipNsis
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function Write-Utf8NoBom {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Content
    )
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $utf8NoBom)
}

function Find-FirstExistingPath {
    param([string[]]$Candidates)
    foreach ($candidate in $Candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }
    return $null
}

function ConvertTo-RepoRelativePath {
    param(
        [Parameter(Mandatory = $true)][string]$BasePath,
        [Parameter(Mandatory = $true)][string]$TargetPath
    )
    $normBase = [System.IO.Path]::GetFullPath($BasePath).TrimEnd('\', '/') + [System.IO.Path]::DirectorySeparatorChar
    $normTarget = [System.IO.Path]::GetFullPath($TargetPath)
    if ($normTarget.StartsWith($normBase, [System.StringComparison]::OrdinalIgnoreCase)) {
        return $normTarget.Substring($normBase.Length).Replace('\', '/')
    }
    return [System.IO.Path]::GetFileName($normTarget)
}

$RepoRoot = (Resolve-Path -LiteralPath (Split-Path -Parent $PSScriptRoot)).Path
$DesktopDir = Join-Path $RepoRoot "desktop"
$TauriConfPath = Join-Path $DesktopDir "src-tauri\tauri.conf.json"

if (-not (Test-Path -LiteralPath $TauriConfPath)) {
    throw "Missing Tauri config: $TauriConfPath"
}

$TauriConf = Get-Content -LiteralPath $TauriConfPath -Raw -Encoding UTF8 | ConvertFrom-Json
$Version = [string]$TauriConf.version
if ([string]::IsNullOrWhiteSpace($Version)) {
    throw "Unable to read version from $TauriConfPath"
}

if ([System.IO.Path]::IsPathRooted($OutputDir)) {
    $DistDir = $OutputDir
} else {
    $DistDir = Join-Path $RepoRoot $OutputDir
}

New-Item -ItemType Directory -Path $DistDir -Force | Out-Null

if (-not $SkipBuild) {
    $NodeModulesCli = Join-Path $DesktopDir "node_modules\@tauri-apps\cli"
    Push-Location $DesktopDir
    try {
        if (-not (Test-Path -LiteralPath $NodeModulesCli)) {
            $PackageLockPath = Join-Path $DesktopDir "package-lock.json"
            if (Test-Path -LiteralPath $PackageLockPath) {
                Write-Host "[build] Installing local @tauri-apps/cli in desktop/ via npm ci..."
                & npm ci
                if ($LASTEXITCODE -ne 0) {
                    throw "npm ci failed with exit code $LASTEXITCODE"
                }
            } else {
                Write-Host "[build] package-lock.json absent; installing local @tauri-apps/cli in desktop/ via npm install..."
                & npm install
                if ($LASTEXITCODE -ne 0) {
                    throw "npm install failed with exit code $LASTEXITCODE"
                }
            }
        }

        if ($SkipNsis) {
            Write-Host "[build] Building Tauri release binary (without NSIS bundle)..."
            & npx tauri build --no-bundle
        } else {
            Write-Host "[build] Building Tauri release binary + NSIS installer..."
            & npx tauri build --bundles nsis
        }
        if ($LASTEXITCODE -ne 0) {
            throw "npx tauri build failed with exit code $LASTEXITCODE"
        }
    }
    finally {
        Pop-Location
    }
}

$CargoTargetDir = $env:CARGO_TARGET_DIR
$ResolvedCargoTargetDirs = New-Object System.Collections.Generic.List[string]
if (-not [string]::IsNullOrWhiteSpace($CargoTargetDir)) {
    if ([System.IO.Path]::IsPathRooted($CargoTargetDir)) {
        $ResolvedCargoTargetDirs.Add($CargoTargetDir) | Out-Null
    } else {
        $ResolvedCargoTargetDirs.Add((Join-Path (Join-Path $DesktopDir "src-tauri") $CargoTargetDir)) | Out-Null
        $ResolvedCargoTargetDirs.Add((Join-Path $RepoRoot $CargoTargetDir)) | Out-Null
    }
}

$BinaryCandidates = New-Object System.Collections.Generic.List[string]
foreach ($td in $ResolvedCargoTargetDirs) {
    $BinaryCandidates.Add((Join-Path $td "release\BiliWave.exe")) | Out-Null
    $BinaryCandidates.Add((Join-Path $td "release\biliwave-desktop.exe")) | Out-Null
}
$BinaryCandidates.Add((Join-Path $DesktopDir "src-tauri\target\release\BiliWave.exe")) | Out-Null
$BinaryCandidates.Add((Join-Path $DesktopDir "src-tauri\target\release\biliwave-desktop.exe")) | Out-Null
$BinaryCandidates.Add((Join-Path $RepoRoot "target\release\BiliWave.exe")) | Out-Null
$BinaryCandidates.Add((Join-Path $RepoRoot "target\release\biliwave-desktop.exe")) | Out-Null

$BinaryPath = Find-FirstExistingPath $BinaryCandidates.ToArray()

if (-not $BinaryPath) {
    throw "Built Windows executable not found under CARGO_TARGET_DIR\release, desktop/src-tauri/target/release, or target/release."
}

$NsisInstallerSource = $null
if (-not $SkipNsis) {
    $nsisSearchDirs = New-Object System.Collections.Generic.List[string]
    foreach ($td in $ResolvedCargoTargetDirs) {
        $nsisSearchDirs.Add((Join-Path $td "release\bundle\nsis")) | Out-Null
    }
    $nsisSearchDirs.Add((Join-Path $DesktopDir "src-tauri\target\release\bundle\nsis")) | Out-Null
    $nsisSearchDirs.Add((Join-Path $RepoRoot "target\release\bundle\nsis")) | Out-Null

    foreach ($dir in $nsisSearchDirs) {
        if (Test-Path -LiteralPath $dir) {
            $match = Get-ChildItem -LiteralPath $dir -Filter "*-setup.exe" -File |
                Sort-Object LastWriteTime -Descending |
                Select-Object -First 1
            if ($match) {
                $NsisInstallerSource = $match.FullName
                break
            }
        }
    }
    if (-not $NsisInstallerSource) {
        throw "NSIS installer (*-setup.exe) not found in CARGO_TARGET_DIR\release\bundle\nsis or bundle/nsis output directory."
    }
}

# 1. Stage and compress portable ZIP
$PortableZipName = "BiliWave_${Version}_x64-portable.zip"
$PortableZipPath = Join-Path $DistDir $PortableZipName
$StageDir = Join-Path $DistDir "_portable_stage"

if (Test-Path -LiteralPath $StageDir) {
    Remove-Item -LiteralPath $StageDir -Recurse -Force
}
New-Item -ItemType Directory -Path $StageDir -Force | Out-Null

try {
    Copy-Item -LiteralPath $BinaryPath -Destination (Join-Path $StageDir "BiliWave.exe") -Force

    # Carry MIT License & attribution notice inside every portable archive
    foreach ($legalFile in @("LICENSE", "NOTICE")) {
        $legalSrc = Join-Path $RepoRoot $legalFile
        if (-not (Test-Path -LiteralPath $legalSrc)) {
            throw "Missing required legal file for portable bundle: $legalSrc"
        }
        Copy-Item -LiteralPath $legalSrc -Destination (Join-Path $StageDir $legalFile) -Force
    }

    # Empty portable.flag activates RuntimeMode::Portable (data stored in ./data)
    Write-Utf8NoBom -Path (Join-Path $StageDir "portable.flag") -Content ""

    $ReadmeLines = @(
        "BiliWave v$Version - Windows Portable Edition",
        "=============================================",
        "",
        "Quick Start:",
        "1. Extract this archive to any writable folder (do NOT extract under C:\Program Files).",
        "2. Double-click BiliWave.exe to launch. No Python installation is required.",
        "",
        "Portable Data Layout (ADR-004):",
        "- Keeping 'portable.flag' next to BiliWave.exe enables Portable Mode.",
        "- Library, playlists, settings, and cache are stored locally in .\data\.",
        "- Removing 'portable.flag' switches to Installed Mode (%APPDATA%\BiliWave & %LOCALAPPDATA%\BiliWave\cache).",
        "",
        "System Requirements:",
        "- Windows 10/11 (x64) with Microsoft Edge WebView2 Runtime (pre-installed on Windows 11).",
        "- Optional external yt-dlp.exe path can be configured in Settings if needed.",
        "",
        "Acknowledgments & Open-Source License:",
        "- Project & Maintainer: Dongyurocket (https://github.com/Dongyurocket/BiliWave)",
        "- Issues & Feedback: https://github.com/Dongyurocket/BiliWave/issues",
        "- Acknowledgments: Thanks to sunyiming122-ai (Bilibili: 极其极其极其Cat, https://space.bilibili.com/512412890) for the early BiliWave v1.0.0 open-source release (MIT).",
        "- Distributed under the MIT License. See bundled LICENSE and NOTICE files for full terms."
    )
    Write-Utf8NoBom -Path (Join-Path $StageDir "README-portable.txt") -Content (($ReadmeLines -join "`r`n") + "`r`n")

    if (Test-Path -LiteralPath $PortableZipPath) {
        Remove-Item -LiteralPath $PortableZipPath -Force
    }
    Compress-Archive -Path (Join-Path $StageDir "*") -DestinationPath $PortableZipPath -CompressionLevel Optimal -Force
}
finally {
    if (Test-Path -LiteralPath $StageDir) {
        Remove-Item -LiteralPath $StageDir -Recurse -Force
    }
}

# 2. Copy NSIS installer into dist/
$Artifacts = New-Object System.Collections.Generic.List[object]

$BinInfo = Get-Item -LiteralPath $BinaryPath
$BinHash = (Get-FileHash -LiteralPath $BinaryPath -Algorithm SHA256).Hash.ToLowerInvariant()

if ($NsisInstallerSource) {
    $SetupName = "BiliWave_${Version}_x64-setup.exe"
    $SetupDest = Join-Path $DistDir $SetupName
    Copy-Item -LiteralPath $NsisInstallerSource -Destination $SetupDest -Force
    $SetupInfo = Get-Item -LiteralPath $SetupDest
    $SetupHash = (Get-FileHash -LiteralPath $SetupDest -Algorithm SHA256).Hash.ToLowerInvariant()
    $Artifacts.Add([PSCustomObject]@{
        name   = $SetupName
        kind   = "nsis-installer"
        bytes  = [int64]$SetupInfo.Length
        mb     = [math]::Round($SetupInfo.Length / 1MB, 2)
        sha256 = $SetupHash
    }) | Out-Null
}

$ZipInfo = Get-Item -LiteralPath $PortableZipPath
$ZipHash = (Get-FileHash -LiteralPath $PortableZipPath -Algorithm SHA256).Hash.ToLowerInvariant()
$Artifacts.Add([PSCustomObject]@{
    name   = $PortableZipName
    kind   = "portable-zip"
    bytes  = [int64]$ZipInfo.Length
    mb     = [math]::Round($ZipInfo.Length / 1MB, 2)
    sha256 = $ZipHash
}) | Out-Null

# 3. Emit SHA256SUMS.txt (via unified release_checksums.ps1 when available) and build-manifest.json
$ShaPath = Join-Path $DistDir "SHA256SUMS.txt"
$ChecksumsScript = Join-Path $PSScriptRoot "release_checksums.ps1"
if (Test-Path -LiteralPath $ChecksumsScript) {
    & $ChecksumsScript -OutputDir $DistDir -Version $Version
    if ($LASTEXITCODE -ne 0) {
        throw "release_checksums.ps1 failed with exit code $LASTEXITCODE"
    }
} else {
    $ShaLines = New-Object System.Collections.Generic.List[string]
    foreach ($art in $Artifacts) {
        $ShaLines.Add(("{0}  {1}" -f $art.sha256, $art.name)) | Out-Null
    }
    Write-Utf8NoBom -Path $ShaPath -Content (($ShaLines -join "`n") + "`n")
}

$BinaryRelPath = ConvertTo-RepoRelativePath -BasePath $RepoRoot -TargetPath $BinaryPath

$Manifest = [PSCustomObject]@{
    product     = "BiliWave"
    version     = $Version
    builtAtUtc  = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
    binary      = [PSCustomObject]@{
        sourcePath = $BinaryRelPath
        bytes      = [int64]$BinInfo.Length
        mb         = [math]::Round($BinInfo.Length / 1MB, 2)
        sha256     = $BinHash
    }
    artifacts   = $Artifacts
}
$ManifestPath = Join-Path $DistDir "build-manifest.json"
Write-Utf8NoBom -Path $ManifestPath -Content (($Manifest | ConvertTo-Json -Depth 5) + "`r`n")

Write-Host ""
Write-Host "BiliWave v$Version Windows packaging complete:"
Write-Host ("  Binary : {0} ({1:N0} bytes / {2} MB)" -f $BinaryRelPath, $BinInfo.Length, ([math]::Round($BinInfo.Length / 1MB, 2)))
$Artifacts | Format-Table -Property name, kind, bytes, mb, sha256 -AutoSize
Write-Host "  Checksums: $ShaPath"
