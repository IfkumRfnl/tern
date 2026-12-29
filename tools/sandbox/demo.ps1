# The demo scenes (docs/guides/demo-scenes.md): one command brings up a demo T3 server with threads that show agents,
# questions, a goal, a long history, pictures, pull request links and workflows, behind the scene proxy on 127.0.0.1:4783,
# and prints a pairing link for the debug app. Synthetic data only; nothing of the user's T3 is touched.
#   demo.ps1          up: seeds when the demo server was not running (about 2 minutes), else only makes sure of the proxy
#   demo.ps1 -Fresh   throws the demo server's data away and seeds again
#   demo.ps1 stop     stops the proxy and the demo server (their data stays; the next `up` seeds anew)
#   demo.ps1 pair     a new pairing link (each lasts 15 minutes and pairs once)
param([string]$Cmd = 'up', [switch]$Fresh)
$ErrorActionPreference = 'Stop'
$env:TERN_SANDBOX = 'demo'
Remove-Item Env:TERN_SANDBOX_VERSION -ErrorAction SilentlyContinue
$Sb = Join-Path (Resolve-Path "$PSScriptRoot\..\..") 'sandbox'
$Manifest = "$Sb\scenesdemo.json"
function Invoke-Sandbox { & pwsh -NoProfile -File "$PSScriptRoot\sandbox.ps1" @args; if ($LASTEXITCODE) { throw "sandbox.ps1 $($args -join ' ') failed ($LASTEXITCODE)" } }
function Show-Pairing {
  $token = (Invoke-Sandbox pair | Select-Object -Last 1).Trim()
  ''
  'Pair the debug app (dev.terncode.android.debug) with this link, valid 15 minutes, once:'
  "  http://127.0.0.1:4783/pair#token=$token"
}

switch ($Cmd) {
  'stop' { Invoke-Sandbox proxy stop; Invoke-Sandbox stop; break }
  'pair' { Show-Pairing; break }
  'up' {
    $running = (Invoke-Sandbox status | Select-Object -First 1) -like 'running*'
    if (-not (Test-Path "$Sb\dist\0.1.14-nightly.20261205.5766\t3.exe")) { Invoke-Sandbox install }
    # What runs (a working helper, an open question) does not outlive the server, so a server that has to start is seeded anew.
    if ($Fresh -or -not $running -or -not (Test-Path $Manifest)) {
      Invoke-Sandbox proxy stop | Out-Null
      if ($running) { Invoke-Sandbox stop | Out-Null }
      Invoke-Sandbox reset | Out-Null
      Remove-Item $Manifest -ErrorAction SilentlyContinue
      Invoke-Sandbox start
      Invoke-Sandbox scenes
      foreach ($w in 'harbour-notes', 'reef-charts', 'buoy-count') { Invoke-Sandbox cli workflow start $w --key demo | Select-Object -First 1 }
    }
    Invoke-Sandbox proxy
    Show-Pairing
    ''
    'Phone: adb reverse tcp:4783 tcp:4783'
  }
  default { throw "unknown command $Cmd (up, stop, pair)" }
}
