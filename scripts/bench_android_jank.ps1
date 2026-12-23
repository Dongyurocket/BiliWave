#requires -Version 5.1
<#
Run on an unlocked portrait test device with notification prompts handled.
Seed a visible multi-part collection, swipe-enabled single rows, playlists,
and a playable queue (or playable first row). Use a fresh test profile with
system theme. T18 ends in system mode. Missing prerequisites produce WARN.
#>
[CmdletBinding()]
param(
    [string]$Serial = "",
    [string]$ApkPath = "",
    [string]$OutputDir = "",
    [ValidateRange(0, 100)][double]$MaxJankyPct = 10.0,
    [switch]$SkipScreenRecord
)

$ErrorActionPreference = 'Stop'
$package = 'com.biliwave.android'
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
if (!$OutputDir) {
    $OutputDir = Join-Path $PSScriptRoot "../android/build/bench-jank-$stamp"
}
$OutputDir = (New-Item -ItemType Directory -Path $OutputDir -Force).FullName
$rows = [Collections.Generic.List[object]]::new()
$invariant = [Globalization.CultureInfo]::InvariantCulture

function Invoke-Adb {
    $target = @()
    if ($Serial) { $target = @('-s', $Serial) }
    $output = & adb.exe @target @args 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb $($args -join ' ') failed ($LASTEXITCODE): $($output -join ' ')" }
    ($output | ForEach-Object { "$_" }) -join "`n"
}

function Assert-Foreground {
    $windows = Invoke-Adb shell dumpsys window windows
    if ($windows -notmatch 'mCurrentFocus=') { $windows = Invoke-Adb shell dumpsys window }
    if ($windows -notmatch 'mCurrentFocus=[^\r\n]*\bcom\.biliwave\.android/') {
        throw 'App is not focused. Check lock screen, permission dialogs or crash.'
    }
}

function Read-Ui {
    # exec-out has no controlling terminal on some devices.
    $uiPath = "/data/local/tmp/biliwave-$stamp.xml"
    try {
        $null = Invoke-Adb shell uiautomator dump $uiPath
        $dump = Invoke-Adb exec-out cat $uiPath
    } finally {
        $null = Invoke-Adb shell rm -f $uiPath
    }
    if ($dump -notmatch '(?s)<hierarchy\b.*?</hierarchy>') { throw 'UI dump unavailable' }
    $xml = [xml]$Matches[0]
    $xml.SelectNodes('//node')
}

function Find-Point($Nodes, [string]$Label, [switch]$Optional, [switch]$Bottom) {
    $points = foreach ($node in $Nodes) {
        if ($node.package -ne $package) { continue }
        if ($node.text -ne $Label -and $node.'content-desc' -ne $Label -and $node.class -ne $Label) { continue }
        if ($node.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
            $x = [int]( ([int]$Matches[1] + [int]$Matches[3]) / 2 )
            $y = [int]( ([int]$Matches[2] + [int]$Matches[4]) / 2 )
            if ($x -gt 0 -and $y -gt 0) { [pscustomobject]@{ X = $x; Y = $y } }
        }
    }
    if (!$points) {
        if (!$Optional) { throw "Control unavailable: $Label" }
        return
    }
    if ($Bottom) { return $points | Sort-Object Y -Descending | Select-Object -First 1 }
    $points | Sort-Object Y | Select-Object -First 1
}

function Tap($Point) {
    $null = Invoke-Adb shell input tap $Point.X $Point.Y
    Start-Sleep -Milliseconds 320
}

function Select-Tab([string]$Label) {
    Tap (Find-Point (Read-Ui) $Label -Bottom)
}

function Swipe($X1, $Y1, $X2, $Y2, $Duration = 300) {
    $null = Invoke-Adb shell input swipe ([int]($width*$X1)) ([int]($height*$Y1)) ([int]($width*$X2)) ([int]($height*$Y2)) $Duration
    Start-Sleep -Milliseconds 350
}

function Scroll-List {
    Swipe 0.5 0.72 0.5 0.24
    Swipe 0.5 0.24 0.5 0.72
}

function Show-Mini {
    $nodes = Read-Ui
    $collapse = Find-Point $nodes '收起播放页' -Optional
    if ($collapse) {
        Tap $collapse
        $nodes = Read-Ui
    }
    $queue = Find-Point $nodes '播放队列' -Optional
    if (!$queue) {
        $row = Find-Point $nodes '更多操作'
        Tap @{ X = [int]($width*0.35); Y = $row.Y }
        $queue = Find-Point (Read-Ui) '播放队列'
    }
    @{ X = [int]($width*0.25); Y = $queue.Y }
}

