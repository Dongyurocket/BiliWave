<#
.SYNOPSIS
    Verify BiliWave Windows desktop release in a clean Python-free environment.
.DESCRIPTION
    PowerShell 5.1 compatible Phase 3 acceptance verifier implementing ADR-004 & Plan §5:
      1. Records binary / NSIS installer / portable ZIP sizes and SHA-256 hashes.
      2. Runs Portable-mode pass (`BiliWave.exe` + `portable.flag`) under a sanitized Python-free
         PATH and verifies `./data/library.json` v1 creation & zero plaintext secrets.
      3. Runs Installed-mode pass (`BiliWave.exe` without `portable.flag`, with `APPDATA` and
         `LOCALAPPDATA` redirected to isolated temp dirs) and verifies
         `%APPDATA%\BiliWave\library.json` and `%LOCALAPPDATA%\BiliWave\cache` creation without
         touching the user's real AppData or writing `./data`.
      4. Asserts zero `python`/`pythonw` child processes, repo `data/` untouched, and 0 lingering
         `BiliWave.exe` processes after exit.
      5. Prints a concise summary table and JSON report.
#>
[CmdletBinding()]
param(
    [string]$DistDir = "dist",
    [string]$ExePath = "",
    [int]$StartupWaitSeconds = 8,
    [switch]$Json
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function Get-DirectorySignature {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) {
        return "ABSENT"
    }
    $items = Get-ChildItem -LiteralPath $Path -Recurse -File -ErrorAction SilentlyContinue |
        Sort-Object FullName |
        ForEach-Object { "{0}|{1}|{2}" -f $_.FullName, $_.Length, $_.LastWriteTimeUtc.Ticks }
    return ($items -join "`n")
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

function Has-JsonProperty {
    param(
        [Parameter(Mandatory = $true)]$Object,
        [Parameter(Mandatory = $true)][string]$Name
    )
    if ($null -eq $Object) {
        return $false
    }
    return ($Object.PSObject.Properties.Match($Name).Count -gt 0)
}

function Test-LibraryJsonV1 {
    param([Parameter(Mandatory = $true)][string]$Path)

    $result = [PSCustomObject]@{
        exists             = $false
        schemaValid        = $false
        noPlaintextSecrets = $true
    }

    if (-not (Test-Path -LiteralPath $Path)) {
        return $result
    }

    $result.exists = $true
    try {
        $raw = Get-Content -LiteralPath $Path -Raw -Encoding UTF8
        if ($raw -match '"sessdata"\s*:\s*"[^"]+"' -or $raw -match '"biliJct"\s*:\s*"[^"]+"') {
            $result.noPlaintextSecrets = $false
        }
        $obj = $raw | ConvertFrom-Json
        $hasVersion = Has-JsonProperty -Object $obj -Name "version"
        $hasTracks = Has-JsonProperty -Object $obj -Name "tracks"
        $hasPlaylists = Has-JsonProperty -Object $obj -Name "playlists"
        $hasSettings = Has-JsonProperty -Object $obj -Name "settings"
        if ($hasVersion -and $hasTracks -and $hasPlaylists -and $hasSettings) {
            $result.schemaValid = ($obj.version -eq 1) -and ($null -ne $obj.tracks) -and ($null -ne $obj.playlists) -and ($null -ne $obj.settings)
        }
    }
    catch {
        $result.schemaValid = $false
    }

    return $result
}

function Get-PythonChildProcessCount {
    param([int]$ParentPid)
    try {
        $children = @(Get-CimInstance -ClassName Win32_Process -Filter ("ParentProcessId = {0}" -f $ParentPid) -ErrorAction SilentlyContinue)
        $pyChildren = @($children | Where-Object { $_.Name -match '^pythonw?(\.exe)?$' })
        return $pyChildren.Count
    }
    catch {
        return 0
    }
}

function Invoke-ModeVerification {
    param(
        [Parameter(Mandatory = $true)][string]$ModeName,
        [Parameter(Mandatory = $true)][string]$SandboxExe,
        [Parameter(Mandatory = $true)][string]$WorkingDir,
        [Parameter(Mandatory = $true)][string]$SanitizedPath,
        [Parameter(Mandatory = $true)][string]$ExpectedLibraryJson,
        [string]$ExpectedCacheDir = "",
        [string]$ForbiddenDir = "",
        [string]$RedirectAppData = "",
        [string]$RedirectLocalAppData = "",
        [int]$WaitSeconds = 8
    )

    $launchedOk = $false
    $libraryCreated = $false
    $librarySchemaValid = $false
    $noPlaintextSecrets = $true
    $cacheDirCreated = ([string]::IsNullOrWhiteSpace($ExpectedCacheDir))
    $forbiddenDirAbsent = $true
    $closeToTrayObserved = $false
    $pythonChildrenDetected = 0
    $lingeringProcesses = -1
    $passNotes = New-Object System.Collections.Generic.List[string]

    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $SandboxExe
    $psi.WorkingDirectory = $WorkingDir
    $psi.UseShellExecute = $false
    $psi.EnvironmentVariables["PATH"] = $SanitizedPath
    $psi.EnvironmentVariables.Remove("PYTHONHOME")
    $psi.EnvironmentVariables.Remove("PYTHONPATH")
    $psi.EnvironmentVariables.Remove("VIRTUAL_ENV")
    $psi.EnvironmentVariables.Remove("CONDA_PREFIX")

    if (-not [string]::IsNullOrWhiteSpace($RedirectAppData)) {
        $psi.EnvironmentVariables["APPDATA"] = $RedirectAppData
    }
    if (-not [string]::IsNullOrWhiteSpace($RedirectLocalAppData)) {
        $psi.EnvironmentVariables["LOCALAPPDATA"] = $RedirectLocalAppData
    }

    $proc = [System.Diagnostics.Process]::Start($psi)
    if ($null -eq $proc) {
        throw "[$ModeName] Failed to start $SandboxExe"
    }

    try {
        $deadline = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
        while ([DateTime]::UtcNow -lt $deadline) {
            if ($proc.HasExited) {
                $passNotes.Add(("[$ModeName] Process exited prematurely with code {0}." -f $proc.ExitCode)) | Out-Null
                break
            }

            $pyCount = Get-PythonChildProcessCount -ParentPid $proc.Id
            if ($pyCount -gt $pythonChildrenDetected) {
                $pythonChildrenDetected = $pyCount
            }

            $libReady = Test-Path -LiteralPath $ExpectedLibraryJson
            $cacheReady = ([string]::IsNullOrWhiteSpace($ExpectedCacheDir)) -or (Test-Path -LiteralPath $ExpectedCacheDir)
            if ($libReady -and $cacheReady) {
                break
            }
            Start-Sleep -Milliseconds 300
        }

        if (-not $proc.HasExited) {
            $launchedOk = $true
            $pyCount = Get-PythonChildProcessCount -ParentPid $proc.Id
            if ($pyCount -gt $pythonChildrenDetected) {
                $pythonChildrenDetected = $pyCount
            }
        }

        $libCheck = Test-LibraryJsonV1 -Path $ExpectedLibraryJson
        $libraryCreated = $libCheck.exists
        $librarySchemaValid = $libCheck.schemaValid
        $noPlaintextSecrets = $libCheck.noPlaintextSecrets

        if (-not [string]::IsNullOrWhiteSpace($ExpectedCacheDir)) {
            $cacheDirCreated = Test-Path -LiteralPath $ExpectedCacheDir
        }
        if (-not [string]::IsNullOrWhiteSpace($ForbiddenDir)) {
            $forbiddenDirAbsent = (-not (Test-Path -LiteralPath $ForbiddenDir))
        }

        if (-not $libraryCreated) {
            $passNotes.Add("[$ModeName] Expected library.json not created at $ExpectedLibraryJson within ${WaitSeconds}s.") | Out-Null
        }
        if ((-not [string]::IsNullOrWhiteSpace($ExpectedCacheDir)) -and (-not $cacheDirCreated)) {
            $passNotes.Add("[$ModeName] Expected cache dir not created at $ExpectedCacheDir.") | Out-Null
        }
        if (-not $forbiddenDirAbsent) {
            $passNotes.Add("[$ModeName] Unexpected directory created at $ForbiddenDir.") | Out-Null
        }

        # Attempt graceful window close first; if close-to-tray keeps it alive, record and terminate cleanly.
        if (-not $proc.HasExited) {
            try {
                if ($proc.CloseMainWindow()) {
                    Start-Sleep -Milliseconds 1500
                    if (-not $proc.HasExited) {
                        $closeToTrayObserved = $true
                    }
                }
            }
            catch {
                # Headless / no window handle yet; fall through to clean termination.
            }
        }

        if (-not $proc.HasExited) {
            Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
            $null = $proc.WaitForExit(5000)
        }
    }
    finally {
        if ($proc -and (-not $proc.HasExited)) {
            Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
            $null = $proc.WaitForExit(5000)
        }
        if ($proc) {
            $proc.Dispose()
        }
    }

    Start-Sleep -Milliseconds 500

    $remaining = @(Get-Process -Name "BiliWave" -ErrorAction SilentlyContinue | Where-Object {
        try {
            $_.Path -eq $SandboxExe
        }
        catch {
            $true
        }
    })
    $lingeringProcesses = $remaining.Count

    $modePassed = $launchedOk -and $libraryCreated -and $librarySchemaValid -and $noPlaintextSecrets -and $cacheDirCreated -and $forbiddenDirAbsent -and ($pythonChildrenDetected -eq 0) -and ($lingeringProcesses -eq 0)

    return [PSCustomObject]@{
        mode                   = $ModeName
        launchedOk             = $launchedOk
        libraryCreated         = $libraryCreated
        librarySchemaValid     = $librarySchemaValid
        noPlaintextSecrets     = $noPlaintextSecrets
        cacheDirCreated        = $cacheDirCreated
        forbiddenDirAbsent     = $forbiddenDirAbsent
        pythonChildrenDetected = $pythonChildrenDetected
        closeToTrayObserved    = $closeToTrayObserved
        lingeringProcesses     = $lingeringProcesses
        passed                 = $modePassed
        notes                  = @($passNotes)
    }
}

$RepoRoot = (Resolve-Path -LiteralPath (Split-Path -Parent $PSScriptRoot)).Path
$DesktopDir = Join-Path $RepoRoot "desktop"
$TauriConfPath = Join-Path $DesktopDir "src-tauri\tauri.conf.json"

$Version = "2.0.0"
if (Test-Path -LiteralPath $TauriConfPath) {
    $TauriConf = Get-Content -LiteralPath $TauriConfPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if ((Has-JsonProperty -Object $TauriConf -Name "version") -and (-not [string]::IsNullOrWhiteSpace([string]$TauriConf.version))) {
        $Version = [string]$TauriConf.version
    }
}

if ([System.IO.Path]::IsPathRooted($DistDir)) {
    $ResolvedDistDir = $DistDir
} else {
    $ResolvedDistDir = Join-Path $RepoRoot $DistDir
}

$InstallerPath = Join-Path $ResolvedDistDir ("BiliWave_{0}_x64-setup.exe" -f $Version)
$PortableZipPath = Join-Path $ResolvedDistDir ("BiliWave_{0}_x64-portable.zip" -f $Version)

$InstallerInfo = if (Test-Path -LiteralPath $InstallerPath) { Get-Item -LiteralPath $InstallerPath } else { $null }
$PortableZipInfo = if (Test-Path -LiteralPath $PortableZipPath) { Get-Item -LiteralPath $PortableZipPath } else { $null }

$InstallerSha = if ($InstallerInfo) { (Get-FileHash -LiteralPath $InstallerInfo.FullName -Algorithm SHA256).Hash.ToLowerInvariant() } else { $null }
$PortableZipSha = if ($PortableZipInfo) { (Get-FileHash -LiteralPath $PortableZipInfo.FullName -Algorithm SHA256).Hash.ToLowerInvariant() } else { $null }

# Build strict sanitized PATH excluding Python installations
$WinDir = $env:SystemRoot
if ([string]::IsNullOrWhiteSpace($WinDir)) {
    $WinDir = "C:\Windows"
}
$SanitizedPathDirs = @(
    (Join-Path $WinDir "System32"),
    $WinDir,
    (Join-Path $WinDir "System32\Wbem"),
    (Join-Path $WinDir "System32\WindowsPowerShell\v1.0")
)
$SanitizedPath = ($SanitizedPathDirs | Where-Object { Test-Path -LiteralPath $_ }) -join ";"

$PythonReachable = $false
foreach ($dir in $SanitizedPathDirs) {
    if ((Test-Path -LiteralPath (Join-Path $dir "python.exe")) -or (Test-Path -LiteralPath (Join-Path $dir "pythonw.exe"))) {
        $PythonReachable = $true
    }
}
$PythonExcluded = (-not $PythonReachable)

$SandboxBase = Join-Path ([System.IO.Path]::GetTempPath()) ("biliwave-verify-" + [Guid]::NewGuid().ToString("N"))
$PortableDir = Join-Path $SandboxBase "portable"
$InstalledDir = Join-Path $SandboxBase "installed"
$FakeAppData = Join-Path $SandboxBase "fake_appdata"
$FakeLocalAppData = Join-Path $SandboxBase "fake_localappdata"

New-Item -ItemType Directory -Path $PortableDir, $InstalledDir, $FakeAppData, $FakeLocalAppData -Force | Out-Null

$PortableExe = Join-Path $PortableDir "BiliWave.exe"
$PortableFlag = Join-Path $PortableDir "portable.flag"
$InstalledExe = Join-Path $InstalledDir "BiliWave.exe"

$RepoDataDir = Join-Path $RepoRoot "data"
$RepoDataBefore = Get-DirectorySignature -Path $RepoDataDir

$BinaryBytes = $null
$BinarySha = $null
$PortableResult = $null
$InstalledResult = $null
$RepoDataUntouched = $false
$TopNotes = New-Object System.Collections.Generic.List[string]

try {
    if (-not [string]::IsNullOrWhiteSpace($ExePath)) {
        if (-not (Test-Path -LiteralPath $ExePath)) {
            throw "Specified -ExePath does not exist: $ExePath"
        }
        Copy-Item -LiteralPath $ExePath -Destination $PortableExe -Force
        [System.IO.File]::WriteAllBytes($PortableFlag, [byte[]]@())
    } elseif ($PortableZipInfo) {
        Expand-Archive -LiteralPath $PortableZipInfo.FullName -DestinationPath $PortableDir -Force
    } else {
        $FallbackExe = Find-FirstExistingPath @(
            (Join-Path $DesktopDir "src-tauri\target\release\BiliWave.exe"),
            (Join-Path $DesktopDir "src-tauri\target\release\biliwave-desktop.exe"),
            (Join-Path $RepoRoot "target\release\BiliWave.exe"),
            (Join-Path $RepoRoot "target\release\biliwave-desktop.exe")
        )
        if (-not $FallbackExe) {
            throw "No portable ZIP or release BiliWave.exe found. Run scripts/build_windows.ps1 first or pass -ExePath."
        }
        Copy-Item -LiteralPath $FallbackExe -Destination $PortableExe -Force
        [System.IO.File]::WriteAllBytes($PortableFlag, [byte[]]@())
        $TopNotes.Add("Used release binary fallback (portable ZIP not yet present).") | Out-Null
    }

    if (-not (Test-Path -LiteralPath $PortableExe)) {
        throw "Portable sandbox executable missing: $PortableExe"
    }
    if (-not (Test-Path -LiteralPath $PortableFlag)) {
        throw "portable.flag missing in portable sandbox: $PortableFlag"
    }

    # Stage Installed-mode copy explicitly WITHOUT portable.flag
    Copy-Item -LiteralPath $PortableExe -Destination $InstalledExe -Force

    $BinFile = Get-Item -LiteralPath $PortableExe
    $BinaryBytes = [int64]$BinFile.Length
    $BinarySha = (Get-FileHash -LiteralPath $PortableExe -Algorithm SHA256).Hash.ToLowerInvariant()

    # Pass 1: Portable Mode (portable.flag -> ./data/library.json)
    $PortableResult = Invoke-ModeVerification `
        -ModeName "Portable" `
        -SandboxExe $PortableExe `
        -WorkingDir $PortableDir `
        -SanitizedPath $SanitizedPath `
        -ExpectedLibraryJson (Join-Path $PortableDir "data\library.json") `
        -WaitSeconds $StartupWaitSeconds

    # Pass 2: Installed Mode (no portable.flag -> %APPDATA%\BiliWave\library.json & %LOCALAPPDATA%\BiliWave\cache)
    $InstalledResult = Invoke-ModeVerification `
        -ModeName "Installed" `
        -SandboxExe $InstalledExe `
        -WorkingDir $InstalledDir `
        -SanitizedPath $SanitizedPath `
        -ExpectedLibraryJson (Join-Path $FakeAppData "BiliWave\library.json") `
        -ExpectedCacheDir (Join-Path $FakeLocalAppData "BiliWave\cache") `
        -ForbiddenDir (Join-Path $InstalledDir "data") `
        -RedirectAppData $FakeAppData `
        -RedirectLocalAppData $FakeLocalAppData `
        -WaitSeconds $StartupWaitSeconds

    $RepoDataAfter = Get-DirectorySignature -Path $RepoDataDir
    $RepoDataUntouched = ($RepoDataBefore -eq $RepoDataAfter)
}
finally {
    if (Test-Path -LiteralPath $SandboxBase) {
        Remove-Item -LiteralPath $SandboxBase -Recurse -Force -ErrorAction SilentlyContinue
    }
}

$TotalLingering = $PortableResult.lingeringProcesses + $InstalledResult.lingeringProcesses
$TotalPythonChildren = $PortableResult.pythonChildrenDetected + $InstalledResult.pythonChildrenDetected
$Passed = $PythonExcluded -and $PortableResult.passed -and $InstalledResult.passed -and $RepoDataUntouched

$AllNotes = @($TopNotes) + @($PortableResult.notes) + @($InstalledResult.notes)

$Report = [PSCustomObject]@{
    product                = "BiliWave"
    version                = $Version
    verifiedAtUtc          = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
    pythonExcluded         = $PythonExcluded
    pythonChildrenDetected = $TotalPythonChildren
    repoDataUntouched      = $RepoDataUntouched
    lingeringProcesses     = $TotalLingering
    portable               = $PortableResult
    installed              = $InstalledResult
    binaryBytes            = $BinaryBytes
    binarySha256           = $BinarySha
    installerBytes         = if ($InstallerInfo) { [int64]$InstallerInfo.Length } else { $null }
    installerSha256        = $InstallerSha
    portableZipBytes       = if ($PortableZipInfo) { [int64]$PortableZipInfo.Length } else { $null }
    portableZipSha256      = $PortableZipSha
    passed                 = $Passed
    notes                  = @($AllNotes)
}

if ($Json) {
    $Report | ConvertTo-Json -Depth 6
} else {
    $SummaryRows = @(
        [PSCustomObject]@{ Check = "Python excluded from PATH"; Result = $PythonExcluded },
        [PSCustomObject]@{ Check = "Python child processes spawned"; Result = $TotalPythonChildren },
        [PSCustomObject]@{ Check = "Portable mode pass (./data/library.json)"; Result = $PortableResult.passed },
        [PSCustomObject]@{ Check = "Installed mode pass (AppData + LocalAppData/cache)"; Result = $InstalledResult.passed },
        [PSCustomObject]@{ Check = "Repo data/ untouched"; Result = $RepoDataUntouched },
        [PSCustomObject]@{ Check = "Lingering BiliWave.exe processes"; Result = $TotalLingering },
        [PSCustomObject]@{ Check = "Overall Gate"; Result = $(if ($Passed) { "PASS" } else { "FAIL" }) }
    )
    $SummaryRows | Format-Table -AutoSize
    Write-Host "JSON Report:"
    $Report | ConvertTo-Json -Depth 6
}

if (-not $Passed) {
    exit 1
}
exit 0
