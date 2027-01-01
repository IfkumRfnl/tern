# Regenerates every golden at tools\oracle\T3_REF. Needs setup.ps1 once per T3_REF. One Node process at a time.
#   scripts\g.ps1 -Exec pwsh -NoProfile -File tools\oracle\golden.ps1
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\..\..\scripts\env.ps1"
# The fixtures of this checkout: $TernRoot is the main one's, also in a worktree.
$fixtures = (Resolve-Path "$PSScriptRoot\..\..\fixtures").Path
$out = "$fixtures\golden"; New-Item -ItemType Directory -Force $out | Out-Null
function Invoke-Oracle([string]$Mode, [string]$In, [string]$Name) {
  & $Node "$PSScriptRoot\run.mjs" $Mode $In "$out\$Name.json"
  if ($LASTEXITCODE) { throw "$Name failed" }
}
Invoke-Oracle session "$fixtures\sessions\stream-tools.jsonl" 'stream-tools.session'
foreach ($n in 'stream-tools', 'approval', 'question', 'failed', 'interrupt', 'queue-steer', 'fork', 'rollback', 'paging', 'reopen') {
  Invoke-Oracle items "$fixtures\sessions\$n.jsonl" "$n.items"
}
Invoke-Oracle fields '-' 'fields'
# The goldens of the sync core: fixtures\core
& $Node "$PSScriptRoot\goldens.mjs"; if ($LASTEXITCODE) { throw 'core goldens failed' }
Get-ChildItem $out | Select-Object Name, Length
