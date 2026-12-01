param(
    [Parameter(Mandatory = $true)]
    [string]$AdbPath,
    [Parameter(Mandatory = $true)]
    [string]$LogFile,
    [Parameter(Mandatory = $true)]
    [string]$OutputPrefix,
    [string]$Serial = "emulator-5554",
    [string]$Package = "com.example.minicpm_v_demo"
)

$ErrorActionPreference = "Stop"
$resolvedLog = Resolve-Path -LiteralPath $LogFile

$stageNames = @(
    "dispatch_queue", "follow_up_resolution", "vector_retrieval",
    "character_prompt_compile", "reference_filter", "conversation_context",
    "character_rag_prompt_build", "model_a_service_total", "attribution_pipeline",
    "model_b_prompt_render", "prompt_pipeline_total", "prompt_token_count",
    "model_b_context_reset", "model_b_system_prefill", "model_b_system_prepare",
    "model_b_preflight_total", "model_b_user_prefill", "model_b_ttft",
    "model_b_generation", "model_b_total", "model_b_request_total", "output_guard",
    "response_pipeline_total", "session_persist", "ui_final_commit", "turn_total"
)
$retryStageNames = @(
    "model_b_system_prefill", "model_b_system_prepare", "model_b_user_prefill",
    "model_b_generation", "model_b_request_total", "output_guard"
)

$cases = [System.Collections.Generic.List[object]]::new()
$traces = [ordered]@{}
foreach ($line in Get-Content -LiteralPath $resolvedLog -Encoding UTF8) {
    if ($line -match 'TURN_TIMING_CASE:\s+case_id=(?<case>\S+)\s+event=case_start\s+question=(?<question>.*)$') {
        $cases.Add([PSCustomObject]@{ case_id = $matches.case; question = $matches.question.Trim() })
        continue
    }
    if ($line -match 'TURN_TIMING:\s+trace_id=(?<trace>\S+)\s+event=turn_start\b') {
        if (-not $traces.Contains($matches.trace)) {
            $traces[$matches.trace] = [ordered]@{ trace_id = $matches.trace; stages = [ordered]@{}; details = [ordered]@{} }
        }
        continue
    }
    if ($line -match 'TURN_TIMING:\s+trace_id=(?<trace>\S+)\s+stage=(?<stage>\S+)\s+elapsed_ms=(?<elapsed>\d+)(?<details>.*)$') {
        if (-not $traces.Contains($matches.trace)) {
            $traces[$matches.trace] = [ordered]@{ trace_id = $matches.trace; stages = [ordered]@{}; details = [ordered]@{} }
        }
        $traces[$matches.trace].stages[$matches.stage] = [long]$matches.elapsed
        $traces[$matches.trace].details[$matches.stage] = $matches.details.Trim()
    }
}

$traceList = @($traces.Values | Where-Object { $_.stages.Contains('turn_total') })
if ($cases.Count -ne $traceList.Count) {
    throw "Case/trace count mismatch: $($cases.Count) cases, $($traceList.Count) completed traces"
}

function DetailValue([string]$details, [string]$name) {
    if ($details -match "(?:^|\s)$([regex]::Escape($name))=(\S+)") { return $matches[1] }
    return $null
}