function Show-Player {
    if (!(Find-Point (Read-Ui) '收起播放页' -Optional)) { Tap (Show-Mini) }
    $null = Find-Point (Read-Ui) '收起播放页'
}

function Read-Metric([string]$Dump, [string]$Label) {
    if ($Dump -match "(?m)^\s*${Label}:\s*(\d+)") { return [long]$Matches[1] }
}

function Save-Report {
    $rows | Export-Csv -NoTypeInformation -Encoding UTF8 -LiteralPath (Join-Path $OutputDir 'results.csv')
    $headers = $rows[0].PSObject.Properties.Name
    $lines = @(
        '# BiliWave Android jank'
        ''
        "Device $Serial | ${width}x${height} | $stamp | WARN above $MaxJankyPct% or incomplete measurement"
        ''
        'Percentiles in ms. MaxSkippedFrames uses app-process Choreographer logs (0 if no skipped-frame message).'
        ''
        "| $($headers -join ' | ') |"
        "| $(($headers | ForEach-Object { '---' }) -join ' | ') |"
        foreach ($row in $rows) {
            $values = foreach ($key in $headers) {
                if ($null -eq $row.$key) { '-' } else { [string]$row.$key -replace '[|\r\n]', ' ' }
            }
            "| $($values -join ' | ') |"
        }
    )
    $lines | Set-Content -LiteralPath (Join-Path $OutputDir 'report.md') -Encoding UTF8
}

function Measure-Scenario([string]$Name, [scriptblock]$Action, [scriptblock]$Prepare = {}, [scriptblock]$Verify = {}) {
    Write-Host $Name
    $result = [ordered]@{
        Scenario = $Name; TotalFrames = $null; JankyFrames = $null; JankyPct = $null
        P50 = $null; P90 = $null; P95 = $null; P99 = $null
        SlowUI = $null; SlowDraw = $null; MissedVsync = $null; MaxSkippedFrames = $null
        Status = 'WARN'; Note = ''
    }
    $recorder = $null
    $remote = "/sdcard/biliwave-$stamp.mp4"
    try {
        Assert-Foreground
        . $Prepare
        Assert-Foreground
        if ($Name -eq 'T09_PlayerSwipeDownDismiss' -and !$SkipScreenRecord) {
            $recorder = Start-Process adb.exe -ArgumentList @('-s',$Serial,'shell','screenrecord','--time-limit','6',$remote) -WindowStyle Hidden -PassThru
            Start-Sleep -Milliseconds 750
        }
        $null = Invoke-Adb shell dumpsys gfxinfo $package reset
        $since = (Invoke-Adb shell date '+%s.%3N').Trim()
        . $Action
        if ($Name -ne 'T12_PlayingIdleEQ') { Start-Sleep -Milliseconds 400 }
        Assert-Foreground
        $gfx = Invoke-Adb shell dumpsys gfxinfo $package
        $result.TotalFrames = Read-Metric $gfx 'Total frames rendered'
        $result.JankyFrames = Read-Metric $gfx 'Janky frames'
        foreach ($p in 50,90,95,99) {
            $result["P$p"] = Read-Metric $gfx "${p}th percentile"
        }
        $result.SlowUI = Read-Metric $gfx 'Number Slow UI thread'
        $result.SlowDraw = Read-Metric $gfx 'Number Slow issue draw commands'
        $result.MissedVsync = Read-Metric $gfx 'Number Missed Vsync'
        if ($result.TotalFrames -gt 0 -and $null -ne $result.JankyFrames) {
            $pct = 100.0 * $result.JankyFrames / $result.TotalFrames
            $result.JankyPct = $pct.ToString('F2', $invariant)
        }
        $appPid = (Invoke-Adb shell pidof -s $package).Trim()
        if ($since -notmatch '^\d+\.\d+$' -or $appPid -notmatch '^\d+$') { throw 'Invalid clock or PID' }
        $logs = Invoke-Adb logcat -d -T $since "--pid=$appPid" 'Choreographer:I' '*:S'
        $result.MaxSkippedFrames = 0
        foreach ($skip in [regex]::Matches($logs, 'Skipped\s+(\d+)\s+frames')) {
            $result.MaxSkippedFrames = [Math]::Max([int]$result.MaxSkippedFrames, [int]$skip.Groups[1].Value)
        }
        . $Verify
        if ($result.Values -contains $null) { throw 'Missing gfxinfo counters or zero rendered frames' }
        if ($pct -le $MaxJankyPct) { $result.Status = 'PASS' }
    } catch {
        $result.Note += " $($_.Exception.Message)"
    } finally {
        if ($recorder) {
            try {
                if (!$recorder.WaitForExit(12000) -or $recorder.ExitCode -ne 0) { throw 'screenrecord failed' }
                $null = Invoke-Adb pull $remote (Join-Path $OutputDir "$Name.mp4")
                $null = Invoke-Adb shell rm -f $remote
            } catch {
                $result.Status = 'WARN'
                $result.Note += " $($_.Exception.Message)"
            }
        }
        $result.Note = $result.Note.Trim()
        $rows.Add([pscustomobject]$result)
        Save-Report
    }
}

