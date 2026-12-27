# Backlog do PassGestor

Quadro mantido pelo orquestrador. Histórias e critérios de aceite: agente **po**. Fonte: `docs/ESPECIFICACAO.md`.

**Legenda de status:** `A FAZER` · `FAZENDO` · `REVISÃO` (testes/segurança) · `PRONTO` (compila, testes passam, sem achado grave) · `BLOQUEADO`

**Estados comuns a toda ação (critério implícito em todas as histórias com rede):** carregando com botão desabilitado; sucesso; erro com a mensagem do servidor; servidor inacessível (VPN/timeout) com "Tentar novamente"; sessão expirada volta ao Login.

---

## Fase 1 · Prova (sequencial)
Aceite da fase: a lista de usuários no celular do usuário é igual à do Passbolt no computador. **Aceita em 27/12/2026.**

| # | História | Agente | Status |
|---|---|---|---|
| F1-01 | Ambiente: Go 1.26.12, gomobile, Android NDK, Gradle wrapper | orquestrador | PRONTO |
| F1-02 | Núcleo existente passa em `go test ./...` | dev-core | PRONTO |
| F1-03 | `gomobile bind` gera `.aar` do `core/` para Android | dev-core | PRONTO |
| F1-04 | Projeto Android (Compose, tema claro/escuro, manifesto seguro) carrega o `.aar` | dev-android | PRONTO |
| F1-05 | Tela de login: servidor, arquivo `.asc`, passphrase, conferência da impressão digital, MFA | dev-android | PRONTO |
| F1-06 | Tela de lista de usuários | dev-android | PRONTO |
| F1-07 | Testes de ViewModel com núcleo falso | testes | PRONTO |
| F1-08 | Revisão de segurança da Fase 1 | seguranca | PRONTO |

### F1-03 · gomobile bind
Como desenvolvedor, quero o núcleo Go empacotado em `.aar`, para provar que o go-passbolt roda no Android (maior risco do projeto).
1. `gomobile bind -target=android/arm64,android/amd64 -androidapi 26` gera `app/libs/core.aar` sem erro.
2. `golang.org/x/mobile` fica com versão fixada no `core/go.mod`; `go test ./...` continua passando.
3. As classes `Session` e `Core.newSession` aparecem no `.aar` (conferido pelo build do app).
4. O núcleo não é reescrito (seção 20).

### F1-05 · Login (prova)
Como admin, quero entrar com minha chave e passphrase, para ver os usuários do Passbolt no celular.
1. Campos: servidor (padrão vazio, aceita só `https://`), botão "Escolher arquivo da chave" (seletor de documentos, sem permissão de armazenamento), passphrase mascarada.
2. Na Fase 1 **nada é gravado no aparelho**: chave e passphrase ficam só na memória e somem ao fechar o app (persistência cifrada é a Fase 2).
3. Antes do login, o app mostra a impressão digital da chave do servidor e pede confirmação ("Confere com a do Passbolt?").
4. Erros com mensagem clara em pt-BR: `INSECURE_URL`, `BAD_KEY` (chave ou passphrase incorreta), `SERVER_MISMATCH`, `AUTH_REFUSED`, `NOT_ADMIN`, servidor inacessível/timeout (aviso de VPN).
5. `MFA_REQUIRED` abre a tela de código de 6 dígitos; `MFA_INVALID` mostra "código recusado" e permite tentar de novo.
6. Rede sempre fora da thread principal; botão desabilitado enquanto carrega.
7. Rodapé "Desenvolvido por Iago Oliveira · v<versão>".

### F1-06 · Lista de usuários (prova)
Como admin, quero ver a lista de usuários, para conferir que o app lê o mesmo que o computador.
1. Mostra nome, e-mail, papel, status (Ativo/Pendente/Suspenso, por texto e cor) e último acesso.
2. Busca por nome ou e-mail; filtros Todos, Pendentes, Suspensos, Admins com contagem.
3. Puxar para atualizar; estado de lista vazia; erro de rede com "Tentar novamente".
4. Sessão expirada (`NO_SESSION` ou 401) volta ao Login.
5. Total de usuários igual ao do Passbolt web.
6. Modo somente leitura ligado (nenhuma ação de escrita na tela).

### Fora da Fase 1
Biometria, Keystore, bloqueio automático, Painel, Detalhe, ações de escrita. `FLAG_SECURE` e `allowBackup=false` **entram já na Fase 1** porque são só configuração.

---

