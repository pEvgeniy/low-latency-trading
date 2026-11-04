param(
    [Parameter(Mandatory = $true)][string]$JdkHome,
    [string]$OutputDir = $PSScriptRoot
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$classes = Join-Path $repo 'trading-orderbook/build/classes/java/jitLab'
$java = Join-Path $JdkHome 'bin/java.exe'
$javap = Join-Path $JdkHome 'bin/javap.exe'
if (!(Test-Path $classes)) { throw 'First run gradlew.bat :trading-orderbook:jitLabClasses' }
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$out = (Resolve-Path $OutputDir).Path
$main = 'org.hft.experiments.jit.JitCompilationLab'

# Each worker has a bounded wait and file-backed output (no pipe buffer deadlock).
function Invoke-Worker([string]$Name, [string[]]$Flags) {
    $stdout = Join-Path $out $Name
    $stderr = "$stdout.stderr"
    $arguments = @($Flags) + @('-cp', ('"' + $classes + '"'), $main, '17')
    $worker = Start-Process -FilePath $java -ArgumentList $arguments -PassThru -WindowStyle Hidden `
        -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    if (!$worker.WaitForExit(120000)) {
        $worker.Kill()
        $worker.WaitForExit()
        throw "Timeout: $Name"
    }
    $worker.WaitForExit()
    if ($worker.ExitCode -ne 0) { throw "Failed: $Name; see $stderr" }
    if ((Get-Item $stderr).Length -ne 0) { throw "Unexpected stderr: $stderr" }
    Remove-Item -LiteralPath $stderr
    if (!(Select-String -Path $stdout -Pattern 'CHECKSUM 3418482048 PASS' -Quiet)) {
        throw "Missing expected checksum: $Name"
    }
}

& $javap -classpath $classes -c -p $main ($main + '$PricingRule') `
    ($main + '$TightRule') ($main + '$WideRule') | Set-Content (Join-Path $out 'bytecode.txt')
if ($LASTEXITCODE -ne 0) { throw 'javap failed' }
for ($fork = 1; $fork -le 3; $fork++) {
    $suffix = if ($fork -eq 1) { '' } else { "-$fork" }
    Invoke-Worker "interpreter$suffix.txt" @('-Xint')
    Invoke-Worker "c1$suffix.txt" @('-XX:TieredStopAtLevel=1')
    Invoke-Worker "tiered$suffix.txt" @()
}
Invoke-Worker 'compilation.log' @('-XX:+PrintCompilation')
# Synchronous compilation in this diagnostic worker lets the monomorphic C2 compile
# complete before WideRule is passed. Timing workers retain normal background compilation.
Invoke-Worker 'inlining.log' @('-Xbatch', '-XX:+UnlockDiagnosticVMOptions', '-XX:+PrintCompilation', '-XX:+PrintInlining')
Select-String -Path (Join-Path $out 'compilation.log') -Pattern 'JitCompilationLab|PHASE|RESULT|CHECKSUM' |
    ForEach-Object { $_.Line } | Set-Content (Join-Path $out 'compilation-lab.txt')
Get-FileHash (Join-Path $repo 'trading-orderbook/src/jitLab/java/org/hft/experiments/jit/JitCompilationLab.java') |
    Format-List | Out-String | Set-Content (Join-Path $out 'source-sha256.txt')
Write-Output "PASS: 9 timing workers + 2 diagnostic workers; results in $out"
