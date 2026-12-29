# The only way to run Gradle (or other heavy jobs with -Exec). One at a time on the whole machine, low priority.
#   scripts\g.ps1 :app:assembleBench
#   scripts\g.ps1 -Exec node tools\oracle\run.mjs
# No param block on purpose: Gradle flags must pass through untouched.
# What a build adds to the memory Windows has promised, at its peak (measured 2026-12-03 with one JVM). Free RAM is not the
# limit: Windows moves idle pages to the page file. The limit is the commit limit, RAM plus the page file at its largest.
$NeedGb = 3; $Exec = $args[0] -eq "-Exec"; $Rest = @($args | Select-Object -Skip ([int]$Exec))
$ErrorActionPreference = 'Stop'
. $PSScriptRoot\env.ps1
$mutex = [Threading.Mutex]::new($false, 'Local\TernCodeBuild')
$have = $false
try {
  try { $have = $mutex.WaitOne([TimeSpan]::FromMinutes(60)) } catch [Threading.AbandonedMutexException] { $have = $true }
  if (-not $have) { Write-Error 'build queue: waited 60 minutes'; exit 75 }
  # The user's own T3 server listens on loopback 3773. No test source may name it: a seeded fault once let such a test reach it.
  $hits = & rg -n --no-messages "(127\.0\.0\.1|localhost|\[::1\]):3773" -g "**/src/test/**" -g "**/src/testFixtures/**" -g "**/src/*Test/**" $TernRoot\app $TernRoot\feature $TernRoot\data $TernRoot\core $TernRoot\cli
  if ($hits) { $hits; Write-Host "refused: a test names the user's real server"; exit 77 }
  $stopOnly = $Rest[0] -in '--stop', '--status'
  # Committed bytes from CIM (Get-Counter took 2 s of every build). Our own warm daemon is already counted in them and the
  # build reuses it, so what it holds is room for this build; stopping it would only make the next build start cold.
  function Get-Headroom {
    $os = Get-CimInstance Win32_OperatingSystem
    $ram = $os.TotalVisibleMemorySize * 1KB
    $page = if ((Get-CimInstance Win32_ComputerSystem).AutomaticManagedPagefile) { 3 * $ram } else { ((Get-CimInstance Win32_PageFileSetting | Measure-Object MaximumSize -Sum).Sum) * 1MB }
    $committed = ($os.TotalVirtualMemorySize - $os.FreeVirtualMemory) * 1KB
    $ours = (Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -match 'GradleDaemon' -and $_.CommandLine -like "*$TernRoot*" } | Measure-Object PrivatePageCount -Sum).Sum
    ($ram + $page - $committed + [double]$ours) / 1GB
  }
  $deadline = (Get-Date).AddMinutes(10)
  while (-not $stopOnly) {
    $room = Get-Headroom
    if ($room -ge $NeedGb) { break }
    if ((Get-Date) -gt $deadline) { Write-Host ("only {0:N1} GB of memory left to promise after 10 minutes, not starting" -f $room); exit 76 }
    Start-Sleep 10
  }
  (Get-Process -Id $PID).PriorityClass = 'BelowNormal'
  $work = (git rev-parse --show-toplevel)
  Push-Location $work
  try {
    if ($Exec) { $exe = $Rest[0]; $a = @($Rest | Select-Object -Skip 1); & $exe @a }
    else { & .\gradlew.bat --console=plain @Rest }
    $code = $LASTEXITCODE
  } finally { Pop-Location }
  exit $code
} finally { if ($have) { $mutex.ReleaseMutex() }; $mutex.Dispose() }

