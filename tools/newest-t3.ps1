# Brings the tests to T3's newest nightly (the user, 2027-01-02: only the newest T3 counts, the old one never):
#   tools\newest-t3.ps1          the commit of the oracle, its stage and every golden; then read the diff of fixtures\ and run the tests
#   tools\newest-t3.ps1 -Look    only prints the newest version, for example 0.1.19-nightly.20270101.7137
# The sandbox server needs nothing of this: it takes the newest by itself when it starts.
param([switch]$Look)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$api = 'https://api.github.com/repos/pingdotgg/t3code'
$releases = Invoke-RestMethod "$api/releases?per_page=20" -TimeoutSec 20
$tag = ($releases |
    Where-Object { $_.tag_name -match '^v\d+\.\d+\.\d+-nightly\.\d+\.\d+$' -and ($_.assets.name -like '*-win32-x64.zip') } |
    Sort-Object { [datetime]$_.published_at } | Select-Object -Last 1).tag_name
if (-not $tag) { throw 'no nightly among the latest releases' }
if ($Look) { return $tag.Substring(1) }

. "$PSScriptRoot\..\scripts\env.ps1"
$commit = (Invoke-RestMethod "$api/commits/$tag" -TimeoutSec 20).sha
$ref = "$PSScriptRoot\oracle\T3_REF"
if ((Get-Content $ref -TotalCount 1).Trim() -eq $commit) { "already at the newest, $tag ($commit)"; return }
# Reference source: only ever fetched, never checked out.
& git -C "$TernRoot\.t3ref" fetch origin main; if ($LASTEXITCODE) { throw 'fetch failed' }
& git -C "$TernRoot\.t3ref" cat-file -e "$commit^{commit}"; if ($LASTEXITCODE) { throw "$commit is not in .t3ref" }
[IO.File]::WriteAllText($ref, "$commit`n")
"T3_REF is $commit ($tag)"
foreach ($step in 'setup', 'golden') {
  & "$TernRoot\scripts\g.ps1" -Exec pwsh -NoProfile -File "$PSScriptRoot\oracle\$step.ps1"
  if ($LASTEXITCODE) { throw "$step failed: T3 changed something the oracle has to follow (tools\oracle\README.md)" }
}
'goldens made anew: read the diff of fixtures\, then run core:protocol, core:sync and core:testing'
