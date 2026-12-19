<#
.SYNOPSIS
  Verify the built UMD SDK with synthetic fixtures or trusted offline copies.
  Requires the same Windows tools as verify.ps1 and a built Documents SDK.
  The new private run directory contains the source copies, PDFs and text.
#>
param([Parameter(Mandatory)][string]$RunDirectory, [string]$TrustedCorpus, [string]$Python='python')
$ErrorActionPreference = 'Stop'
$env:PYTHONUTF8 = '1'
function Assert-RoundtripStep([string]$Name) {
    if ($LASTEXITCODE -ne 0) { throw "$Name failed with code $LASTEXITCODE" }
}
if (Test-Path -LiteralPath $RunDirectory) { throw 'Select a fresh run directory.' }
$run = [IO.Path]::GetFullPath($RunDirectory, $PWD.Path)
$project = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if ($run.StartsWith(($project + [IO.Path]::DirectorySeparatorChar), [StringComparison]::OrdinalIgnoreCase)) {
    throw 'The private output directory must be outside this repository.'
}
if ($TrustedCorpus) { $source = (Resolve-Path -LiteralPath $TrustedCorpus).Path }
Push-Location $PSScriptRoot
try {
    [void](Get-Command pdftotext)
    [void](Get-Command node)
    if (!(Test-Path -LiteralPath '../../ai-admin-front/dist-sdk/documents/reachai-documents.umd.js')) {
        throw 'Run npm run build:documents in ai-admin-front first.'
    }
    if ($TrustedCorpus) { & $Python roundtrip.py $run --prepare $source }
    else { & $Python long_fixtures.py $run }
    Assert-RoundtripStep 'Stage inputs'
    & ./desktop.ps1 -Corpus $run -Variant input -Python $Python
    node roundtrip.mjs $run
    Assert-RoundtripStep 'SDK edit and reopen'
    & ./desktop.ps1 -Corpus $run -Variant edit -Python $Python
    & $Python roundtrip.py $run
    Assert-RoundtripStep 'Desktop comparison (2 means shifted text)'
} finally {
    Pop-Location
}
