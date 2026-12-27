# Passbolt descartável para ponta a ponta (F4-14)

Passbolt CE **5.10.0** (`passbolt/passbolt:5.10.0-2-ce`) + MariaDB 10.11 (versão do
`docker-compose-ce.yaml` oficial) no Docker, só em `127.0.0.1`. Serve para os testes
de ponta a ponta do núcleo (Fases 1 a 4) e para testar o app no aparelho.

**Nunca aponte os testes ou o app para o Passbolt da empresa.** Tudo aqui é fictício
(`@example.com`); chaves, passphrases e links de convite nascem na hora e não saem
da máquina.

## Uso

```powershell
pwsh scripts/e2e.ps1            # apaga o ambiente anterior, sobe limpo, roda tudo (≈ 3 a 5 min)
pwsh scripts/e2e.ps1 -SeedN 0   # idem, sem os 500 itens em massa
pwsh scripts/e2e.ps1 -NoTests   # só sobe limpo (sem admins nem testes)
pwsh scripts/e2e.ps1 -Down      # apaga containers, volumes e test/e2e/.env
```

O script inicia o Docker Desktop se precisar. Cada execução **começa do zero**
(`down -v`): os testes usam e-mails fixos e o de MFA exige banco novo. No fim, o
Passbolt continua no ar em `http://127.0.0.1:9480` com os dados fictícios.

O que o script faz:
1. Gera `test/e2e/.env` com a senha do banco (aleatória; ignorado pelo Git por `.env*`).
2. `docker compose up -d --wait` (espera os healthchecks do MariaDB e do Passbolt).
3. Cria admins de teste com `cake passbolt register_user ... -r admin` e guarda os
   links de ativação só em variáveis de ambiente (nunca impressos).
4. Roda `go test ./... -run E2E -v` em `core/` três vezes:

| Etapa | Testes | Variáveis |
|---|---|---|
| Fases 1 a 3 + dados e núcleo da Fase 4 | `TestE2E`, `TestE2EFase3`, `TestE2EFase4Dados`, `TestE2EFase4Nucleo` | `PB_URL`, `PB_INVITE`, `PB_INVITE_P3`, `PB_INVITE_SEED`, `PB_TOKENDB`, `PB_TOKENS`, `PB_MAILQ`, `PB_SEED_N` |
| MFA TOTP | `TestE2EMFA` | `PB_MFA=1`, `PB_INVITE` novo |
| Plugin de MFA desligado | `TestE2EMFAOff` | `PB_MFA_OFF=1`, `PB_INVITE` novo; container recriado com `compose.mfa-off.yml` |

Depois da terceira etapa o container volta à configuração normal (plugin ligado).

## HTTPS: caminho escolhido

O núcleo exige `https` com validação normal **exceto em loopback**:
`core/core.go` aceita `http` só quando o host é `localhost` ou IP de loopback
(`isLoopback`); qualquer outro `http` dá `INSECURE_URL` (o próprio `TestE2E` confere
com `http://pass.example.com`). Por isso o Passbolt de teste roda em
`http://127.0.0.1:9480` (`APP_FULL_BASE_URL`, `PASSBOLT_SSL_FORCE=false`) e **nada
foi afrouxado** no código de produção: sem CA de teste, sem `InsecureSkipVerify`.

No celular, `127.0.0.1` é o próprio aparelho: use `adb reverse tcp:9480 tcp:9480`
para o app falar com o Passbolt do computador pelo USB, mantendo o loopback.

## Utilitários de banco (só leitura)

Consultam o MariaDB do container; a senha fica no ambiente do container
(`MYSQL_PASSWORD`). Só aceitam e-mails `@example.com`.

| Arquivo | Variável | Imprime |
|---|---|---|
| `pb-token.cmd <email>` | `PB_TOKENDB` | link de ativação mais recente |
| `pb-tokens.cmd <email>` | `PB_TOKENS` | todos os links de ativação ativos, do mais antigo ao mais novo |
| `pb-mailq.cmd <email>` | `PB_MAILQ` | fila `email_queue`: `assunto<TAB>template`, um por linha |

Os e-mails não saem da máquina: o SMTP aponta para `127.0.0.1:1` e tudo fica em
`email_queue`.

## Dados fictícios da Fase 4 (`core/fase4_dados_e2e_test.go`)

- Liga os metadados cifrados do Passbolt 5 como a extensão faz no primeiro acesso:
  chave de metadados compartilhada (cópia para o admin e para o servidor), chaves
  pessoais desligadas, criação v5 e v4 permitidas, padrão v5.
- Contas: `seed@example.com` (admin) e `usuario@example.com` (user), grupo
  `Equipe Teste` com os dois.
- Pastas: `Teste PassGestor` > `Infra` > `Servidores`, e `Teste PassGestor` > `Massa`.
- Itens (segredos conhecidos pelo teste, em `seedItems`):
  - v5: `v5-default` (favorito, compartilhado com o grupo), `v5-default` expirado e
    compartilhado só com o usuário, `v5-default-with-totp` (SHA1/6/30, só do admin),
    `v5-totp-standalone` (SHA256/8/60, grupo), `v5-totp-standalone` com TOTP inválido,
    `v5-note`, `v5-custom-fields` (texto e senha);
  - v4: `password-string`, `password-and-description`, `password-description-totp`
    (SHA512/7/30), `totp`;
  - `PB_SEED_N` itens `v5-default` em `Massa` (500 pelo script).
- Sementes TOTP: as do Apêndice B do RFC 6238 (públicas), para comparar códigos.
- O 5.10 **recusa criar** `v5-password-string` ("It is not allowed to create
  v5-password-string resource types"): o tipo só existe para itens legados.

## Para o app no aparelho

Os admins criados pelo script têm a chave só na memória do teste. Para entrar pelo
app, crie um admin próprio e ative-o (com a extensão no navegador do computador, em
`http://127.0.0.1:9480`; **ainda não validado** se a extensão aceita http em loopback):

```powershell
docker compose -f test/e2e/compose.yml exec passbolt su -s /bin/bash -c "/usr/share/php/passbolt/bin/cake passbolt register_user -u voce@example.com -f Voce -l Teste -r admin" www-data
```

## Arquivos

- `compose.yml`: serviços, portas em `127.0.0.1`, volumes nomeados
  (`passgestor-e2e_db`, `_gpg`, `_jwt`), healthchecks.
- `compose.mfa-off.yml` + `mfa-off.php`: recria o Passbolt com o plugin de MFA desligado.
- `pb-db.ps1` e os `.cmd`: consultas ao banco.
- `.env`: gerado pelo script, **não versionar**.
