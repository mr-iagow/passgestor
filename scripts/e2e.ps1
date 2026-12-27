# Passbolt CE 5.10 DESCARTÁVEL no Docker + testes de ponta a ponta do núcleo (F4-14).
# Nunca aponta para o Passbolt da empresa: tudo roda em http://127.0.0.1:<porta>.
#
# Uso:
#   pwsh scripts/e2e.ps1            # apaga o ambiente anterior, sobe limpo, cria admins de teste e roda os testes
#   pwsh scripts/e2e.ps1 -NoTests   # só sobe limpo (sem admins nem testes)
#   pwsh scripts/e2e.ps1 -Down      # apaga containers, volumes e test/e2e/.env
#   -Port 9480                      # porta local (só 127.0.0.1)
#   -SeedN 500                      # itens em massa da Fase 4 (0 para pular)
#
# Links de convite e senhas nunca são impressos. Ver test/e2e/README.md.
param(
    [switch]$Down,
    [switch]$NoTests,
    [int]$Port = 9480,
    [int]$SeedN = 500
)
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$e2e = Join-Path $root 'test\e2e'
$compose = Join-Path $e2e 'compose.yml'
$mfaOff = Join-Path $e2e 'compose.mfa-off.yml'
$envFile = Join-Path $e2e '.env'

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    $env:PATH = 'C:\Program Files\Docker\Docker\resources\bin;' + $env:PATH
}
$goRoot = Join-Path $env:USERPROFILE 'sdk\go1.26.12'
if (Test-Path (Join-Path $goRoot 'bin\go.exe')) {
    $env:PATH = (Join-Path $goRoot 'bin') + ';' + $env:PATH
}

function Wait-Docker {
    docker info *> $null
    if ($LASTEXITCODE -eq 0) { return }
    $desktop = 'C:\Program Files\Docker\Docker\Docker Desktop.exe'
    if (-not (Test-Path $desktop)) { throw 'Docker não encontrado' }
    Write-Host 'Iniciando o Docker Desktop...'
    Start-Process $desktop
    for ($i = 0; $i -lt 60; $i++) {
        Start-Sleep 5
        docker info *> $null
        if ($LASTEXITCODE -eq 0) { return }
    }
    throw 'o Docker não respondeu em 5 minutos'
}

function Compose {
    # Função simples (sem param) para repassar "-v" e afins ao docker sem conflito.
    & docker compose -f $compose @args
    if ($LASTEXITCODE -ne 0) { throw "docker compose $($args -join ' ') saiu com $LASTEXITCODE" }
}

function ComposeMfaOff {
    # Inclui compose.mfa-off.yml (plugin de MFA desligado).
    & docker compose -f $compose -f $mfaOff @args
    if ($LASTEXITCODE -ne 0) { throw "docker compose (mfa-off) $($args -join ' ') saiu com $LASTEXITCODE" }
}

function Remove-Env {
    if (Test-Path $envFile) {
        ComposeMfaOff down -v --remove-orphans
        Remove-Item $envFile -Force
    } else {
        # Sem .env o compose recusa interpolar; uma senha qualquer basta para apagar.
        $env:DB_PASSWORD = 'apagar'
        ComposeMfaOff down -v --remove-orphans
        Remove-Item Env:DB_PASSWORD
    }
}

function New-DbPassword {
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return -join ($bytes | ForEach-Object { $_.ToString('x2') })
}

function Register-TestUser([string]$email, [string]$first, [string]$last, [string]$role) {
    if ($email -notmatch '^[a-z0-9._+-]+@example\.com$') { throw "e-mail de teste inválido: $email" }
    $cmd = "/usr/share/php/passbolt/bin/cake passbolt register_user -u $email -f $first -l $last -r $role"
    $out = docker compose -f $compose exec -T passbolt su -s /bin/bash -c $cmd www-data 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { throw "register_user $email falhou" }
    $m = [regex]::Match($out, 'http://127\.0\.0\.1:\d+/setup/(start|install)/[0-9a-f-]{36}/[0-9a-f-]{36}')
    if (-not $m.Success) { throw "register_user $email : link de ativação não encontrado na saída" }
    return $m.Value
}