$oldEncoding = [Console]::OutputEncoding
try {
    [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
    if (!$Serial) {
        if ((Invoke-Adb devices) -notmatch '(?m)^(\S+)\s+device\s*$') { throw 'No online adb device' }
        $Serial = $Matches[1]
    }
    if ($ApkPath) {
        $install = Invoke-Adb install -r (Resolve-Path -LiteralPath $ApkPath).Path
        if ($install -notmatch 'Success') { throw 'APK install failed' }
    }
    try { $null = Invoke-Adb shell pm grant $package android.permission.POST_NOTIFICATIONS } catch {}
    $sizes = [regex]::Matches((Invoke-Adb shell wm size), '(\d+)x(\d+)')
    if (!$sizes.Count) { throw 'Cannot read wm size' }
    $size = $sizes[$sizes.Count - 1]
    $width = [int]$size.Groups[1].Value
    $height = [int]$size.Groups[2].Value
    $densities = [regex]::Matches((Invoke-Adb shell wm density), '\d+')
    if (!$densities.Count) { throw 'Cannot read wm density' }
    $density = [int]$densities[$densities.Count - 1].Value / 160.0
    $activity = "$package/.MainActivity"
    $null = Invoke-Adb shell am start -W -n $activity

    Measure-Scenario T01_ColdStart {
        $null = Invoke-Adb shell am force-stop $package
        $launch = Invoke-Adb shell am start -W -n $activity
        if ($launch -match 'TotalTime:\s*(\d+)') { $result.Note = "Cold start $($Matches[1]) ms" }
    }
    Measure-Scenario T02_TabSwitch -Prepare {
        $nodes = Read-Ui
        $tabs = foreach ($label in '发现','歌单','设置','曲库') { Find-Point $nodes $label -Bottom }
    } -Action {
        foreach ($point in ($tabs + $tabs)) { Tap $point }
    }
    Measure-Scenario T03_LibraryFilters -Prepare {
        Select-Tab '曲库'
        $nodes = Read-Ui
        $filters = foreach ($label in '收藏','已缓存','全部') { Find-Point $nodes $label }
    } -Action {
        foreach ($point in $filters) { Tap $point }
    }
    Measure-Scenario T04_CollectionToggle -Prepare {
        $expand = Find-Point (Read-Ui) '展开分 P'
    } -Action {
        1..2 | ForEach-Object {
            Tap $expand
            Tap (Find-Point (Read-Ui) '收起分 P')
        }
    }
    Measure-Scenario T05_RowSwipe -Prepare {
        $rowY = (Find-Point (Read-Ui) '更多操作').Y / $height
    } -Action {
        Swipe 0.55 $rowY 0.42 $rowY
        Swipe 0.42 $rowY 0.55 $rowY
    }
    Measure-Scenario T06_SearchIME -Prepare {
        $search = Find-Point (Read-Ui) '搜索曲库'
    } -Action {
        Tap $search
        Tap (Find-Point (Read-Ui) 'android.widget.EditText')
        $null = Invoke-Adb shell input text offline
        Start-Sleep -Milliseconds 350
        $imeShown = (Invoke-Adb shell dumpsys input_method) -match 'mInputShown=true'
        if ($imeShown) {
            $null = Invoke-Adb shell input keyevent BACK
            Start-Sleep -Milliseconds 350
        }
        Tap $search
    } -Verify {
        if (Find-Point (Read-Ui) 'android.widget.EditText' -Optional) { throw 'Search still open' }
        if (!$imeShown) { throw 'Soft keyboard not observed' }
    }
    Measure-Scenario T07_PlayerExpand -Prepare {
        $mini = Show-Mini
    } -Action {
        1..2 | ForEach-Object {
            Tap $mini
            Tap (Find-Point (Read-Ui) '收起播放页')
        }
    }
    Measure-Scenario T08_PlayerSwipeDownPartial -Prepare { Show-Player } -Action {
        Swipe 0.5 0.26 0.5 (0.26 + 72*$density/$height) 650
    } -Verify { $null = Find-Point (Read-Ui) '收起播放页' }
    Measure-Scenario T09_PlayerSwipeDownDismiss -Prepare { Show-Player } -Action {
        Swipe 0.5 0.24 0.5 0.83 1450
    } -Verify {
        $nodes = Read-Ui
        if (Find-Point $nodes '收起播放页' -Optional) { throw 'Sheet did not dismiss' }
        $null = Find-Point $nodes '播放队列'
    }
    Measure-Scenario T10_PlayerCoverHorizSwipe -Prepare { Show-Player } -Action {
        Swipe 0.78 0.34 0.22 0.34
        Swipe 0.22 0.34 0.78 0.34
    }
    Measure-Scenario T11_PlayerCoverLyrics -Prepare {
        Show-Player
        $nodes = Read-Ui
        $cover = Find-Point $nodes '封面'
        $lyrics = Find-Point $nodes '歌词'
    } -Action {
        1..3 | ForEach-Object {
            Tap $lyrics
            Tap $cover
        }
    }
    Measure-Scenario T12_PlayingIdleEQ -Prepare {
        $null = Show-Mini
        $nodes = Read-Ui
        if (!(Find-Point $nodes '暂停' -Optional)) {
            Tap (Find-Point $nodes '播放' -Bottom)
            Start-Sleep -Seconds 2
        }
        $null = Find-Point (Read-Ui) '暂停'
    } -Action { Start-Sleep -Seconds 3 } -Verify { $null = Find-Point (Read-Ui) '暂停' }
    Measure-Scenario T13_QueueSheet -Prepare {
        $null = Show-Mini
        $queue = Find-Point (Read-Ui) '播放队列'
    } -Action {
        1..2 | ForEach-Object {
            Tap $queue
            $null = Find-Point (Read-Ui) '清空队列'
            Swipe 0.5 0.84 0.5 0.56
            $null = Invoke-Adb shell input keyevent BACK
            Start-Sleep -Milliseconds 450
        }
    }
    Measure-Scenario T14_DiscoverSubTabs -Prepare {
        Select-Tab '发现'
        $nodes = Read-Ui
        $subtabs = foreach ($label in '收藏夹','搜索','推荐') { Find-Point $nodes $label }
    } -Action {
        foreach ($point in $subtabs) { Tap $point }
    }
    Measure-Scenario T15_DiscoverScroll -Prepare {
        Tap (Find-Point (Read-Ui) '推荐')
    } -Action {
        1..3 | ForEach-Object {
            Swipe 0.8 0.29 0.2 0.29
            Scroll-List
        }
    }
    Measure-Scenario T16_PlaylistsScroll -Prepare { Select-Tab '歌单' } -Action { Scroll-List }
    Measure-Scenario T17_SettingsScroll -Prepare { Select-Tab '设置' } -Action { Scroll-List }
    Measure-Scenario T18_ThemeSwitch -Prepare {
        for ($attempt = 0; $attempt -lt 5; $attempt++) {
            $nodes = Read-Ui
            $dark = Find-Point $nodes '深色' -Optional
            if ($dark -and $dark.Y -lt 0.75*$height) { break }
            Swipe 0.5 0.65 0.5 0.44 550
        }
        if (!$dark) { throw 'Theme controls unavailable' }
        $light = Find-Point $nodes '浅色'
        $system = Find-Point $nodes '跟随系统'
    } -Action {
        Tap $dark
        Tap $light
        Tap $system
    }
    $rows | Format-Table Scenario, TotalFrames, JankyPct, P95, Status, Note -AutoSize
    Write-Host "Reports: $OutputDir"
} finally {
    [Console]::OutputEncoding = $oldEncoding
}
