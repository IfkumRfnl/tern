# The isolated T3 server (plan 9.9). Own home, own port, loopback only, no T3 Connect, clean environment:
# nothing from the user's T3, provider logins or T3CODE_* variables reaches it.
#   sandbox.ps1 install|start|stop|status|reset|net     sandbox.ps1 cli <t3 args...>
#   sandbox.ps1 pair                 prints a fresh one-time pairing token (valid 15 minutes)
#   sandbox.ps1 seed [scenario...]   synthetic projects and threads; default: all scenarios
#   sandbox.ps1 scenes [scene...]   the demo scenes (TERN_SANDBOX=demo; demo.ps1 does it all)   sandbox.ps1 proxy [stop]
# The server's console output (it prints a pairing token) goes to sandbox\logs\server.log, which git ignores.
# Agent activity comes from tools\sandbox\fake-agent.mjs as a local ACP provider: no login, quota or network.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\..\..\scripts\env.ps1"
$Cmd = $args[0]; $Rest = @($args | Select-Object -Skip 1)
# Always T3's newest nightly (the user, 2027-01-02: only the newest T3 counts): `start` and `install` ask GitHub which that is
# and get it if it is not here; without GitHub the newest that is here. TERN_SANDBOX_VERSION takes another for one look.
# A second machine beside the first, for what goes on between two: TERN_SANDBOX=b. The demo scenes (demo.ps1) are
# TERN_SANDBOX=demo: their server listens on 4785 behind the scene proxy on 4783.
$Slot = if ($env:TERN_SANDBOX) { $env:TERN_SANDBOX } else { '' }; $Port = switch ($Slot) { '' { 4783 } 'demo' { 4785 } default { 4784 } }
$Sb = Join-Path $TernRoot 'sandbox'; $T3Home = "$Sb\t3home$Slot"; $UserHome = "$Sb\userhome$Slot"; $PidFile = "$Sb\server$Slot.pid"
# Any version: one that runs may be older than the newest.
function Get-Server { if (Test-Path $PidFile) { $p = Get-Process -Id (Get-Content $PidFile) -ErrorAction SilentlyContinue; if ($p -and $p.Path -like "$Sb\dist\*\t3.exe") { $p } } }
function Get-Newest {
  if ($env:TERN_SANDBOX_VERSION) { return $env:TERN_SANDBOX_VERSION }
  if ($Cmd -in 'start', 'install') {
    try { return & "$PSScriptRoot\..\newest-t3.ps1" -Look } catch { Write-Warning "GitHub did not say which T3 is the newest: $($_.Exception.Message)" }
  }
  Get-ChildItem "$Sb\dist" -Directory -ErrorAction SilentlyContinue | Where-Object { Test-Path "$_\t3.exe" } |
    Sort-Object { [int64](($_.Name -replace '^.*nightly\.(\d+)\.(\d+)$', '$1') + ($_.Name -replace '^.*nightly\.(\d+)\.(\d+)$', '$2').PadLeft(8, '0')) } | Select-Object -Last 1 -ExpandProperty Name
}
$Running = Get-Server
$Version = if ($Running) { Split-Path (Split-Path $Running.Path) -Leaf } else { Get-Newest }
if (-not $Version -and $Cmd -notin 'status', 'stop', 'proxy', 'reset') { throw 'no T3 is here, or GitHub did not answer: sandbox.ps1 install' }
$Dist = "$Sb\dist\$Version"; $Exe = "$Dist\t3.exe"
$Builtin = 'codex', 'claudeAgent', 'cursor', 'opencode', 'grok', 'antigravity', 'fx', 'kiro', 'muse', 'pi'
function New-SandboxProcess([string[]]$ArgList, [bool]$Redirect, [string]$File = $Exe) {
  $si = [Diagnostics.ProcessStartInfo]::new($File); foreach ($a in $ArgList) { $si.ArgumentList.Add($a) }
  $si.Environment.Clear()
  $sys = $env:SystemRoot
  $vars = @{ SystemRoot = $sys; windir = $sys; ComSpec = "$sys\System32\cmd.exe"; SystemDrive = $env:SystemDrive
    PATHEXT = '.COM;.EXE;.BAT;.CMD'; PATH = "$sys\System32;$sys;C:\Program Files\Git\cmd"; TEMP = "$Sb\tmp"; TMP = "$Sb\tmp"
    USERPROFILE = $UserHome; HOME = $UserHome; APPDATA = "$UserHome\AppData\Roaming"; LOCALAPPDATA = "$UserHome\AppData\Local"
    USERNAME = 'sandbox'; COMPUTERNAME = 'SANDBOX'; GIT_CONFIG_NOSYSTEM = '1'; GIT_TERMINAL_PROMPT = '0'
    T3CODE_HOME = $T3Home; T3CODE_PORT = "$Port"; T3CODE_HOST = '127.0.0.1'; T3CODE_NO_BROWSER = 'true'; T3CODE_LAN = 'false'
    T3CODE_TAILSCALE_SERVE = 'false'; T3CODE_TELEMETRY_ENABLED = 'false'; DO_NOT_TRACK = '1'; T3CODE_ENVIRONMENT_LABEL = ('Tern sandbox ' + $Slot.ToUpper()).Trim()
    T3CODE_AUTO_BOOTSTRAP_PROJECT_FROM_CWD = 'false' }
  foreach ($k in $vars.Keys) { $si.Environment[$k] = $vars[$k] }
  $si.WorkingDirectory = "$Sb\projects$Slot"; $si.UseShellExecute = $false; $si.CreateNoWindow = $true
  if ($Redirect) { $si.RedirectStandardOutput = $true; $si.RedirectStandardError = $true }
  $si
}
function Invoke-Captured($si) {
  $p = [Diagnostics.Process]::Start($si); $e = $p.StandardError.ReadToEndAsync(); $o = $p.StandardOutput.ReadToEnd(); $p.WaitForExit()
  [pscustomobject]@{ Out = $o; Err = $e.Result; Code = $p.ExitCode }
}
function Get-Tree([int]$Root) { $Root; Get-CimInstance Win32_Process -Filter "ParentProcessId=$Root" | ForEach-Object { Get-Tree $_.ProcessId } }
function Initialize-Dirs {
  foreach ($d in $T3Home, "$T3Home\userdata", $UserHome, "$UserHome\AppData\Roaming", "$UserHome\AppData\Local", "$Sb\tmp", "$Sb\projects$Slot", "$Sb\logs") { New-Item -ItemType Directory -Force $d | Out-Null }
}
# The fake agent is the only provider that is enabled.
function Write-Settings {
  $file = "$T3Home\userdata\settings.json"
  $cfg = if (Test-Path $file) { Get-Content -Raw $file | ConvertFrom-Json -AsHashtable } else {
    $prov = @{}; foreach ($n in $Builtin) { $prov[$n] = @{ enabled = $false } }; @{ providers = $prov } }
  if (-not $cfg.providerInstances) { $cfg.providerInstances = @{} }
  foreach ($n in $Builtin) { $cfg.providerInstances[$n] = @{ driver = $n; enabled = $false; config = @{} } }
  $cfg.providerInstances['ternFake'] = @{ driver = 'acpRegistry'; enabled = $true; displayName = 'Tern fake agent'
    config = @{ source = 'local'; commandPath = $Node; commandArgs = @('--max-old-space-size=96', "$TernRoot\tools\sandbox\fake-agent.mjs") } }
  $cfg.keepAwakeWhileAgentsWork = $false
  # T3 Captains, a Labs setting: off, the server refuses them.
  $cfg.captainsEnabled = $true
  # The demo scenes have workflows of their own (tools\sandbox\workflows).
  if ($Slot -eq 'demo') {
    $cfg.workflowsEnabled = $true
    New-Item -ItemType Directory -Force "$T3Home\workflows" | Out-Null
    Copy-Item "$PSScriptRoot\workflows\*.ts" "$T3Home\workflows\" -Force
  }
  $cfg | ConvertTo-Json -Depth 12 | Set-Content $file
}
function New-PairingToken {
  $r = Invoke-Captured (New-SandboxProcess @('auth', 'pairing', 'create', '--base-dir', $T3Home, '--ttl', '15m', '--label', 'tern-cli', '--json') $true)
  if ($r.Code -ne 0) { throw "pairing create failed: $($r.Err)" }
  ($r.Out.Substring($r.Out.IndexOf('{')) | ConvertFrom-Json).credential
}
function Install-T3 {
    Initialize-Dirs; $zip = "$Sb\t3.zip"; $ProgressPreference = 'SilentlyContinue'
    $base = "https://github.com/pingdotgg/t3code/releases/download/v$Version"; $name = "t3-$Version-win32-x64.zip"
    $sum = ([Text.Encoding]::UTF8.GetString((Invoke-WebRequest "$base/SHA256SUMS").RawContentStream.ToArray()) -split "`n" | Where-Object { $_ -match [regex]::Escape($name) + '\s*$' }) -split '\s+' | Select-Object -First 1
    if (-not $sum) { throw "$name not in SHA256SUMS" }
    Invoke-WebRequest "$base/$name" -OutFile $zip
    if ((Get-FileHash -Algorithm SHA256 $zip).Hash -ne $sum) { throw 'checksum mismatch' }
    New-Item -ItemType Directory -Force $Dist | Out-Null
    & "$env:SystemRoot\System32\tar.exe" -xf $zip -C $Dist --strip-components=1; Remove-Item $zip
    "installed $Version, sha256 ok"
}
switch ($Cmd) {
  'install' { Install-T3 }
  'start' {
    if (Get-Server) { "already running: $Version"; break }
    if (-not (Test-Path $Exe)) { Install-T3 }
    Initialize-Dirs
    if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) { throw "port $Port in use" }
    Write-Settings
    $log = "$Sb\logs\server$Slot.log"; if (Test-Path $log) { Move-Item -Force $log "$Sb\logs\server$Slot.prev.log" }
    $si = New-SandboxProcess @() $false "$env:SystemRoot\System32\cmd.exe"
    $si.Arguments = "/d /s /c `"`"$Exe`" serve --host 127.0.0.1 --port $Port --base-dir `"$T3Home`" --no-browser > `"$log`" 2>&1`""
    # Not as a child: it would inherit this process's pipes, and whoever reads our output would wait for the server to end.
    $su = New-CimInstance -ClassName Win32_ProcessStartup -ClientOnly -Property @{ ShowWindow = [uint16]0; EnvironmentVariables = [string[]]@($si.Environment.Keys | ForEach-Object { "$_=$($si.Environment[$_])" }) }
    $made = Invoke-CimMethod Win32_Process Create -Arguments @{ CommandLine = "`"$($si.FileName)`" $($si.Arguments)"; CurrentDirectory = $si.WorkingDirectory; ProcessStartupInformation = $su }
    if ($made.ReturnValue -ne 0) { throw "server was not started: $($made.ReturnValue)" }
    $shell = [pscustomobject]@{ Id = $made.ProcessId }; $p = $null
    foreach ($i in 1..40) {
      $c = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($shell.Id) AND Name='t3.exe'"
      if ($c) { $p = Get-Process -Id $c.ProcessId; break }; Start-Sleep -Milliseconds 250
    }
    if (-not $p) { throw 'server did not start, see sandbox\logs\server.log' }
    Set-Content $PidFile $p.Id
    foreach ($i in 1..60) { Start-Sleep -Milliseconds 500; try { $d = Invoke-RestMethod "http://127.0.0.1:$Port/.well-known/t3/environment" -TimeoutSec 2; break } catch { if ($p.HasExited) { throw 'server exited, see sandbox\logs\server.log' } } }
    if (-not $d) { throw 'no answer after 30 s' }; "pid $($p.Id) version $($d.serverVersion) environment $($d.environmentId)"
  }
  'stop' { $p = Get-Server; if ($p) { & taskkill.exe /PID $p.Id /T /F | Out-Null; 'stopped' } else { 'not running' }; Remove-Item $PidFile -ErrorAction SilentlyContinue }
  'status' { $p = Get-Server; if ($p) { "running pid $($p.Id) {0:N0} MB" -f ($p.WorkingSet64 / 1MB); Get-NetTCPConnection -State Listen -OwningProcess $p.Id | Select-Object LocalAddress, LocalPort } else { 'stopped' } }
  # Process tree of the server and every connection it holds that is not loopback.
  'net' {
    $p = Get-Server; if (-not $p) { 'stopped'; break }
    $ids = @(Get-Tree $p.Id)
    Get-CimInstance Win32_Process | Where-Object { $ids -contains $_.ProcessId } | ForEach-Object { '{0} {1} {2:N0} MB' -f $_.ProcessId, $_.Name, ($_.WorkingSetSize / 1MB) }
    $far = Get-NetTCPConnection -ErrorAction SilentlyContinue | Where-Object { $ids -contains $_.OwningProcess -and $_.RemoteAddress -notin '127.0.0.1', '::1', '0.0.0.0', '::' }
    if ($far) { $far | ForEach-Object { "REMOTE $($_.OwningProcess) $($_.RemoteAddress):$($_.RemotePort) $($_.State)" } } else { 'no remote connections' }
  }
  'reset' { if (Get-Server) { throw 'stop it first' }; Remove-Item -Recurse -Force $T3Home, $UserHome, "$Sb\projects$Slot", "$Sb\tmp" -ErrorAction SilentlyContinue; Initialize-Dirs; 'reset' }
  'pair' { if (-not (Get-Server)) { throw 'start it first' }; New-PairingToken }
  'seed' {
    if (-not (Get-Server)) { throw 'start it first' }
    $si = New-SandboxProcess (@("$PSScriptRoot\seed.mjs", "http://127.0.0.1:$Port", "$Sb\projects$Slot") + $Rest) $true $Node
    $si.Environment['TERN_PAIRING'] = New-PairingToken
    $r = Invoke-Captured $si; $r.Out; $r.Err; exit $r.Code
  }
  # The demo scenes (scenes.mjs) into the manifest the scene proxy reads.
  'scenes' {
    if (-not (Get-Server)) { throw 'start it first' }
    $si = New-SandboxProcess (@("$PSScriptRoot\scenes.mjs", "http://127.0.0.1:$Port", "$Sb\projects$Slot", "$Sb\scenes$Slot.json") + $Rest) $true $Node
    if ($env:TERN_LIMIT_S) { $si.Environment['TERN_LIMIT_S'] = $env:TERN_LIMIT_S }
    $si.Environment['TERN_PAIRING'] = New-PairingToken
    $r = Invoke-Captured $si; $r.Out; $r.Err; exit $r.Code
  }
  # The scene proxy: 127.0.0.1:4783 in front of this server (the demo's, on 4785). proxy stop ends it.
  'proxy' {
    $pf = "$Sb\proxy$Slot.pid"
    $old = if (Test-Path $pf) { Get-Process -Id (Get-Content $pf) -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $Node } }
    if ($Rest -contains 'stop') { if ($old) { Stop-Process -Id $old.Id -Force; 'proxy stopped' } else { 'proxy not running' }; Remove-Item $pf -ErrorAction SilentlyContinue; break }
    if ($old) { "proxy already running, pid $($old.Id)"; break }
    if ($Port -eq 4783) { throw 'the proxy stands in front of the demo server: TERN_SANDBOX=demo' }
    if (Get-NetTCPConnection -State Listen -LocalPort 4783 -ErrorAction SilentlyContinue) { throw 'port 4783 in use: stop the sandbox there first' }
    $log = "$Sb\logs\proxy$Slot.log"
    $si = New-SandboxProcess @() $false "$env:SystemRoot\System32\cmd.exe"
    $cmdline = "/d /s /c `"`"$Node`" `"$PSScriptRoot\scene-proxy.mjs`" 4783 $Port `"$Sb\scenes$Slot.json`" > `"$log`" 2>&1`""
    $su = New-CimInstance -ClassName Win32_ProcessStartup -ClientOnly -Property @{ ShowWindow = [uint16]0; EnvironmentVariables = [string[]]@($si.Environment.Keys | ForEach-Object { "$_=$($si.Environment[$_])" }) }
    $made = Invoke-CimMethod Win32_Process Create -Arguments @{ CommandLine = "`"$($si.FileName)`" $cmdline"; CurrentDirectory = $si.WorkingDirectory; ProcessStartupInformation = $su }
    if ($made.ReturnValue -ne 0) { throw "proxy was not started: $($made.ReturnValue)" }
    $p = $null
    foreach ($i in 1..40) {
      $c = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($made.ProcessId) AND Name='node.exe'"
      if ($c -and (Get-NetTCPConnection -State Listen -LocalPort 4783 -ErrorAction SilentlyContinue)) { $p = $c; break }; Start-Sleep -Milliseconds 250
    }
    if (-not $p) { throw "proxy did not start, see $log" }
    Set-Content $pf $p.ProcessId; "proxy pid $($p.ProcessId): 127.0.0.1:4783 -> 127.0.0.1:$Port"
  }
  # A code that the other isolated server can link to this one with.
  'linkcode' {
    if (-not (Get-Server)) { throw 'start it first' }
    $si = New-SandboxProcess @("$PSScriptRoot\link.mjs", "http://127.0.0.1:$Port") $true $Node
    $si.Environment['TERN_PAIRING'] = New-PairingToken
    $r = Invoke-Captured $si; $r.Out; $r.Err; exit $r.Code
  }
  'cli' { $r = Invoke-Captured (New-SandboxProcess $Rest $true); $r.Out; $r.Err; exit $r.Code }
  default { throw "unknown command $Cmd" }
}
