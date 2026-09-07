<#
.SYNOPSIS
  Pull device-generated fixtures and promote them into Player test resources.

.DESCRIPTION
  Preferred device path (survives app uninstall):
    /sdcard/Download/asr-fixtures/<name>/

  Validates generation freshness via summary.json:
    runId, generatedAtMs, deviceFingerprint, recorderVersion, replaySha256

  Default: copy into fixtures/.generated/<name>/ after contract checks.
  With -Promote: also copy into
    SessionReplayPlayer/shared/src/commonTest/resources/fixtures/v1/<name>/
  Refuse overwrite unless -Replace is set.

.PARAMETER Name
  Fixture directory name (e.g. basic-view).

.PARAMETER Promote
  Copy validated artifacts into Player commonTest resources.

.PARAMETER Replace
  Allow replacing an existing formal fixture directory.

.PARAMETER ExpectedRunId
  Optional. When set, summary.runId must match exactly (guards against stale Downloads).

.PARAMETER MaxAgeMinutes
  Reject summary.generatedAtMs older than this many minutes (default 120).

.PARAMETER AllowStale
  Skip the MaxAgeMinutes freshness check (still requires summary + SHA-256).
#>
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[a-z0-9]+(?:-[a-z0-9]+)*$')]
    [string]$Name,

    [switch]$Promote,
    [switch]$Replace,
    [switch]$AllowStale,

    [string]$ExpectedRunId = "",
    [int]$MaxAgeMinutes = 120,

    [string]$PackageId = "fun.abbas.replay",
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "../..")).Path
)

$ErrorActionPreference = "Stop"

function Fail([string]$Kind, [string]$Message) {
    Write-Error "$Kind`: fixtureId=v1/$Name — $Message"
    exit 1
}

# Preferred: MediaStore Downloads mirror written by instrumentation (survives uninstall).
# Fallback: app-specific external files (only if the package is still installed).
$deviceDirs = @(
    "/sdcard/Download/asr-fixtures/$Name",
    "/storage/emulated/0/Download/asr-fixtures/$Name",
    "/sdcard/asr-fixtures/$Name",
    "/sdcard/Android/data/$PackageId/files/fixtures/$Name",
    "/storage/emulated/0/Android/data/$PackageId/files/fixtures/$Name"
)
$generatedDir = Join-Path $RepoRoot "fixtures/.generated/$Name"
$formalDir = Join-Path $RepoRoot "SessionReplayPlayer/shared/src/commonTest/resources/fixtures/v1/$Name"
$staging = Join-Path $env:TEMP "asr-fixture-$Name-$(Get-Random)"

