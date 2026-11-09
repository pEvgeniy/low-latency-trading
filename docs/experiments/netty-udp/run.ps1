param(
    [string]$OutputDir = "$PSScriptRoot/run-001",
    [int]$Forks = 3,
    [int]$Seconds = 5,
    [long]$AffinityMask = 15
)
$ErrorActionPreference = 'Stop'
if ($Forks -lt 1 -or $Seconds -lt 1 -or $Seconds -gt 10 -or $AffinityMask -le 0) {
    throw 'Invalid run configuration'
}
$repo = (Resolve-Path "$PSScriptRoot/../../..").Path
$classpath = (Get-Content "$repo/trading-labs/build/netty-udp-classpath.txt" -Raw).Trim()
$java = (Get-Content "$repo/trading-labs/build/netty-udp-java.txt" -Raw).Trim()
if (Test-Path $OutputDir) { throw 'Use a new output directory; raw results are never overwritten' }
New-Item -ItemType Directory -Path $OutputDir | Out-Null
$output = (Resolve-Path $OutputDir).Path
@{
    date = (Get-Date -Format o)
    java = $java
    os = [Environment]::OSVersion.VersionString
    processor = $env:PROCESSOR_IDENTIFIER
    logicalProcessors = [Environment]::ProcessorCount
    processAffinity = $AffinityMask
    placement = 'All JVM threads share identical process CPU mask; no per-role pinning'
    seconds = $Seconds
    forks = $Forks
    command = 'java -cp <schedulerLab runtimeClasspath> org.hft.experiments.netty.UdpTransportComparison MODE RATE COUNT'
    warmup = '2 x 1 second per JVM, same mode/rate'
} | ConvertTo-Json | Set-Content "$output/environment.json" -Encoding utf8
& $java -version 2>&1 | Out-File "$output/java-version.txt"
git -C $repo rev-parse HEAD | Set-Content "$output/git-head.txt"
git -C $repo status --short | Set-Content "$output/git-status.txt"
$sources = @(
    Get-ChildItem "$repo/trading-labs/transport/network/src/main/java/org/hft/experiments/netty" -Filter '*.java'
    Get-ChildItem "$repo/trading-labs/transport/network/src/test/java/org/hft/experiments/netty" -Filter '*.java'
    Get-ChildItem "$repo/trading-labs/gradle" -Filter "*.gradle.kts"
    Get-Item "$repo/trading-labs/build.gradle.kts", "$repo/trading-market-data/build.gradle.kts", "$repo/trading-orderbook/build.gradle.kts", "$repo/settings.gradle.kts", $PSCommandPath
)
$sources | Get-FileHash -Algorithm SHA256 | Select-Object Path, Hash |
    Export-Csv "$output/source-sha256.csv" -NoTypeInformation
$rows = @()
foreach ($rate in @(10000, 100000)) {
    for ($fork = 1; $fork -le $Forks; $fork++) {
        $modes = if ($fork % 2 -eq 1) { @('NIO', 'NETTY') } else { @('NETTY', 'NIO') }
        foreach ($mode in $modes) {
            $tag = "$rate-$fork-$mode"
            $stdout = "$output/$tag.csv"
            $stderr = "$output/$tag.stderr.txt"
            $arguments = @('-cp', ('"' + $classpath + '"'),
                'org.hft.experiments.netty.UdpTransportComparison', $mode, $rate, ($rate * $Seconds))
            $process = Start-Process -FilePath $java -ArgumentList $arguments -WindowStyle Hidden -PassThru `
                -RedirectStandardOutput $stdout -RedirectStandardError $stderr
            try {
                $process.ProcessorAffinity = [IntPtr]$AffinityMask
                if (-not $process.WaitForExit(60000)) { $process.Kill(); throw "Timeout: $tag" }
                $process.Refresh()
                if ($process.ExitCode -ne 0) { throw "Failed: $tag; inspect $stderr" }
            } finally { $process.Dispose() }
            $row = Import-Csv $stdout
            if (@($row).Count -ne 1) { throw "Invalid CSV: $tag" }
            $expectedCount = $rate * $Seconds
            # sum(3*seq +10010+side), even count has alternating side sum=1.5*count.
            $checksum = 3L * $expectedCount * ($expectedCount + 1L) / 2L + 10010L * $expectedCount + 3L * $expectedCount / 2L
            if (([long]$row.missing -eq 0 -and [long]$row.checksum -ne $checksum) -or
                [long]$row.count -ne $expectedCount -or
                [long]$row.received + [long]$row.missing -ne $expectedCount -or
                [long]$row.sent + [long]$row.zero_sends -ne $expectedCount -or
                [long]$row.invalid -ne 0 -or [long]$row.duplicates -ne 0 -or [long]$row.out_of_order -ne 0 -or
                [long]$row.rcvbuf -ne 1048576 -or [long]$row.sndbuf -ne 1048576) {
                throw "Correctness/configuration check failed: $tag (raw retained)"
            }
            $row | Add-Member -NotePropertyName fork -NotePropertyValue $fork
            $rows += $row
            Write-Output "$tag complete: received=$($row.received), p99=$($row.p99_ns) ns"
        }
    }
}
$rows | Export-Csv "$output/results.csv" -NoTypeInformation
