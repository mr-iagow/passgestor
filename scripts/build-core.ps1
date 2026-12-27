# Gera app/libs/core.aar a partir de core/ com gomobile bind.
# Uso: pwsh scripts/build-core.ps1
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$ndkVersion = '29.0.14206865'
$goRoot = Join-Path $env:USERPROFILE 'sdk\go1.26.12'

if (Test-Path (Join-Path $goRoot 'bin\go.exe')) {
    $env:PATH = (Join-Path $goRoot 'bin') + ';' + $env:PATH
}
$env:PATH = (Join-Path $env:USERPROFILE 'go\bin') + ';' + $env:PATH
$env:ANDROID_HOME = $sdk
$env:ANDROID_NDK_HOME = Join-Path $sdk "ndk\$ndkVersion"
if (-not (Test-Path $env:ANDROID_NDK_HOME)) { throw "NDK $ndkVersion não encontrado em $env:ANDROID_NDK_HOME" }

Push-Location (Join-Path $root 'core')
try {
    go test ./...
    if ($LASTEXITCODE) { throw 'go test falhou' }
    # gobind precisa estar no PATH na mesma versão fixada no go.mod
    go install golang.org/x/mobile/cmd/gobind
    if ($LASTEXITCODE) { throw 'go install gobind falhou' }
    New-Item -ItemType Directory -Force (Join-Path $root 'app\libs') | Out-Null
    $bindArgs = @(
        'tool', 'gomobile', 'bind',
        '-target=android/arm64,android/amd64',
        '-androidapi', '26',
        '-javapkg', 'app.passgestor',
        '-trimpath', '-ldflags=-s -w',
        '-o', (Join-Path $root 'app\libs\core.aar'),
        '.'
    )
    & go @bindArgs
    if ($LASTEXITCODE) { throw 'gomobile bind falhou' }
} finally {
    Pop-Location
}
Write-Host 'OK: app/libs/core.aar'
