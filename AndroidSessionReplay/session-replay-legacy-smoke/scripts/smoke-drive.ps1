# API 19 legacy smoke driver
$ErrorActionPreference = "Continue"
$pkg = "fun.abbas.replay.legacy.smoke"
$dumpRemote = "/sdcard/uidump.xml"
$dumpLocal = Join-Path $env:TEMP "uidump-legacy.xml"

function Pull-Ui {
    adb shell uiautomator dump $dumpRemote | Out-Null
    adb pull $dumpRemote $dumpLocal 2>$null | Out-Null
    return [IO.File]::ReadAllText($dumpLocal)
}

function Find-Bounds([string]$xml, [string]$exactText) {
    # Match either text-then-bounds or bounds-then-text on same node (no nested >)
    $esc = [regex]::Escape($exactText)
    $p1 = "text=`"$esc`"([^>]*)bounds=`"\[(\d+),(\d+)\]\[(\d+),(\d+)\]""
    $m = [regex]::Match($xml, $p1)
    if ($m.Success) {
        return @{
            X1 = [int]$m.Groups[2].Value; Y1 = [int]$m.Groups[3].Value
            X2 = [int]$m.Groups[4].Value; Y2 = [int]$m.Groups[5].Value
        }
    }
    $p2 = "bounds=`"\[(\d+),(\d+)\]\[(\d+),(\d+)\]`"([^>]*)text=`"$esc`""
    $m = [regex]::Match($xml, $p2)
    if ($m.Success) {
        return @{
            X1 = [int]$m.Groups[1].Value; Y1 = [int]$m.Groups[2].Value
            X2 = [int]$m.Groups[3].Value; Y2 = [int]$m.Groups[4].Value
        }
    }
    return $null
}

function Tap-Label([string]$label) {
    $xml = Pull-Ui
    $b = Find-Bounds $xml $label
    if ($null -eq $b) {
        Write-Host "FAIL tap not found: $label"
        return $false
    }
    $x = [int](($b.X1 + $b.X2) / 2)
    $y = [int](($b.Y1 + $b.Y2) / 2)
    Write-Host "TAP $label @ $x,$y"
    adb shell input tap $x $y | Out-Null
    return $true
}

function Read-Status {
    $xml = Pull-Ui
    $m = [regex]::Match($xml, 'text="((?:Idle|Starting|Recording|Stopping|Stopped|Recover|Staged|Startup)[^"]*)"')
    if ($m.Success) { return $m.Groups[1].Value }
    $all = [regex]::Matches($xml, 'text="([^"]{8,})"') | ForEach-Object { $_.Groups[1].Value }
    return ($all -join " || ")
}

function List-Replays {
    Write-Host "--- files/replays ---"
    adb shell "run-as $pkg ls -la files/replays" 2>&1 | ForEach-Object { Write-Host $_ }
}

function Clear-Replays {
    adb shell "run-as $pkg sh -c 'rm -f files/replays/*'" 2>&1 | Out-Null
}

Write-Host "STATUS0: $(Read-Status)"
Write-Host "=== Start ==="
Tap-Label "Start" | Out-Null
Start-Sleep -Seconds 2
Write-Host "STATUS1: $(Read-Status)"
Write-Host "=== Stop ==="
Tap-Label "Stop" | Out-Null
Start-Sleep -Seconds 4
Write-Host "STATUS2: $(Read-Status)"
List-Replays
