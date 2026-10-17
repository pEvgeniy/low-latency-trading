param(
    [string]$OutputRoot = 'docs/benchmarks/2026-10-17-orderbook-investigation',
    [string]$JdkPath = 'C:/Users/progg/.jdks/corretto-21.0.4'
)
$ErrorActionPreference = 'Stop'
$workspace = (Resolve-Path "$PSScriptRoot/../../..").Path
Push-Location $workspace
try {
    $env:JAVA_HOME = $JdkPath
    $env:PATH = "$JdkPath/bin;$env:PATH"
    $runs = @(
        @{ name = 'A1-boxed'; variant = 'boxed' },
        @{ name = 'B1-primitive'; variant = 'primitive' },
        @{ name = 'A2-boxed'; variant = 'boxed' },
        @{ name = 'B2-primitive'; variant = 'primitive' }
    )
    foreach ($run in $runs) {
        if (Test-Path "$OutputRoot/$($run.name)") { throw "Use a fresh output root: $OutputRoot" }
    }
    New-Item -ItemType Directory -Force $OutputRoot | Out-Null
    foreach ($run in $runs) {
        $name = $run.name
        $started = [DateTimeOffset]::Now.ToString('o')
        Write-Output "START $name $started"
        & .\gradlew.bat :trading-orderbook:jmh `
            '-PjmhInclude=org.hft.benchmarks.OrderBook.*Benchmark.*' `
            "-PjmhOutputDir=$OutputRoot/$name" `
            "-PjmhBookVariant=$($run.variant)" --console=plain *> "$OutputRoot/$name-launcher.txt"
        if ($LASTEXITCODE -ne 0) { throw "JMH failed: $name (see launcher log)" }
        [pscustomobject]@{run=$name;variant=$run.variant;start=$started;end=[DateTimeOffset]::Now.ToString('o')} |
            ConvertTo-Json -Compress | Add-Content "$OutputRoot/timeline.jsonl" -Encoding utf8
        Write-Output "DONE $name $([DateTimeOffset]::Now.ToString('o'))"
    }
} finally {
    Pop-Location
}
