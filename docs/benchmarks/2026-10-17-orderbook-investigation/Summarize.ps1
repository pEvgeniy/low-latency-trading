param([string]$Root = $PSScriptRoot)
$ErrorActionPreference = 'Stop'
$rows = foreach ($name in @('A1-boxed','B1-primitive','A2-boxed','B2-primitive')) {
    $results = Get-Content "$Root/$name/results.json" -Raw | ConvertFrom-Json
    foreach ($result in $results) {
        [pscustomobject]@{
            run = $name
            benchmark = $result.benchmark
            unit = $result.primaryMetric.scoreUnit
            throughput = $result.primaryMetric.score
            error999 = $result.primaryMetric.scoreError
            ciLow = $result.primaryMetric.scoreConfidence[0]
            ciHigh = $result.primaryMetric.scoreConfidence[1]
            bytesPerOperation = $result.secondaryMetrics.'gc.alloc.rate.norm'.score
            allocationMiBs = $result.secondaryMetrics.'gc.alloc.rate'.score
            gcCount = $result.secondaryMetrics.'gc.count'.score
            gcTimeMs = $result.secondaryMetrics.'gc.time'.score
            forkMeans = @($result.primaryMetric.rawData | ForEach-Object { ($_ | Measure-Object -Average).Average })
        }
    }
}
$rows | ConvertTo-Json -Depth 6 | Set-Content "$Root/summary.json" -Encoding utf8
$rows | Select-Object -ExcludeProperty forkMeans | Export-Csv "$Root/summary.tsv" -Delimiter "`t" -NoTypeInformation
$comparisons = foreach ($method in ($rows.benchmark | Select-Object -Unique)) {
    foreach ($pair in @(1,2)) {
        $a = $rows | Where-Object { $_.benchmark -eq $method -and $_.run -eq "A$pair-boxed" }
        $b = $rows | Where-Object { $_.benchmark -eq $method -and $_.run -eq "B$pair-primitive" }
        [pscustomobject]@{
            benchmark = $method
            pair = $pair
            throughputChangePercent = 100 * ($b.throughput / $a.throughput - 1)
            allocationChangePercent = 100 * ($b.bytesPerOperation / $a.bytesPerOperation - 1)
            ciOverlap = ($a.ciLow -le $b.ciHigh -and $b.ciLow -le $a.ciHigh)
        }
    }
}
$comparisons | ConvertTo-Json | Set-Content "$Root/pairs.json" -Encoding utf8
$rows | Select-Object run,benchmark,throughput,error999,bytesPerOperation | Format-Table -AutoSize
$comparisons | Format-Table -AutoSize
