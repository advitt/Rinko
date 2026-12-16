param([switch]$InitializeOnly)

$ErrorActionPreference = 'Stop'
$references = Join-Path $PSScriptRoot '..\references'
$core = Join-Path $references 'rintawa-c0b9bbe\target\release\rintawa.exe'
$packages = Join-Path $references 'rtwKit-81ffdcb\native-dev-artifacts'
$template = Join-Path $PSScriptRoot 'build\dev\text-roleplay-minecraft-dev.rtw'
$profile = Join-Path $PSScriptRoot 'build\dev\home-81ffdcb'
$marker = Join-Path $profile '.minecraft-world'

function Invoke-Core {
    $result = & $core --home $profile @args
    if ($LASTEXITCODE) { throw "Core failed: $($args[0])" }
    $result
}

if (!(Test-Path $marker)) {
    $baseline = @{
        'web-runtime' = @{ runtime = @('background-task', 'loopback-listen') }
        'web-ui' = @{
            shell = @('background-task', 'world-session-read', 'composition-read', 'world-session-write',
                      'runtime-policy-write', 'secret-manage', 'asset-read', 'asset-import')
            home = @('background-task', 'world-session-read', 'asset-read')
        }
        'settings-ui' = @{ settings = @('background-task'); appearance = @('background-task') }
        'package-manager' = @{ ui = @('background-task'); backend = @('background-task'); settings = @('background-task') }
        'ai-provider' = @{
            backend = @('background-task', 'shared-credential-read')
            settings = @('background-task', 'secret-prompt', 'credential-manage')
        }
    }
    foreach ($slug in @('web-runtime', 'web-ui', 'settings-ui', 'package-manager', 'ai-provider')) {
        $installed = Invoke-Core install (Join-Path $packages "$slug.rtw")
        $instance = [regex]::Match(($installed -join "`n"), '(?m)^instance = (\S+)$').Groups[1].Value
        if (!$instance) { throw "Cannot determine instance for $slug" }
        foreach ($component in $baseline[$slug].Keys) {
            foreach ($permission in $baseline[$slug][$component]) {
                Invoke-Core grant-runtime $instance $component $permission | Out-Null
            }
        }
    }
    Invoke-Core package-install $template
    $digest = (Get-FileHash -LiteralPath $template).Hash.ToLowerInvariant()
    $world = Invoke-Core world-create --template "sha256:$digest" --title 'Text Roleplay + Minecraft Dev' --approve-runtime-permissions
    $world
    $id = [regex]::Match(($world -join "`n"), '(?m)^world = ([0-9a-f-]+)$').Groups[1].Value
    if (!$id) { throw 'Core did not return the Minecraft World ID' }
    [IO.File]::WriteAllText($marker, $id)
}

if ($InitializeOnly) {
    Invoke-Core run --once
} else {
    & $core --home $profile run
    exit $LASTEXITCODE
}
