param([switch]$PrepareExternalSigning, [switch]$GigaAmV4)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$desktop = Join-Path $root 'desktop'
$output = Join-Path $desktop 'release\windows'
if (Test-Path $output) { throw "Move or remove the previous build first: $output" }
foreach ($tool in @('npm.cmd', 'cargo', 'cl')) {
    if (!(Get-Command $tool -ErrorAction SilentlyContinue)) { throw "Required build tool is missing: $tool" }
}
function Invoke-Build([string]$Command, [string[]]$Arguments) {
    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Build command failed: $Command (exit $LASTEXITCODE)" }
}
. "$PSScriptRoot\windows-runtime-assets.ps1"
. "$PSScriptRoot\windows-crt-assets.ps1"
$previous = @{}
foreach ($key in @('GOVORUN_BUILD_ID', 'GOVORUN_UPDATE_FEED_URL', 'GOVORUN_ACCOUNT_ORIGIN', 'GOVORUN_AUTH_SCHEME', 'TAURI_CONFIG', 'CARGO_TARGET_DIR')) {
    $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
Push-Location $desktop
try {
    $env:GOVORUN_BUILD_ID = [DateTime]::UtcNow.ToString('yyyyMMdd.HHmmZ')
    if (!$env:GOVORUN_UPDATE_FEED_URL) { $env:GOVORUN_UPDATE_FEED_URL = 'https://govorun.club/updates/tauri/test.json' }
    $env:GOVORUN_ACCOUNT_ORIGIN = $null
    $env:GOVORUN_AUTH_SCHEME = $null
    $env:TAURI_CONFIG = @{identifier='com.govorun.app'; productName='Говорун'} | ConvertTo-Json -Compress
    if (!$env:CARGO_TARGET_DIR) { $env:CARGO_TARGET_DIR = Join-Path $desktop 'target' }
    $gate = $env:GOVORUN_WINDOWS_SDK_GATE
    if (!$gate) { $gate = Join-Path $root 'windows' }
    if (!(Test-Path "$gate\scripts\setup.ps1")) { throw 'Set GOVORUN_WINDOWS_SDK_GATE to the prepared, verified SDK gate' }
    $env:CARGO_TARGET_DIR = [IO.Path]::GetFullPath($env:CARGO_TARGET_DIR)
    if ($GigaAmV4) { & "$gate\scripts\setup.ps1" -GigaAmV4 }
    else { & "$gate\scripts\setup.ps1" }
    Invoke-Build 'npm.cmd' @('ci')
    Invoke-Build 'npm.cmd' @('run', 'check')
    Invoke-Build 'npm.cmd' @('run', 'build')
    New-Item -ItemType Directory -Path $output | Out-Null
    $features = 'custom-protocol'
    if ($GigaAmV4) {
        . "$PSScriptRoot\windows-v4-assets.ps1"
        Invoke-Build 'bash' @("$root/android/scripts/download-model.sh", "--desktop")
        New-GovorunV4Assets -Directory "$output\native" -Gate $gate -AndroidAssets "$root\android\app\src\main\assets" `
            -GraphDirectory "$desktop\resources\gigaam-v4" -Cache "$env:CARGO_TARGET_DIR\v4-native-packages"
        $features += ',gigaam-v4'
    } else {
        $features += ',gigaam-v3'
        New-GovorunSdkAssets -Directory "$output\native" -Gate $gate -VadDirectory "$gate\Native\vad"
    }
    Copy-GovorunAppLocalCrt -Directory $output
    $resources = @{}
    $resources["$output\native"] = 'native/'
    $resources["$desktop\THIRD_PARTY_LICENSES.txt"] = 'THIRD_PARTY_LICENSES.txt'
    Get-ChildItem $output -Filter '*.dll' | ForEach-Object { $resources[$_.FullName] = $_.Name }
    $key = (Get-Content "$desktop\src-tauri\update-public-keys.json" -Raw | ConvertFrom-Json).ordinary
    $config = @{identifier='com.govorun.app';productName='Говорун';
        plugins=@{updater=@{pubkey=$key}};
        bundle=@{targets=@('nsis');createUpdaterArtifacts=$false;resources=$resources}}
    if($PrepareExternalSigning){
        if($env:CARGO_TARGET_DIR -cne (Join-Path $desktop 'target')){throw 'External signing requires the repository-local target directory'}
        . "$PSScriptRoot\windows-signpath-package.ps1"
        $external=Join-Path $output 'external-signing'
        New-Item -ItemType Directory -Path $external|Out-Null
        $version=(Get-Content "$desktop\src-tauri\tauri.conf.json" -Raw|ConvertFrom-Json).version
        Write-GovorunNsisSigningHook "$external\full-hook.nsh" 'Capture' 'full' $version
        $config.bundle.useLocalToolsDir=$true
        $config.bundle.windows=@{nsis=@{installerHooks="$external\full-hook.nsh"}}
    }
    $configPath = Join-Path $output 'local-tauri-bundle.json'
    $config | ConvertTo-Json -Depth 8 | Set-Content -Encoding utf8 $configPath
    Invoke-Build 'npm.cmd' @('exec', '--', 'tauri', 'build', '--ci', '--features', $features, '--config', $configPath, '--', '--no-default-features')
    if ($GigaAmV4) {
        & "$desktop\packaging\windows\build-portable-launcher.ps1" -OutputPath "$output\portable\Govorun.exe"
    }
    if($PrepareExternalSigning){
        Save-GovorunNsisRecipe 'full'
        # Same host and installer identity; omit only the separately retained model.
        $leanResources=@{}
        foreach($path in $resources.Keys){if($path -ne "$output\native"){$leanResources[$path]=$resources[$path]}}
        foreach($entry in Get-ChildItem "$output\native"){
            if($entry.Name -ne 'Models'){$leanResources[$entry.FullName]='native/'+$entry.Name+$(if($entry.PSIsContainer){'/'}else{''})}
        }
        if ($GigaAmV4) {
            foreach ($name in 'frontend.onnx', 'encoder-1200.onnx', 'encoder-3001.onnx') {
                $leanResources["$output\native\Models\$name"] = "native/Models/$name"
            }
        }
        Write-GovorunNsisSigningHook "$external\update-hook.nsh" 'Capture' 'update' $version
        $config.bundle.resources=$leanResources
        $config.bundle.windows.nsis.installerHooks="$external\update-hook.nsh"
        $leanConfig=Join-Path $output 'local-tauri-update.json'
        $config|ConvertTo-Json -Depth 8|Set-Content -Encoding utf8 $leanConfig
        Invoke-Build 'npm.cmd' @('exec','--','tauri','bundle','--ci','--features',$features,'--config',$leanConfig,'--bundles','nsis')
        Save-GovorunNsisRecipe 'update'
        Complete-GovorunExternalSigningPreparation $version
    }
    Write-Host "PASS local build: $output"
} finally {
    Pop-Location
    foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
}