$rows = for ($i = 0; $i -lt $cases.Count; $i++) {
    $case = $cases[$i]
    $trace = $traceList[$i]
    $retry = $traces["$($trace.trace_id)-retry"]
    $row = [ordered]@{ case_id = $case.case_id; question = $case.question; trace_id = $trace.trace_id }
    foreach ($stage in $stageNames) {
        $row[$stage] = if ($trace.stages.Contains($stage)) { $trace.stages[$stage] } else { $null }
    }
    foreach ($stage in $retryStageNames) {
        $row["retry_$stage"] = if ($null -ne $retry -and $retry.stages.Contains($stage)) { $retry.stages[$stage] } else { $null }
    }
    $promptDetails = [string]$trace.details['prompt_pipeline_total']
    $tokenDetails = [string]$trace.details['prompt_token_count']
    $systemDetails = [string]$trace.details['model_b_system_prepare']
    $generationDetails = [string]$trace.details['model_b_generation']
    $row['sources'] = DetailValue $promptDetails 'sources'
    $row['system_tokens'] = DetailValue $tokenDetails 'system_tokens'
    $row['user_tokens'] = DetailValue $tokenDetails 'user_tokens'
    $row['system_cache_hit'] = DetailValue $systemDetails 'cache_hit'
    foreach ($name in @('cache_kind', 'reused_tokens', 'prefilled_tokens')) {
        $row["system_$name"] = DetailValue $systemDetails $name
        $row["retry_system_$name"] = if ($null -ne $retry) { DetailValue ([string]$retry.details['model_b_system_prepare']) $name } else { $null }
    }
    $row['sampled_tokens'] = DetailValue $generationDetails 'sampled_tokens'
    $row['output_chars'] = DetailValue $generationDetails 'output_chars'
    $tps = DetailValue $generationDetails 'decode_tokens_per_second'
    $row['decode_tps'] = if ($null -ne $tps) { [math]::Round([double]$tps, 3) } else { $null }
    [PSCustomObject]$row
}

$timingPath = "$OutputPrefix.csv"
$rows | Export-Csv -LiteralPath $timingPath -NoTypeInformation -Encoding UTF8

$historyFiles = & $AdbPath -s $Serial shell run-as $Package find files/harness/sessions -type f -name '*.json'
$turns = foreach ($historyFile in $historyFiles) {
    $jsonText = (& $AdbPath -s $Serial shell run-as $Package cat $historyFile) -join "`n"
    if ([string]::IsNullOrWhiteSpace($jsonText)) { continue }
    try { $session = $jsonText | ConvertFrom-Json -Depth 40 } catch { continue }
    foreach ($turn in @($session.turns)) {
        [PSCustomObject]@{
            question = [string]$turn.user_text
            answer = [string]$turn.assistant_text
            created_at = [long]$turn.created_at
            source_count = @($turn.sources).Count
            sources = (@($turn.sources) | ForEach-Object { $_.source }) -join ' | '
        }
    }
}

$qaRows = for ($i = 0; $i -lt $cases.Count; $i++) {
    $case = $cases[$i]
    $timing = $rows[$i]
    $latest = $turns | Where-Object question -eq $case.question | Sort-Object created_at -Descending | Select-Object -First 1
    [PSCustomObject]@{
        case_id = $case.case_id
        question = $case.question
        answer = $latest.answer
        turn_total_ms = $timing.turn_total
        system_prefill_ms = $timing.model_b_system_prefill
        user_prefill_ms = $timing.model_b_user_prefill
        generation_ms = $timing.model_b_generation
        system_cache_hit = $timing.system_cache_hit
        system_cache_kind = $timing.system_cache_kind
        system_reused_tokens = $timing.system_reused_tokens
        system_prefilled_tokens = $timing.system_prefilled_tokens
        model_b_request_ms = $timing.model_b_request_total
        retry_system_prefill_ms = $timing.retry_model_b_system_prefill
        retry_model_b_request_ms = $timing.retry_model_b_request_total
        sources = $timing.sources
        system_tokens = $timing.system_tokens
        user_tokens = $timing.user_tokens
        sampled_tokens = $timing.sampled_tokens
        output_chars = $timing.output_chars
        decode_tps = $timing.decode_tps
        created_at = $latest.created_at
        source_count = $latest.source_count
        source_paths = $latest.sources
    }
}
$qaPath = "$OutputPrefix-qa.csv"
$qaRows | Export-Csv -LiteralPath $qaPath -NoTypeInformation -Encoding UTF8

Write-Output "Timing CSV: $timingPath"
Write-Output "QA CSV: $qaPath"
Write-Output "Completed turns: $($rows.Count)"
