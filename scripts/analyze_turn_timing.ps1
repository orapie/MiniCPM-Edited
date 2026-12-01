param(
    [Parameter(Mandatory = $true)]
    [string]$LogFile,
    [string]$TraceId
)

$resolvedLog = Resolve-Path -LiteralPath $LogFile -ErrorAction Stop
$pattern = 'trace_id=(?<trace>\S+)\s+stage=(?<stage>\S+)\s+elapsed_ms=(?<elapsed>\d+)(?<details>.*)$'
$index = 0
$records = foreach ($line in Get-Content -LiteralPath $resolvedLog) {
    $index++
    if ($line -match $pattern) {
        [PSCustomObject]@{
            Index = $index
            TraceId = $matches.trace
            Stage = $matches.stage
            ElapsedMs = [long]$matches.elapsed
            Details = $matches.details.Trim()
        }
    }
}

if (-not $records) {
    throw 'No TURN_TIMING stage records were found in the supplied log.'
}

if ([string]::IsNullOrWhiteSpace($TraceId)) {
    $completed = @($records | Where-Object Stage -eq 'turn_total')
    $TraceId = if ($completed.Count -gt 0) {
        ($completed | Sort-Object Index | Select-Object -Last 1).TraceId
    } else {
        ($records | Sort-Object Index | Select-Object -Last 1).TraceId
    }
}

$turn = @($records | Where-Object TraceId -eq $TraceId | Sort-Object Index)
if ($turn.Count -eq 0) {
    throw "Trace id was not found: $TraceId"
}

$aggregateOrMilestoneStages = @(
    'dispatch_queue',
    'prompt_pipeline_total',
    'attribution_pipeline',
    'model_a_engine_total',
    'model_a_service_total',
    'model_b_system_prepare',
    'model_b_preflight_total',
    'model_b_ttft',
    'model_b_total',
    'model_b_request_total',
    'ui_first_visible_text',
    'response_pipeline_total',
    'turn_total'
)
$leafStages = @($turn | Where-Object { $_.Stage -notin $aggregateOrMilestoneStages })
$slowest = $leafStages | Sort-Object ElapsedMs -Descending | Select-Object -First 1

Write-Output "Trace: $TraceId"
if ($slowest) {
    Write-Output "Slowest leaf stage: $($slowest.Stage) ($($slowest.ElapsedMs) ms)"
}
Write-Output ''
Write-Output 'Timeline:'
$turn | Select-Object Stage,ElapsedMs,Details | Format-Table -AutoSize
Write-Output 'Leaf stages ranked by elapsed time:'
$leafStages | Sort-Object ElapsedMs -Descending |
    Select-Object Stage,ElapsedMs,Details | Format-Table -AutoSize
