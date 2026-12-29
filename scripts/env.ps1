# Dot-source to get project-local toolchain paths. Changes only this process.
$Global:TernRoot = (git -C $PSScriptRoot rev-parse --path-format=absolute --git-common-dir | Split-Path)
$t = Join-Path $TernRoot 'tools\toolchain'
$env:JAVA_HOME = "$t\jdk"
$env:ANDROID_HOME = "$t\android-sdk"
$env:ANDROID_SDK_ROOT = $null
$env:GRADLE_USER_HOME = "$t\gradle-home"     # never the user's own .gradle
$env:ANDROID_USER_HOME = "$t\android-user"
$env:PNPM_HOME = "$t\pnpm-home"
$env:COREPACK_ENABLE_DOWNLOAD_PROMPT = '0'
# Once per process: scripts that are called in a loop would make it grow until Windows starts no program any more.
$mine = "$t\jdk\bin;$t\node;$t\pnpm\node_modules\.bin;"
if (-not $env:Path.StartsWith($mine)) { $env:Path = $mine + $env:Path }
$Global:Adb = "$t\android-sdk\platform-tools\adb.exe"
$Global:Node = "$t\node\node.exe"
