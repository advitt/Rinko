param([switch]$Dev, [switch]$HubStandalone, [switch]$Updates, [string]$Esbuild, [string]$BlockCatalog)

$ErrorActionPreference = 'Stop'
if ($Updates) {
    if ($HubStandalone -or $Dev) { throw 'Use -Updates alone to build both panel variants' }
    $Dev=$true
}
$PSNativeCommandUseErrorActionPreference = $true
$kitName = if ($Dev) { 'rtwKit-fc5566e' } else { 'rtwKit' }
$kit = Join-Path $PSScriptRoot "..\references\$kitName"
if ($Esbuild) {
    $Esbuild = (Resolve-Path -LiteralPath $Esbuild).Path
    if ((& $Esbuild --version) -ne '0.25.12') { throw 'Expected esbuild 0.25.12' }
    $EsbuildPath = $Esbuild
    $esbuildOptions = @()
} else {
    $EsbuildPath = ''
    $Esbuild = 'npx.cmd'
    $esbuildOptions = @('--yes', 'esbuild@0.25.12')
}
if ($BlockCatalog) {
    $BlockCatalog = (Resolve-Path -LiteralPath $BlockCatalog).Path
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath $BlockCatalog).Hash -ne 'A3380F34BD4D96F171BE0E1C8CC456C56ADABB337B39F7C4F5007446B76F992C') {
        throw 'Unexpected Minecraft 1.21.1 block catalog'
    }
}
if ($HubStandalone -and !$Dev) { throw 'Use -Dev -HubStandalone after the full -Dev build' }
$features = if ($HubStandalone) { @('--features', 'hub-standalone') } elseif ($Dev) { @('--features', 'dev') } else { @() }
$standalone = if ($HubStandalone) { 'true' } else { 'false' }
$output = if ($HubStandalone) { 'build/hub' } elseif ($Dev) { 'build/dev' } else { 'build' }
$define = if ($Dev) { 'true' } else { 'false' }
[string[]]$inject = if ($Dev) { '--inject:./dev-inbox.ts' }
if (!$Dev) { & (Join-Path $PSScriptRoot 'prepare-rtwkit.ps1') }
Push-Location $PSScriptRoot
try {
    cargo +1.99.1 build --locked --release --target wasm32-unknown-unknown @features
    if ($LASTEXITCODE) { throw 'WASM build failed' }
    Push-Location $kit
    try {
        cargo +1.99.1 build --locked -p rtwkit-componentize
        if ($LASTEXITCODE) { throw 'Component encoder build failed' }
    } finally {
        Pop-Location
    }
    & $Esbuild @esbuildOptions panel.ts --bundle --format=esm `
        "--define:RINTAWA_DEV=$define" "--define:RINKO_HUB_STANDALONE=$standalone" "--alias:@rintawa/bridge=../references/$kitName/web/bridge/src/index.ts" `
        "--alias:@rintawa/domain=../references/$kitName/web/domain/src/index.ts" "--outfile=$output/main.js" @inject
    if ($LASTEXITCODE) { throw 'Panel build failed' }
    & "$kit\target\debug\rtwkit-componentize.exe" `
        target/wasm32-unknown-unknown/release/rintawa_minecraft.wasm "$output/backend.wasm"
    if ($LASTEXITCODE) { throw 'WASM component encoding failed' }
    python pack.py $output
    if ($LASTEXITCODE) { throw 'RTW packaging failed' }
    if ($Updates) {
        & $PSCommandPath -Dev -HubStandalone -Esbuild $EsbuildPath
        python pack-updates.py
        if ($LASTEXITCODE) { throw 'Update packaging failed' }
    } elseif ($Dev -and !$HubStandalone) {
        python prepare-dev-policy.py
        if ($LASTEXITCODE) { throw 'Dev policy preparation failed' }
        if ($BlockCatalog) {
            Copy-Item -LiteralPath $BlockCatalog -Destination "$output/policy-src/crates/narrative-policy/src/block-catalog.json" -Force
        } else {
            python build-block-catalog.py
            if ($LASTEXITCODE) { throw 'Minecraft block catalog build failed' }
        }
        cargo +1.99.1 build --locked --release --target wasm32-unknown-unknown `
            --manifest-path "$output/policy-src/Cargo.toml" -p rintawa-narrative-policy
        if ($LASTEXITCODE) { throw 'Dev policy build failed' }
        & "$kit\target\debug\rtwkit-componentize.exe" `
            "$output/policy-src/target/wasm32-unknown-unknown/release/rintawa_narrative_policy.wasm" "$output/policy.wasm"
        if ($LASTEXITCODE) { throw 'Dev policy encoding failed' }
        node "$kit/node_modules/vite/bin/vite.js" build --config dev-chat.vite.mjs
        if ($LASTEXITCODE) { throw 'Dev Chat UI build failed' }
        python build-dev-template.py
        if ($LASTEXITCODE) { throw 'Dev template packaging failed' }
    }
} finally {
    Pop-Location
}
