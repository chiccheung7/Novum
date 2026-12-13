[CmdletBinding()]
param([switch]$Check)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$targetRoot = Join-Path $repoRoot 'docs/ui-review/assets'
$assets = @(
    @{ Source = 'feature/home/build/reports/ui-preview/home-modal-collapsed.png'; Name = 'home-modal-collapsed.png' }
    @{ Source = 'feature/home/build/reports/ui-preview/home-modal-expanded.png'; Name = 'home-modal-expanded.png' }
    @{ Source = 'feature/detail/build/reports/ui-preview/detail-content-template.png'; Name = 'detail-content-template.png' }
    @{ Source = 'feature/detail/build/reports/ui-preview/detail-cast-template.png'; Name = 'detail-cast-template.png' }
    @{ Source = 'feature/detail/build/reports/ui-preview/detail-cast-restored.png'; Name = 'detail-cast-restored.png' }
    @{ Source = 'app/build/reports/ui-preview/settings-playback.png'; Name = 'settings-playback.png' }
    @{ Source = 'app/build/reports/ui-preview/search-history.png'; Name = 'search-history.png' }
    @{ Source = 'feature/player/build/reports/ui-preview/player-osd-960.png'; Name = 'player-osd-960.png' }
    @{ Source = 'feature/player/build/reports/ui-preview/player-osd-selected.png'; Name = 'player-osd-selected.png' }
    @{ Source = 'feature/player/build/reports/ui-preview/player-exit-alert.png'; Name = 'player-exit-alert.png' }
    @{ Source = 'app/build/reports/ui-preview/search-voice.png'; Name = 'search-voice.png' }
)

$missingSources = @($assets | Where-Object {
    -not (Test-Path -LiteralPath (Join-Path $repoRoot $_.Source) -PathType Leaf)
})
if ($missingSources.Count -gt 0) {
    $missingSources | ForEach-Object { Write-Output ("Missing source: {0}" -f $_.Source) }
    throw 'Generate all eleven source previews before syncing or checking assets.'
}

if (-not $Check) {
    New-Item -ItemType Directory -Path $targetRoot -Force | Out-Null
    foreach ($asset in $assets) {
        Copy-Item -LiteralPath (Join-Path $repoRoot $asset.Source) -Destination (Join-Path $targetRoot $asset.Name) -Force
    }
}

$failures = 0
foreach ($asset in $assets) {
    $target = Join-Path $targetRoot $asset.Name
    if (-not (Test-Path -LiteralPath $target -PathType Leaf)) {
        Write-Output ("{0}: MISSING" -f $asset.Name)
        $failures++
        continue
    }
    $sourceHash = (Get-FileHash -LiteralPath (Join-Path $repoRoot $asset.Source) -Algorithm SHA256).Hash
    $targetHash = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash
    if ($sourceHash -ne $targetHash) {
        Write-Output ("{0}: OUTDATED (SHA-256 differs)" -f $asset.Name)
        $failures++
    } else {
        Write-Output ("{0}: OK" -f $asset.Name)
    }
}
if ($failures -gt 0) { throw ("Asset check failed: {0} missing or outdated file(s)." -f $failures) }
Write-Output 'All 11 assets match their source previews (SHA-256).'