## Fase 2 · Leitura
| # | História | Agente | Status |
|---|---|---|---|
| F2-01 | Importação segura do `.asc`: cifrado com Keystore + biometria; lembrete de apagar o arquivo | dev-seguranca-app | A FAZER |
| F2-02 | Desbloqueio por biometria; 3 falhas pedem passphrase; MFA quando o servidor pedir | dev-seguranca-app + dev-android | A FAZER |
| F2-03 | Bloqueio automático ao sair e após inatividade (padrão 2 min); "Bloquear agora" | dev-seguranca-app | A FAZER |
| F2-04 | Navegação inferior: Painel, Usuários, Ações, Grupos, Atividade; Ajustes pelo avatar | dev-android | A FAZER |
| F2-05 | Painel: contadores, ações rápidas, pendências, atividade recente | dev-android | A FAZER |
| F2-06 | Detalhe do usuário com grupos (ações ocultas na própria conta) | dev-android | A FAZER |
| F2-07 | Grupos e membros (leitura) | dev-android | A FAZER |
| F2-08 | Ajustes: conta, servidor, aparência (Sistema/Claro/Escuro), versão, Sobre | dev-android | A FAZER |
| F2-09 | Logoff: sair e apagar chave, passphrase e cookies | dev-seguranca-app | A FAZER |
| F2-10 | Saúde do servidor `GET /healthcheck.json` **[validar]** | dev-core | A FAZER |

## Fase 3 · Usuários (somente leitura desligado; backup do Passbolt antes)
| # | História | Agente | Status |
|---|---|---|---|
| F3-01 | Convidar (e-mail, nome, sobrenome, papel; padrão user) | dev-android | A FAZER |
| F3-02 | Editar nome, sobrenome, papel (e-mail não muda; proteger último admin) | dev-android | A FAZER |
| F3-03 | Suspender com confirmação | dev-android | A FAZER |
| F3-04 | Reativar | dev-android | A FAZER |
| F3-05 | Registro local de atividade cifrado, exportação CSV | dev-seguranca-app + dev-android | A FAZER |
| F3-06 | Reenviar ativação `POST /users/recover.json` **[validar]** | dev-core | A FAZER |
| F3-07 | Redefinir MFA `DELETE /mfa/setup/{id}.json` **[validar]** | dev-core | A FAZER |

## Fase 4 · Exclusão e grupos (só dados de teste)
| # | História | Agente | Status |
|---|---|---|---|
| F4-01 | Excluir: dry-run, digitar e-mail, exclusão bloqueada com motivos | dev-android | A FAZER |
| F4-02 | Grupos: criar, renomear, excluir (`CreateGroup`, `UpdateGroup`, `DeleteGroup`) | dev-core | A FAZER |
| F4-03 | Membros: adicionar, remover, definir gerente (sempre um gerente) **[validar admin como gerente]** | dev-core + dev-android | A FAZER |
| F4-04 | Desligar colaborador (etapas com resultado) | dev-android | A FAZER |
| F4-05 | Ações em lote com relatório de falhas | dev-android | A FAZER |

## Fase 5 · Equipe
| # | História | Agente | Status |
|---|---|---|---|
| F5-01 | APK assinado (keystore fora do Git) | orquestrador | A FAZER |
| F5-02 | Guia de instalação para colegas | po | A FAZER |

## Fase 6 · Comunidade (seção 15)
Vários servidores, testar e-mail, papéis personalizados, políticas (leitura), RBAC, notificação de convites, textos em inglês, README, SECURITY.md, política de privacidade, CI, releases assinadas.

---

## Achados da revisão de segurança da Fase 1 (corrigir antes da Fase 2)
Ver `docs/security/REVISAO-FASE1.md`.
- [x] **M1** (dev-core): `Login` confere a impressão digital numa busca da chave e cifra o desafio com outra busca; usar a mesma chave nas duas.
- [x] **M2** (dev-android, testes ServerUrlPolicyTest): recusar no app URL que não seja `https://` (loopback só em `BuildConfig.DEBUG`).
- [x] **M3** (feito 27/12/2026): tirar a URL da empresa de `docs/ESPECIFICACAO.md` antes do primeiro commit.
- [x] B2 com `Session.close()` no núcleo e no gateway; B6 e B7 feitos.
- [x] B1, B5 feitos; B4 (autofill) a conferir no celular.
- [ ] B8 (checksum do gradle-wrapper.jar).
- [ ] Fase 2: validar host em URL https no app; `clear()` quando o retry for recusado; subtítulo usar o host preparado (observações do testes).

## Pendências de validação
- [x] Aceite da Fase 1 no celular: lista igual à do computador (validado pelo usuário em 27/12/2026).
- [ ] Versão do servidor real e se exige MFA para admin.
- [ ] Servidor real usa UTC (formato de `disabled`).
- [ ] Nome PassGestor livre (Play Store, GitHub, INPI).
