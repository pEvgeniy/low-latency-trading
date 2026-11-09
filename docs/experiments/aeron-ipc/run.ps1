param(
    [string]$OutputDir = "$PSScriptRoot/run-001",
    [int]$PublisherCpu = 0,
    [int]$SubscriberCpu = 2
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path "$PSScriptRoot/../../..").Path
if (Test-Path $OutputDir) { throw 'Use a fresh output directory' }
New-Item -ItemType Directory -Path $OutputDir | Out-Null
$output = (Resolve-Path $OutputDir).Path
$classpath = (Get-Content "$repo/trading-labs/build/aeron-classpath.txt" -Raw).Trim()
$java = (Get-Content "$repo/trading-labs/build/aeron-java.txt" -Raw).Trim()
@{
    date = (Get-Date -Format o)
    os = [Environment]::OSVersion.VersionString
    processor = $env:PROCESSOR_IDENTIFIER
    logicalProcessors = [Environment]::ProcessorCount
    publisherCpu = $PublisherCpu
    subscriberCpu = $SubscriberCpu
    placement = 'SetThreadAffinityMask inside each worker, verified before warmup/measurement; driver unpinned'
    warmup = '2 x 200000 unpaced messages; fresh driver/workers for measured phase'
    workload = '100K: 500000 messages; unpaced: 5000000 messages; five fresh JVMs/configuration'
} | ConvertTo-Json | Set-Content "$output/environment.json" -Encoding utf8
& $java --version | Out-File "$output/java-version.txt"
git -C $repo rev-parse HEAD | Set-Content "$output/git-head.txt"
git -C $repo diff | Set-Content "$output/working-tree.diff"
git -C $repo status --short | Set-Content "$output/git-status.txt"
@(
    Get-ChildItem "$repo/trading-labs/transport/aeron/src/examples" -Recurse -File
    Get-ChildItem "$repo/trading-labs/transport/aeron/src/lab" -Recurse -File
    Get-ChildItem "$repo/trading-labs/transport/aeron/src/test" -Recurse -File
    Get-ChildItem "$repo/trading-labs/gradle" -Filter "*.gradle.kts"
    Get-Item "$repo/trading-labs/build.gradle.kts", "$repo/trading-market-data/build.gradle.kts", "$repo/trading-orderbook/build.gradle.kts", "$repo/settings.gradle.kts", $PSCommandPath
) | Get-FileHash -Algorithm SHA256 | Select-Object Path, Hash | Export-Csv "$output/source-sha256.csv" -NoTypeInformation
$rows = @()
foreach ($rate in @(100000, 0)) {
    $count = if ($rate -eq 0) { 5000000 } else { 500000 }
    for ($fork = 1; $fork -le 5; $fork++) {
        $modes = if ($fork % 2) { @('OFFER', 'CLAIM') } else { @('CLAIM', 'OFFER') }
        foreach ($mode in $modes) {
            $tag = "$rate-$fork-$mode"
            $arguments = @('--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED', '-cp', ('"' + $classpath + '"'),
                'org.hft.experiments.aeron.AeronIpcLab', $mode, $rate, $count, $PublisherCpu, $SubscriberCpu)
            $arguments | ConvertTo-Json | Set-Content "$output/$tag.command.json"
            $process = Start-Process -FilePath $java -ArgumentList $arguments -WindowStyle Hidden -PassThru `
                -RedirectStandardOutput "$output/$tag.csv" -RedirectStandardError "$output/$tag.stderr.txt"
            try {
                $null = $process.Handle # retain native handle for ExitCode on Windows PowerShell 5.1
                if (-not $process.WaitForExit(90000)) { $process.Kill(); throw "Timeout: $tag" }
                $process.Refresh()
                if ($process.ExitCode -ne 0) { throw "Failed: $tag; see stderr" }
            } finally { $process.Dispose() }
            $row = @(Import-Csv "$output/$tag.csv")
            if ($row.Count -ne 1 -or [long]$row[0].received -ne $count -or [long]$row[0].fragments -ne $count `
                    -or [long]$row[0].closed -ne 0 -or [long]$row[0].max_position_exceeded -ne 0) {
                throw "Invalid result $tag"
            }
            $row[0] | Add-Member -NotePropertyName fork -NotePropertyValue $fork
            $rows += $row[0]
            Write-Host "Completed $tag"
        }
    }
}
$rows | Export-Csv "$output/results.csv" -NoTypeInformation