New-Item -ItemType Directory -Force -Path $staging | Out-Null
try {
    $pulled = $false
    foreach ($deviceDir in $deviceDirs) {
        Write-Host "Trying pull $deviceDir ..."
        Get-ChildItem $staging -Force -ErrorAction SilentlyContinue | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
        # adb writes progress to stderr; invoke via cmd to avoid PowerShell NativeCommandError.
        cmd /c "adb pull `"$deviceDir/.`" `"$staging`" >nul 2>&1"
        # Drop MediaStore duplicate names like "summary (1).json" if a clean wipe failed earlier.
        Get-ChildItem $staging -File -ErrorAction SilentlyContinue |
            Where-Object { $_.BaseName -match ' \(\d+\)$' } |
            Remove-Item -Force
        $hasReplay = Test-Path (Join-Path $staging "$Name.replay")
        $hasAlias = Test-Path (Join-Path $staging "$Name.replay.json")
        if (($LASTEXITCODE -eq 0) -and ($hasReplay -or $hasAlias)) {
            $pulled = $true
            break
        }
    }
    if (-not $pulled) {
        Fail "GenerationFailed" "adb pull failed for all candidate device paths"
    }

    $replay = Join-Path $staging "$Name.replay"
    $replayJsonAlias = Join-Path $staging "$Name.replay.json"
    if (-not (Test-Path $replay) -and (Test-Path $replayJsonAlias)) {
        Rename-Item -Path $replayJsonAlias -NewName "$Name.replay"
    }
    $manifestPath = Join-Path $staging "manifest.json"
    $expectedPath = Join-Path $staging "expected.json"
    $summaryPath = Join-Path $staging "summary.json"

    if (-not (Test-Path $replay) -or (Get-Item $replay).Length -le 0) {
        Fail "GenerationFailed" "replay missing or empty"
    }
    if (-not (Test-Path $manifestPath) -or -not (Test-Path $expectedPath)) {
        Fail "ContractFailed" "manifest.json or expected.json missing"
    }
    if (-not (Test-Path $summaryPath)) {
        Fail "ContractFailed" "summary.json missing (refuse promoting without freshness metadata)"
    }

    $manifest = Get-Content -Raw -Encoding UTF8 $manifestPath | ConvertFrom-Json
    $expected = Get-Content -Raw -Encoding UTF8 $expectedPath | ConvertFrom-Json
    $summary = Get-Content -Raw -Encoding UTF8 $summaryPath | ConvertFrom-Json
    $replayJson = Get-Content -Raw -Encoding UTF8 $replay | ConvertFrom-Json

    if ($manifest.fixtureId -ne "v1/$Name") {
        Fail "ContractFailed" "manifest.fixtureId must be v1/$Name"
    }
    if ($manifest.replayFile -ne "$Name.replay") {
        Fail "ContractFailed" "manifest.replayFile must be $Name.replay"
    }
    if ($manifest.format -ne $replayJson.format -or [int]$manifest.version -ne [int]$replayJson.version) {
        Fail "ContractFailed" "manifest format/version mismatch with replay"
    }
    if ($expected.fixtureId -ne $manifest.fixtureId) {
        Fail "ContractFailed" "expected.fixtureId mismatch"
    }

    # --- Freshness / anti-stale checks (P1) ---
    if (-not $summary.runId) {
        Fail "ContractFailed" "summary.runId missing"
    }
    if (-not $summary.generatedAtMs) {
        Fail "ContractFailed" "summary.generatedAtMs missing"
    }
    if (-not $summary.deviceFingerprint) {
        Fail "ContractFailed" "summary.deviceFingerprint missing"
    }
    if (-not $summary.replaySha256) {
        Fail "ContractFailed" "summary.replaySha256 missing"
    }
    if (-not $summary.recorderVersion) {
        Fail "ContractFailed" "summary.recorderVersion missing"
    }
    if ($summary.fixtureId -ne $manifest.fixtureId -or $summary.scenario -ne $Name) {
        Fail "ContractFailed" "summary fixtureId/scenario mismatch"
    }
    if ($summary.recorderVersion -ne $manifest.producer.recorderVersion) {
        Fail "ContractFailed" "summary.recorderVersion != manifest.producer.recorderVersion"
    }
    if ($summary.recorderVersion -ne $replayJson.header.recorderVersion) {
        Fail "ContractFailed" "summary.recorderVersion != replay.header.recorderVersion"
    }

    $actualSha = (Get-FileHash -Path $replay -Algorithm SHA256).Hash.ToLowerInvariant()
    $expectedSha = ([string]$summary.replaySha256).ToLowerInvariant()
    if ($actualSha -ne $expectedSha) {
        Fail "ContractFailed" "replay SHA-256 mismatch (summary=$expectedSha actual=$actualSha)"
    }

    if ($ExpectedRunId -and $summary.runId -ne $ExpectedRunId) {
        Fail "ContractFailed" "summary.runId=$($summary.runId) != ExpectedRunId=$ExpectedRunId (stale Downloads?)"
    }

    if (-not $AllowStale) {
        $ageMs = [int64]([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()) - [int64]$summary.generatedAtMs
        $maxAgeMs = [int64]$MaxAgeMinutes * 60L * 1000L
        if ($ageMs -lt 0) {
            Fail "ContractFailed" "summary.generatedAtMs is in the future"
        }
        if ($ageMs -gt $maxAgeMs) {
            Fail "ContractFailed" ("summary is stale: age={0:N0}min max={1}min runId={2} (re-run instrumentation or pass -AllowStale)" -f ($ageMs / 60000.0), $MaxAgeMinutes, $summary.runId)
        }
    }

    Write-Host ("Freshness OK: runId={0} ageMin={1} sha={2}..." -f $summary.runId, [math]::Round((([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()) - [int64]$summary.generatedAtMs) / 60000.0, 1), $actualSha.Substring(0,12))

    $absLeak = Select-String -Path $manifestPath, $expectedPath -Pattern '([A-Za-z]:\\| /data/|/storage/)' -SimpleMatch:$false
    if ($absLeak) {
        Fail "ContractFailed" "manifest/expected contain device or absolute paths"
    }

    if (Test-Path $generatedDir) {
        Remove-Item -Recurse -Force $generatedDir
    }
    New-Item -ItemType Directory -Force -Path $generatedDir | Out-Null
    Copy-Item (Join-Path $staging "*") $generatedDir -Force
    Write-Host "Wrote $generatedDir"

    if ($Promote) {
        if ((Test-Path $formalDir) -and -not $Replace) {
            Fail "ContractFailed" "formal fixture exists; pass -Replace to overwrite"
        }
        if (Test-Path $formalDir) {
            Remove-Item -Recurse -Force $formalDir
        }
        New-Item -ItemType Directory -Force -Path $formalDir | Out-Null
        Copy-Item (Join-Path $generatedDir "$Name.replay") $formalDir
        Copy-Item (Join-Path $generatedDir "manifest.json") $formalDir
        Copy-Item (Join-Path $generatedDir "expected.json") $formalDir
        # summary.json is generation metadata; keep out of formal Player resources.
        Write-Host "Promoted to $formalDir"
    }
}
finally {
    if (Test-Path $staging) {
        Remove-Item -Recurse -Force $staging
    }
}
