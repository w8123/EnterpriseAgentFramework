<#
.SYNOPSIS
Run the offline synthetic Word compatibility gate on Windows. WPS must have no active session.
.DESCRIPTION
Use a machine with Chrome, WPS, Poppler pdftotext, the named Windows fonts, Node 22.3+
and Python 3.11+. Run npm ci --ignore-scripts and pip install -r requirements.txt here first.
The build clones the pinned EigenPal tag if -Source is omitted. Use a clean sparse checkout
of packages/core for offline runs. No Office files outside .work/input are used as inputs.
.EXAMPLE
pwsh -File ./verify.ps1 -Source C:\test\eigenpal-v2.45.1
.EXAMPLE
pwsh -File ./verify.ps1 -Source C:\test\eigenpal-v2.45.1 -WpsOptical
#>
param([string]$Source, [string]$Python = 'python', [switch]$WpsOptical)
$ErrorActionPreference = 'Stop'
$env:PYTHONUTF8 = '1'
function Assert-WordCommand([string]$Label) {
    if ($LASTEXITCODE -ne 0) { throw "$Label failed with status $LASTEXITCODE" }
}
$buildArgs = @()
if ($Source) { $buildArgs += (Resolve-Path -LiteralPath $Source).Path }
if ($WpsOptical) { $buildArgs += '--wps' }
Push-Location $PSScriptRoot
try {
    [void](Get-Command pdftotext)
    & $Python -c "import docx, lxml, pypdfium2"
    Assert-WordCommand 'Python dependencies'
    node build.mjs @buildArgs
    Assert-WordCommand 'Build'
    & $Python fixtures.py
    Assert-WordCommand 'Fixtures'
    & ./desktop.ps1 -Variant input
    foreach ($variant in 'upstream','patched') {
        node probe.mjs $variant
        Assert-WordCommand $variant
    }
    node --test automation.test.mjs
    Assert-WordCommand 'Review and editing'
    & ./desktop.ps1 -Variant patched
    & ./desktop.ps1 -Variant edit
    & $Python raster.py
    Assert-WordCommand 'PDF rasters'
    & $Python check.py
    Assert-WordCommand 'Cross-checks'
} finally {
    Pop-Location
}
