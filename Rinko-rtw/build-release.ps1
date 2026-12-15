param(
    [Parameter(Mandatory = $true)]
    [string]$TextRoleplayTemplate,
    [Parameter(Mandatory = $true)]
    [string]$LegacyModJar
)

$ErrorActionPreference = 'Stop'
$version = '0.1.0-alpha'
$root = Split-Path -Parent $PSScriptRoot
$legacy = (Resolve-Path -LiteralPath $LegacyModJar).Path
if ([IO.Path]::GetFileName($legacy) -ne "tungsten-bot-$version.jar") {
    throw "Expected the standalone tungsten-bot-$version.jar from the archived release"
}
$kit = Join-Path $root 'references\rtwKit'
$build = Join-Path $PSScriptRoot 'build'
$dist = Join-Path $root "dist\$version"
$template = (Resolve-Path $TextRoleplayTemplate).Path

& (Join-Path $PSScriptRoot 'build.ps1')

Push-Location $kit
try {
    npm.cmd ci --ignore-scripts --no-audit --no-fund
    if ($LASTEXITCODE) { throw 'Could not install the pinned rtwKit browser dependencies' }
    npm.cmd run build --workspace @rintawa/chat
    if ($LASTEXITCODE) { throw 'Chat build failed' }
    cargo +1.99.1 build --locked --release --target wasm32-unknown-unknown `
        -p rintawa-narrator -p rintawa-inference-provider
    if ($LASTEXITCODE) { throw 'Narrator or AI Provider WASM build failed' }
    $encoder = Join-Path $kit 'target\debug\rtwkit-componentize.exe'
    $wasm = Join-Path $kit 'target\wasm32-unknown-unknown\release'
    & $encoder (Join-Path $wasm 'rintawa_narrator.wasm') (Join-Path $build 'narrator.wasm')
    if ($LASTEXITCODE) { throw 'Narrator component encoding failed' }
    & $encoder (Join-Path $wasm 'rintawa_inference_provider.wasm') (Join-Path $build 'ai-provider.wasm')
    if ($LASTEXITCODE) { throw 'AI Provider component encoding failed' }
} finally {
    Pop-Location
}

New-Item -ItemType Directory -Path $dist -Force | Out-Null
$world = Join-Path $dist 'text-roleplay-minecraft.rtw'
$provider = Join-Path $dist 'ai-provider.rtw'
python (Join-Path $PSScriptRoot 'test-template.py') $template `
    --chat-web-dir (Join-Path $kit 'packages\chat\dist') `
    --narrator-wasm (Join-Path $build 'narrator.wasm') `
    --ai-provider-wasm (Join-Path $build 'ai-provider.wasm') `
    --ai-provider-output $provider --output $world
if ($LASTEXITCODE) { throw 'World template packaging failed' }

$jar = "tungsten-bot-$version.jar"
if ($legacy -ne (Join-Path $dist $jar)) { Copy-Item -LiteralPath $legacy -Destination $dist -Force }
Copy-Item (Join-Path $build 'minecraft.rtw') $dist -Force
@($jar, 'minecraft.rtw', 'ai-provider.rtw', 'text-roleplay-minecraft.rtw') | ForEach-Object {
    $digest = (Get-FileHash -LiteralPath (Join-Path $dist $_) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$digest  $_"
} | Set-Content -Encoding ascii (Join-Path $dist 'SHA256SUMS')
Write-Output "Release files: $dist"
