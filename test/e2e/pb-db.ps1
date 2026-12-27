# Consulta o banco do Passbolt DESCARTÁVEL (test/e2e/compose.yml). Só leitura.
#   pb-db.ps1 token  <email>  -> link de ativação mais recente (PB_TOKENDB)
#   pb-db.ps1 tokens <email>  -> todos os links de ativação ativos, do mais antigo ao mais novo
#   pb-db.ps1 mail   <email>  -> e-mails na fila (email_queue): "assunto<TAB>template", um por linha
# Só aceita e-mails @example.com. A senha do banco fica no container (MYSQL_PASSWORD).
param(
    [Parameter(Mandatory = $true, Position = 0)][ValidateSet('token', 'tokens', 'mail')][string]$Mode,
    [Parameter(Mandatory = $true, Position = 1)][string]$Email
)
$ErrorActionPreference = 'Stop'
if ($Email -notmatch '^[a-z0-9._+-]+@example\.com$') {
    [Console]::Error.WriteLine('e-mail de teste inválido (só @example.com)')
    exit 2
}
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    $env:PATH = 'C:\Program Files\Docker\Docker\resources\bin;' + $env:PATH
}
$compose = Join-Path $PSScriptRoot 'compose.yml'

function Invoke-Sql([string]$sql) {
    # SQL pela entrada padrão; a senha vem do ambiente do container.
    $out = $sql | docker compose -f $compose exec -T db sh -c 'MYSQL_PWD=$MYSQL_PASSWORD exec mariadb -upassbolt -N -B -r passbolt'
    if ($LASTEXITCODE -ne 0) { throw "mariadb saiu com $LASTEXITCODE" }
    return $out
}

$base = 'http://127.0.0.1:' + $(if ($env:PB_PORT) { $env:PB_PORT } else { '9480' })
switch ($Mode) {
    { $_ -in 'token', 'tokens' } {
        $limit = if ($Mode -eq 'token') { 'LIMIT 1' } else { '' }
        $order = if ($Mode -eq 'token') { 'DESC' } else { 'ASC' }
        $rows = Invoke-Sql "SELECT CONCAT(u.id, '/', t.token) FROM users u JOIN authentication_tokens t ON t.user_id = u.id WHERE u.username = '$Email' AND t.type = 'register' AND t.active = 1 ORDER BY t.created $order, t.id $limit;"
        if (-not $rows) { [Console]::Error.WriteLine('nenhum token de ativação'); exit 1 }
        foreach ($r in @($rows)) { Write-Output "$base/setup/start/$r" }
    }
    'mail' {
        Invoke-Sql "SELECT CONCAT(subject, CHAR(9), template) FROM email_queue WHERE email = '$Email' ORDER BY created, id;"
    }
}
