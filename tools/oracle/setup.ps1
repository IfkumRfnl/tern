# Stages T3's client packages (contracts, shared, client-runtime and what it needs) at the commit in tools\oracle\T3_REF under tools\toolchain (git-ignored) and installs
# their locked dependencies without running any script. .t3ref is only read: the files come from `git archive` of that
# commit, so any commit in the clone (origin/main too) can be staged without a checkout. Run through scripts\g.ps1:
#   scripts\g.ps1 -Exec pwsh -NoProfile -File tools\oracle\setup.ps1 [-Ref <commit>]
# -Ref stages another commit for a look; the goldens are made only from the one in T3_REF (lib/load.mjs checks it).
param([string]$Ref)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\..\..\scripts\env.ps1"
$git = "$TernRoot\.t3ref"; $stage = "$TernRoot\tools\toolchain\oracle"
if (-not $Ref) { $Ref = (Get-Content "$PSScriptRoot\T3_REF" -TotalCount 1).Trim() }
$sha = (& git -C $git rev-parse --verify "$Ref^{commit}").Trim()
if ($LASTEXITCODE) { throw "$Ref is not a commit in .t3ref" }
# A fresh stage: files T3 deleted since the last staging must not stay behind. The pnpm store keeps the downloads.
if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
New-Item -ItemType Directory -Force $stage | Out-Null
$tar = "$TernRoot\tools\toolchain\oracle-stage.tar"
# client-runtime's source-control registry needs the host packages; they need only effect, diff and yaml. The provider
# packages are left out (vendor SDKs): lib/load.mjs stubs providerClients.ts instead.
$hosts = @(& git -C $git ls-tree --name-only $sha packages/ | Where-Object { $_ -like 'packages/source-control-*' -and $_ -ne 'packages/source-control-testing' })
$packages = @('packages/contracts', 'packages/shared', 'packages/client-runtime', 'packages/provider-core') + $hosts
$paths = @('package.json', 'pnpm-workspace.yaml', 'pnpm-lock.yaml', '.pnpmfile.cjs', 'patches') + $packages
$present = @($paths | Where-Object { & git -C $git cat-file -e "${sha}:$_" 2>$null; -not $LASTEXITCODE })
& git -C $git archive --format=tar -o $tar $sha -- @present
if ($LASTEXITCODE) { throw 'git archive failed' }
& "$env:SystemRoot\System32\tar.exe" -xf $tar -C $stage
if ($LASTEXITCODE) { throw 'unpacking failed' }
Remove-Item $tar
Get-ChildItem Env: | Where-Object { $_.Name -like 'T3CODE_*' -or $_.Name -like 'CLAUDE*' -or $_.Name -like 'npm_config_*' } | ForEach-Object { Remove-Item "Env:$($_.Name)" }
# An empty user config and home: no registry token or setting of the user's reaches pnpm.
$empty = "$TernRoot\tools\toolchain\oracle-home"; New-Item -ItemType Directory -Force $empty | Out-Null
New-Item -ItemType File -Force "$empty\.npmrc" | Out-Null
$env:NPM_CONFIG_USERCONFIG = "$empty\.npmrc"; $env:USERPROFILE = $empty; $env:HOME = $empty
$env:APPDATA = "$empty\AppData\Roaming"; $env:LOCALAPPDATA = "$empty\AppData\Local"; $env:XDG_CONFIG_HOME = $empty
$env:CI = '1'
$filters = @($packages | ForEach-Object { '--filter'; "./$_" })
Push-Location $stage
try {
  & pnpm install --frozen-lockfile --ignore-scripts --store-dir "$TernRoot\tools\toolchain\pnpm-store" `
    @filters --prod --child-concurrency 2 --network-concurrency 8
  $code = $LASTEXITCODE
} finally { Pop-Location }
# The id last, so a stage whose install failed is never taken for a good one.
if ($code -eq 0) { [IO.File]::WriteAllText("$stage\T3_REF", $sha); "staged $sha" }
exit $code