function Invoke-GoTest([string]$label, [string]$run) {
    Write-Host "`n=== $label ===" -ForegroundColor Cyan
    Push-Location (Join-Path $root 'core')
    try {
        go test ./... -run $run -v -count=1 -timeout 30m
        $ok = ($LASTEXITCODE -eq 0)
    } finally {
        Pop-Location
    }
    $script:results += [pscustomobject]@{ Etapa = $label; Resultado = $(if ($ok) { 'PASSOU' } else { 'FALHOU' }) }
}

Wait-Docker

if ($Down) {
    Remove-Env
    Write-Host 'Ambiente de teste apagado (containers, volumes e .env).'
    exit 0
}

# Sempre começa limpo: os testes convidam e-mails fixos e o de MFA exige banco novo.
Remove-Env
"DB_PASSWORD=$(New-DbPassword)`nPB_PORT=$Port`n" | Set-Content -NoNewline -Encoding ascii $envFile
$env:PB_PORT = "$Port"

Write-Host 'Subindo Passbolt CE 5.10 + MariaDB (pode levar 1 a 2 minutos)...'
Compose up -d --wait --wait-timeout 300
$base = "http://127.0.0.1:$Port"
Write-Host "Passbolt descartável em $base"
if ($NoTests) { exit 0 }

$script:results = @()
$env:PB_URL = $base
$env:PB_TOKENDB = Join-Path $e2e 'pb-token.cmd'
$env:PB_TOKENS = Join-Path $e2e 'pb-tokens.cmd'
$env:PB_MAILQ = Join-Path $e2e 'pb-mailq.cmd'
Remove-Item Env:PB_MFA, Env:PB_MFA_OFF -ErrorAction SilentlyContinue

# 1) Fases 1 a 3, dados fictícios da Fase 4 (TestE2EFase4Dados) e núcleo da Fase 4 sobre eles
#    (TestE2EFase4Nucleo, no mesmo processo, logo depois). Plugin de MFA ligado, MFA da organização desligado.
$env:PB_INVITE = Register-TestUser 'admin@example.com' 'Admin' 'Teste' 'admin'
$env:PB_INVITE_P3 = Register-TestUser 'admin3@example.com' 'Admin' 'Fase3' 'admin'
$env:PB_INVITE_SEED = Register-TestUser 'seed@example.com' 'Admin' 'Dados' 'admin'
$env:PB_SEED_N = "$SeedN"
Invoke-GoTest 'Fases 1 a 3 + dados e núcleo da Fase 4' 'E2E'

# 2) MFA TOTP (liga o TOTP na organização; por isso depois das outras).
$env:PB_MFA = '1'
$env:PB_INVITE = Register-TestUser 'admin-mfa@example.com' 'Admin' 'MFA' 'admin'
Invoke-GoTest 'MFA TOTP' '^TestE2EMFA$'
Remove-Item Env:PB_MFA

# 3) Plugin de MFA desligado (contrato 6.4): recria só o container do Passbolt.
ComposeMfaOff up -d --wait --wait-timeout 300
$env:PB_MFA_OFF = '1'
$env:PB_INVITE = Register-TestUser 'admin-off@example.com' 'Admin' 'SemMFA' 'admin'
Invoke-GoTest 'Plugin de MFA desligado' '^TestE2EMFAOff$'
Remove-Item Env:PB_MFA_OFF
Compose up -d --wait --wait-timeout 300

Remove-Item Env:PB_INVITE, Env:PB_INVITE_P3, Env:PB_INVITE_SEED, Env:PB_SEED_N -ErrorAction SilentlyContinue
Write-Host ''
$script:results | Format-Table -AutoSize
Write-Host "O Passbolt descartável continua em $base. Para apagar: pwsh scripts/e2e.ps1 -Down"
if ($script:results.Resultado -contains 'FALHOU') { exit 1 }
