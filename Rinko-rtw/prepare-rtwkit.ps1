$ErrorActionPreference = 'Stop'
$revision = 'af4340b290bed5b1d3eab9b657682a23eb60bdd4'
$kit = Join-Path $PSScriptRoot '..\references\rtwKit'
$changes = Join-Path $PSScriptRoot 'rtwkit-minecraft.patch'

if (!(Test-Path (Join-Path $kit '.git'))) {
    if ((Test-Path $kit) -and (Get-ChildItem -LiteralPath $kit -Force | Select-Object -First 1)) {
        throw "Found a nonempty directory without a Git checkout: $kit"
    }
    New-Item -ItemType Directory -Path $kit -Force | Out-Null
    git -C $kit init --quiet
    if ($LASTEXITCODE) { throw 'Could not initialize rtwKit checkout' }
    git -C $kit fetch --depth 1 https://github.com/martrtr/rtwKit.git $revision
    if ($LASTEXITCODE) { throw 'Could not fetch the pinned rtwKit revision' }
    git -C $kit checkout --detach FETCH_HEAD
    if ($LASTEXITCODE) { throw 'Could not check out rtwKit' }
}

$head = git -C $kit rev-parse HEAD
if ($LASTEXITCODE -or $head -ne $revision) {
    throw "rtwKit must be at $revision. Existing files were left untouched."
}

$previousPreference = $ErrorActionPreference
try {
    $ErrorActionPreference = 'Continue'
    $null = git -C $kit apply --reverse --check $changes 2>&1
    $alreadyApplied = $LASTEXITCODE -eq 0
} finally {
    $ErrorActionPreference = $previousPreference
}
if ($alreadyApplied) { return }
git -C $kit apply --check $changes
if ($LASTEXITCODE) { throw 'The Minecraft patch conflicts with the current rtwKit checkout' }
git -C $kit apply $changes
if ($LASTEXITCODE) { throw 'Could not apply the Minecraft patch' }
