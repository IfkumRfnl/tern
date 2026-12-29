# Runs the tern command line in this terminal window.
#   scripts\tern.ps1 s2      scripts\tern.ps1 s3      (guided; docs\guides\s2-s3.md)
#   scripts\tern.ps1 status  where both are; changes nothing
#   scripts\tern.ps1 build   makes a new copy of the program, on purpose
# It runs a frozen copy under tools\toolchain\tern\<commit>, so nothing that is built meanwhile can change a program that
# waits in a window. A copy is made by "build", or by s2 and s3 when there is none; only from committed sources, and no
# second one while a spike has stored something. Passes no T3CODE_*, CLAUDE* or Java option variables on, and restores the
# window's environment afterwards. No param block on purpose: arguments go through untouched.
# Needs PowerShell 7 (pwsh). Arguments are never printed: they are refused by the command, with a warning, unless they name a step.
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { Write-Host 'This needs PowerShell 7: open it with "pwsh" and run the same command there.'; exit 1 }
$root = Split-Path $PSScriptRoot
$copies = "$root\tools\toolchain\tern"
$pointer = "$copies\current.txt"
$spike = Join-Path $env:LOCALAPPDATA 'TernCode\spike'
# What goes into the program.
$sources = 'cli', 'data/connect', 'core/protocol'

# The commit of the copy in use, or nothing.
function Get-Copy {
  if (-not (Test-Path $pointer)) { return }
  $commit = (Get-Content $pointer -Raw).Trim()
  if ($commit -match '^[0-9a-f]{40}$' -and (Test-Path "$copies\$commit\lib\cli.jar")) { $commit }
}

function Get-Head {
  $head = git -C $root rev-parse HEAD
  if ($LASTEXITCODE -ne 0 -or $head -notmatch '^[0-9a-f]{40}$') { throw 'git did not say which commit this is.' }
  $head
}

function Assert-Committed {
  $differ = @(git -C $root status --porcelain --untracked-files=all -- @sources)
  if ($LASTEXITCODE -ne 0) { throw 'git did not say whether everything is committed.' }
  if ($differ.Count) { throw "these differ from the commit, and a copy is made from committed sources only:`n  $(($differ | Select-Object -First 10) -join "`n  ")" }
}

# Builds in the project's build folders, then copies the result out of them. An existing copy is never written to.
function New-Copy {
  Assert-Committed
  $commit = Get-Head
  $target = "$copies\$commit"
  if (-not (Test-Path "$target\lib\cli.jar")) {
    Write-Host 'Building the tern command (a minute or so; it waits if another build is running)...'
    Push-Location $root
    try {
      & "$PSHOME\pwsh.exe" -NoProfile -File "$PSScriptRoot\g.ps1" :cli:installDist -q | Out-Host
      $built = $LASTEXITCODE
      & "$PSHOME\pwsh.exe" -NoProfile -File "$PSScriptRoot\g.ps1" --stop | Out-Null
    } finally { Pop-Location }
    if ($built -ne 0) { throw 'the build failed.' }
    $fresh = "$copies\new-$([Guid]::NewGuid().ToString('N'))"
    try {
      New-Item -ItemType Directory -Force $fresh | Out-Null
      Copy-Item "$root\cli\build\install\tern\lib" $fresh -Recurse
      if (-not (Test-Path "$fresh\lib\cli.jar")) { throw 'the build gave no program.' }
      Set-Content "$fresh\commit.txt" $commit
      # What was built is what is committed only if nothing moved while it was built.
      Assert-Committed
      if ((Get-Head) -ne $commit) { throw 'another commit was made meanwhile.' }
      Move-Item $fresh $target
    } finally { if (Test-Path $fresh) { Remove-Item $fresh -Recurse -Force } }
  }
  Set-Content "$pointer.new" $commit
  Move-Item -Force "$pointer.new" $pointer
}

# One at a time. Not a rebuild while a spike has files: what was stored is finished by the program that stored it.
function Update-Copy([bool]$OnPurpose) {
  $mutex = [Threading.Mutex]::new($false, 'Local\TernCodeFreeze')
  $have = $false
  try {
    try { $have = $mutex.WaitOne([TimeSpan]::FromMinutes(90)) } catch [Threading.AbandonedMutexException] { $have = $true }
    if (-not $have) { throw 'another window is still building.' }
    $copy = Get-Copy
    if ($copy -and -not $OnPurpose) { return }
    $stored = if (Test-Path $spike) { @(Get-ChildItem $spike -File | Where-Object Name -Match '^s[23]\.').Name }
    if ($copy -and $stored) { throw "a spike is under way ($($stored -join ', ')). Finish it first (its last step removes these)." }
    New-Copy
  } finally { if ($have) { $mutex.ReleaseMutex() }; $mutex.Dispose() }
}

$command = if ($args.Count) { "$($args[0])" }
if (($command -eq 'build' -and $args.Count -eq 1) -or ($command -in 's2', 's3' -and -not (Get-Copy))) {
  try { Update-Copy ($command -eq 'build') }
  catch {
    Write-Host "No new copy was made: $($_.Exception.Message)"
    if (Get-Copy) { Write-Host "The copy of commit $((Get-Copy).Substring(0, 12)) stays in use." } else { Write-Host 'There is no copy yet, so nothing was run.' }
    if ($command -eq 'build' -or -not (Get-Copy)) { exit 1 }
  }
}
$copy = Get-Copy
if (-not $copy) { Write-Host 'There is no copy of the program yet. "scripts\tern.ps1 build" makes one; nothing was run.'; exit 1 }
Write-Host "Tern copy of commit $($copy.Substring(0, 12))"
if ($command -eq 'build') { exit 0 }

$flags = '-Xmx256m', '-XX:-HeapDumpOnOutOfMemoryError', '-XX:-CreateCoredumpOnCrash', '-XX:+DisableAttachMechanism', '-Dfile.encoding=UTF-8'
if ($command -in 's2', 's3') {
  New-Item -ItemType Directory -Force $spike | Out-Null   # without it a crash file would be written into the project
  $flags += "-XX:ErrorFile=$spike\$command.crash.log", "-XX:ReplayDataFile=$spike\$command.crash-replay.log"
} else { $flags += "-XX:ErrorFile=$copies\crash.log", "-XX:ReplayDataFile=$copies\crash-replay.log" }
$drop = Get-ChildItem Env: | Where-Object { $_.Name -like 'T3CODE_*' -or $_.Name -like 'CLAUDE*' -or $_.Name -in 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH' }
$drop | ForEach-Object { Remove-Item "Env:$($_.Name)" }
Push-Location $root
try { & "$root\tools\toolchain\jdk\bin\java.exe" @flags -cp "$copies\$copy\lib\*" dev.terncode.cli.MainKt @args; $code = $LASTEXITCODE }
finally {
  Pop-Location
  $drop | ForEach-Object { Set-Item "Env:$($_.Name)" $_.Value }
}
exit $code
