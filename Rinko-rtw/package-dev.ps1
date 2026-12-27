param([Parameter(Mandatory=$true)][string]$Destination)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$version = (ConvertFrom-StringData (Get-Content -Raw -LiteralPath "$root\Rinko\gradle.properties")).mod_version
$kit = Join-Path $root 'references\rtwKit-8def14d'
$dest = [IO.Path]::GetFullPath($Destination)
python "$PSScriptRoot/installer/build.py"
if ($LASTEXITCODE) { throw 'Windows installer build failed' }
New-Item -ItemType Directory -Force -Path "$dest\rtwKit" | Out-Null
$files = @("rinko-$version.jar",'text-roleplay-minecraft-dev.rtw','Rinko.rtw','Rinko-Setup.exe','start-dev.ps1','start-windows.cmd','START-RU.txt','rtwKit/LICENSE')
Copy-Item -LiteralPath "$PSScriptRoot\start-dev.ps1","$PSScriptRoot\start-windows.cmd","$PSScriptRoot\START-RU.txt" -Destination $dest -Force
Copy-Item -LiteralPath "$kit\LICENSE" -Destination "$dest\rtwKit" -Force
foreach ($slug in 'web-runtime','web-ui','settings-ui','package-manager','ai-provider') {
    Copy-Item -LiteralPath "$kit\native-dev-artifacts\$slug.rtw" -Destination "$dest\rtwKit" -Force
    $files += "rtwKit/$slug.rtw"
}
Copy-Item -LiteralPath "$PSScriptRoot\build\dev\Rinko.rtw","$PSScriptRoot\build\dev\Rinko-Setup.exe" -Destination $dest -Force
$fabric = "Rinko-Fabric-1.21.1-$version.zip"
Copy-Item -LiteralPath "$PSScriptRoot\build\dev\$fabric" -Destination $dest -Force
$files += $fabric
$files | ForEach-Object {
    $digest = (Get-FileHash -LiteralPath (Join-Path $dest $_) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$digest  $_"
} | Set-Content -Encoding ascii (Join-Path $dest 'SHA256SUMS')

# Archive the manifest only. The user may already have a local profile here.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$output = Join-Path (Split-Path -Parent $dest) "Rinko-$version-Windows.zip"
$temporary = "$output.$([guid]::NewGuid()).tmp"
$zip = [IO.Compression.ZipFile]::Open($temporary, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($name in ($files + 'SHA256SUMS')) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, (Join-Path $dest $name), $name) | Out-Null
    }
} finally {
    $zip.Dispose()
}
Move-Item -LiteralPath $temporary -Destination $output -Force
Write-Output "Archive: $output"
