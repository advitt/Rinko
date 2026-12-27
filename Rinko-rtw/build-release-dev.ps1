param([string]$ByakushikiJar)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$properties = ConvertFrom-StringData (Get-Content -Raw -LiteralPath "$root\Rinko\gradle.properties")
$version = $properties.mod_version
$dist = Join-Path $root "dist\$version"
$build = Join-Path $PSScriptRoot 'build\dev'
if (!$ByakushikiJar) {
    & "$root\tungsten-bot\gradlew.bat" -p "$root\tungsten-bot" build
    if ($LASTEXITCODE) { throw 'Byakushiki build failed' }
    $ByakushikiJar = "$root\tungsten-bot\build\libs\tungsten-bot-$($properties.byakushiki_version).jar"
}
$ByakushikiJar = (Resolve-Path -LiteralPath $ByakushikiJar).Path
& "$root\Rinko\gradlew.bat" -p "$root\Rinko" build "-PbyakushikiJar=$ByakushikiJar"
if ($LASTEXITCODE) { throw 'Fabric build failed' }
$previousBase = $env:RINKO_BYAKUSHIKI
try {
    $env:RINKO_BYAKUSHIKI = $ByakushikiJar
    & "$PSScriptRoot\build.ps1" -Dev
    New-Item -ItemType Directory -Path $dist -Force | Out-Null
    $jar = "rinko-$version.jar"
    $template = 'text-roleplay-minecraft-dev.rtw'
    Copy-Item "$root\Rinko\build\libs\$jar" $dist -Force
    Copy-Item "$build\$template" $dist -Force
    & "$PSScriptRoot/package-dev.ps1" -Destination $dist
} finally {
    $env:RINKO_BYAKUSHIKI = $previousBase
}

Write-Output "Release files: $dist"
