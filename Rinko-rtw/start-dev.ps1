param([switch]$InitializeOnly, [switch]$WindowsSetup = $true, [string]$ProfilePath)

$ErrorActionPreference = 'Stop'
$references = Join-Path $PSScriptRoot '..\references'
$core = Join-Path $references 'rintawa-c0b9bbe\target\release\rintawa.exe'
$packages = Join-Path $references 'rtwKit-8def14d\native-dev-artifacts'
$template = Join-Path $PSScriptRoot 'build\dev\text-roleplay-minecraft-dev.rtw'
$profile = Join-Path $PSScriptRoot 'build\dev\home-8def14d'
$bundled = Test-Path -LiteralPath (Join-Path $PSScriptRoot 'rtwKit\web-runtime.rtw')
if ($WindowsSetup) {
    $core = Join-Path $env:LOCALAPPDATA 'Programs\Rintawa\rintawa.exe'
    $profile = Join-Path $PSScriptRoot 'build\dev\home-windows-8def14d'
}
if ($env:RINTAWA_BINARY) { $core = $env:RINTAWA_BINARY }
if (!(Test-Path -LiteralPath $core)) { throw "Install Rintawa dev.103 or set RINTAWA_BINARY. Missing $core" }
if ($bundled) {
    $packages = Join-Path $PSScriptRoot 'rtwKit'
    $template = Join-Path $PSScriptRoot 'text-roleplay-minecraft-dev.rtw'
    $profile = Join-Path $PSScriptRoot 'home-windows-8def14d'
}
if ($ProfilePath) { $profile = [IO.Path]::GetFullPath($ProfilePath) }

# Get-FileHash may be unavailable in Windows PowerShell launched with a
# different PowerShell module path. Stream files with the built-in .NET API.
function Get-RinkoFileDigest([string]$Path) {
    $stream = [IO.File]::OpenRead($Path)
    try {
        $sha = [Security.Cryptography.SHA256]::Create()
        try { return [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '').ToLowerInvariant() }
        finally { $sha.Dispose() }
    } finally { $stream.Dispose() }
}

# Check the exact host requirement before touching the selected profile.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($template)
try {
    $reader = [IO.StreamReader]::new($archive.GetEntry('template.json').Open())
    try { $metadata = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
} finally { $archive.Dispose() }
$runtime = Join-Path $packages 'web-runtime.rtw'
$hash = Get-RinkoFileDigest $runtime
$required = @($metadata.hostRequirements | Where-Object { $_.target -eq 'rintawa.runtime.web-bundle@2' })
if ($required.Count -ne 1 -or $required[0].artifact -ne "sha256:$hash") {
    throw "Incompatible web-runtime.rtw. Use the runtime and world template from the same Rinko build."
}
if (!$bundled -and !$ProfilePath -and $WindowsSetup -and !(Test-Path $profile) -and
    ((Test-Path "$PSScriptRoot\build\dev\home-windows-e4912ac\.minecraft-world") -or
     (Test-Path "$PSScriptRoot\build\dev\home-windows-motion\.minecraft-world"))) {
    Write-Host 'Migrating a copy of the previous Minecraft profile...'
    & python -X utf8 "$PSScriptRoot\upgrade-windows.py"
    if ($LASTEXITCODE) { throw 'Profile migration failed. The original profile is unchanged.' }
}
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
            settings = @('background-task')
        }
        'settings-ui' = @{ settings = @('background-task'); appearance = @('background-task') }
        'package-manager' = @{ ui = @('background-task', 'asset-read'); hub = @('background-task', 'asset-read'); storage = @('background-task'); backend = @('background-task'); settings = @('background-task') }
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
    $digest = Get-RinkoFileDigest $template
    $world = Invoke-Core world-create --template "sha256:$digest" --title 'Text Roleplay + Minecraft Dev' --approve-runtime-permissions
    $world
    $id = [regex]::Match(($world -join "`n"), '(?m)^world = ([0-9a-f-]+)$').Groups[1].Value
    if (!$id) { throw 'Core did not return the Minecraft World ID' }
    [IO.File]::WriteAllText($marker, $id)
}

if ($InitializeOnly) {
    Invoke-Core run --once
} else {
    # The desktop integration is optional. Only the verified setup belonging to
    # this kit may respond, and only for the lifetime of this launch script.
    if ($bundled -and $WindowsSetup) {
        try {
            $exe = Join-Path $PSScriptRoot 'Rinko-Setup.exe'
            $manifest = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'SHA256SUMS')
            $match = @($manifest | Where-Object { $_ -match '^[0-9a-f]{64}  Rinko-Setup\.exe$' })
            if ($match.Count -ne 1 -or (Get-RinkoFileDigest $exe) -ne $match[0].Substring(0,64)) {
                throw 'Installer checksum mismatch.'
            }
            Start-Process -FilePath $exe -WorkingDirectory $PSScriptRoot -ArgumentList @('--panel', "$PID") -WindowStyle Hidden
        } catch {
            Write-Warning "Could not start the Rinko installer. The offline ZIP is still available. $_"
        }
    }
    & $core --home $profile run
    exit $LASTEXITCODE
}
