# Use only generated fixtures or offline preflighted copies of trusted documents.
param([ValidateSet('input','patched','upstream','edit')][string]$Variant='input',
      [string]$Corpus, [string]$Python='python')
$ErrorActionPreference = 'Stop'
$work = Join-Path $PSScriptRoot '.work'
if ($Corpus) {
    $work = (Resolve-Path -LiteralPath $Corpus).Path
    & $Python (Join-Path $PSScriptRoot 'roundtrip.py') $work --preflight $Variant
    if ($LASTEXITCODE -ne 0) { throw 'Word corpus preflight failed' }
}
$items = (Get-Content -Encoding UTF8 -LiteralPath (Join-Path $work 'manifest.json') -Raw | ConvertFrom-Json).PSObject.Properties.Name
if ($Variant -eq 'edit' -and !$Corpus) {
    $items = @('review','accept','reject','many-edit','wide-edit','long1800-edit','rows100-edit','blockcc-edit','one-edit','one-fixed-edit')
}
$pdfDir = Join-Path $work ("pdf-" + $Variant)
[void][IO.Directory]::CreateDirectory($pdfDir)
$log = Join-Path $work ("wps-" + $Variant + ".jsonl")
$utf = [Text.UTF8Encoding]::new($false)
$prior = @((Get-Process -Name wps -ErrorAction SilentlyContinue).Id)
$app = New-Object -ComObject kwps.Application
$docs = $app.Documents
if ($docs.Count -ne 0 -or $app.Visible) { throw 'Existing WPS session detected, skipped.' }
if ($prior.Count -and !(Get-Process -Name wps | Where-Object Id -notin $prior)) {
    throw 'No independent WPS instance started, skipped.'
}
try {
    $app.DisplayAlerts = 0
    if ($Corpus) { $app.AutomationSecurity = 3 }
    [IO.File]::WriteAllText($log,'',$utf)
    foreach ($name in $items) {
        if ($name -cnotmatch '^[a-z0-9-]+$') { throw 'Invalid fixture name' }
        if ($app.Visible -or $docs.Count -ne 0) { throw 'WPS session now in use' }
        $file = Join-Path (Join-Path $work $Variant) ($name+'.docx')
        $pdf = Join-Path $pdfDir ($name+'.pdf')
        $r = [ordered]@{ name=$name }
        try {
            $r.sha256 = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()
            $doc = $docs.Open($file,$false,$true,$false)
            try {
                $doc.Repaginate()
                $r.pages = $doc.ComputeStatistics(2)
                $r.sections = $doc.Sections.Count
                $r.comments = $doc.Comments.Count
                $r.revisions = $doc.Revisions.Count
                $r.fields = $doc.Fields.Count
                $r.tables = $doc.Tables.Count
                $r.header = ($doc.Sections.Item(1).Headers.Item(1).Range.Text -like '*RC-QA*')
                $doc.ExportAsFixedFormat($pdf,17,$false)
                $r.pdfHash = (Get-FileHash -LiteralPath $pdf -Algorithm SHA256).Hash.ToLowerInvariant()
            } finally { $doc.Close(0) }
        } catch { $r.error = $_.Exception.Message }
        [IO.File]::AppendAllText($log,(ConvertTo-Json -Compress -InputObject $r)+[Environment]::NewLine,$utf)
        Write-Output ("{0} {1} {2}" -f $name,$r.pages,$r.error)
    }
} finally {
    if ($docs.Count -eq 0 -and -not $app.Visible) { $app.Quit(0) }
}
