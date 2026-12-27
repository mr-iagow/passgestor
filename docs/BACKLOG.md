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
Entrega (seção 11): importação segura da chave, biometria, usuários e grupos. **Somente leitura continua ligado** (seção 8.9): `setReadOnly(true)` nunca é desligado e nenhuma tela chama ação de escrita. Contrato: `docs/CONTRATO.md` seção 5.

**Aceita pelo usuário em 27/12/2026** (commit `5070f5b`, branch `fase-2`). O usuário **dispensou o item 11 (uso real em 2 dias diferentes)**; os demais itens do roteiro foram aceitos.

### Aceite da fase (uso diário sem erro, no celular do usuário, com o servidor real)
Roteiro feito pelo usuário, só lendo dados; nenhum usuário ou grupo é alterado.
1. **Primeiro acesso:** desinstalar a versão da Fase 1, instalar a da Fase 2. Informar servidor, escolher o `.asc`, digitar a passphrase (conferir o olho), confirmar a impressão digital, digitar o MFA se pedido, tocar "Ativar biometria" e confirmar com a digital. Aparece o lembrete de apagar o arquivo; o Painel abre.
2. Apagar o `.asc` dos Downloads.
3. **Painel:** total, ativos, pendentes e suspensos iguais ao Passbolt no computador. Bloco "Servidor" mostra a saúde ou "Saúde indisponível" **[validar `GET /healthcheck.json` no servidor real]**.
4. **Usuários:** filtros e busca; tocar num usuário mostra grupos e último acesso iguais aos do computador. **Grupos:** totais de membros e gerentes e a lista de membros iguais aos do computador.
5. **Fechar e abrir:** remover o app dos recentes e abrir de novo: tela de Desbloqueio com nome e e-mail; só a digital (e o MFA, se o servidor pedir) leva ao Painel, **sem digitar servidor, arquivo nem passphrase**.
6. **Bloqueio:** apertar Home e voltar: pede a digital. Deixar o app aberto sem tocar por 2 minutos: bloqueia. Ajustes > "Bloquear agora": bloqueia. Em nenhum caso o "Voltar" mostra dados depois do bloqueio.
7. **Falhas de biometria:** cancelar a digital (continua no Desbloqueio, nada acontece); usar um dedo não cadastrado 3 vezes (pede a passphrase); "Usar passphrase" com a passphrase certa entra; com a errada mostra "Passphrase incorreta".
8. **Sem VPN:** desligar a VPN e desbloquear (ou puxar para atualizar): "Servidor inacessível" com "Tentar novamente"; ligar a VPN e tentar de novo funciona.
9. **Registro de chamadas:** Ajustes > "Registro de chamadas à API" mostra as chamadas dos passos anteriores (inclusive as do login e as que falharam sem VPN); "Só erros" mostra só as que falharam; nenhuma linha tem `?`, e-mail digitado, cookie ou token.
10. **Tema:** Ajustes > Aparência: Escuro, Claro e Sistema; fechar e abrir o app mantém a escolha. Percorrer todas as telas nos dois modos sem texto ilegível.
11. ~~**Uso real:** usar o app para consultas do dia a dia em pelo menos 2 dias diferentes sem travamento, fechamento inesperado ou dado diferente do computador.~~ **Dispensado pelo usuário em 27/12/2026.**
12. **Sair e apagar chave:** a confirmação avisa que o registro também será apagado; confirmar; o app vai para "Configurar este aparelho"; fechar e abrir continua em "Configurar este aparelho" (nada guardado).
13. Em nenhuma tela aparece botão de convidar, editar, suspender, reativar, excluir, criar grupo ou alterar membro.

Opcional (apaga a chave guardada): cadastrar uma digital nova no Android e abrir o app: aviso de biometria alterada e volta para "Configurar este aparelho".

| # | História | Agente | Status |
|---|---|---|---|
| F2-01 | Núcleo: `me()` e `healthCheck()` | dev-core | PRONTO (aceito 27/12/2026) |
| F2-02 | Cofre (`Vault`): chave e passphrase cifradas no Keystore, liberadas por biometria | dev-seguranca-app | PRONTO (aceito 27/12/2026) |
| F2-03 | Bloqueio automático (`AutoLock`): ao sair do app, após 2 min parado, "Bloquear agora" | dev-seguranca-app | PRONTO (aceito 27/12/2026) |
| F2-04 | Primeiro acesso com "Ativar biometria" e lembrete de apagar o `.asc` | dev-android | PRONTO (aceito 27/12/2026) |
| F2-05 | Desbloqueio: biometria, "Usar passphrase", impressão digital fixada, MFA, falhas | dev-android | PRONTO (aceito 27/12/2026) |
| F2-06 | Bloqueio e sessão expirada na interface (voltam ao Desbloqueio) | dev-android | PRONTO (aceito 27/12/2026) |
| F2-07 | Navegação: Painel, Usuários, Ações, Grupos, Atividade; Ajustes pelo avatar | dev-android | PRONTO (aceito 27/12/2026) |
| F2-08 | Painel: data, saudação, contadores, ações rápidas de leitura, servidor, precisa de atenção | dev-android | PRONTO (aceito 27/12/2026) |
| F2-09 | Central de ações (só leitura) | dev-android | PRONTO (aceito 27/12/2026) |
| F2-10 | Usuários: filtro Ativos, toque abre Detalhe | dev-android | PRONTO (aceito 27/12/2026) |
| F2-11 | Detalhe do usuário: dados, último acesso, grupos | dev-android | PRONTO (aceito 27/12/2026) |
| F2-12 | Grupos e membros (leitura) | dev-android | PRONTO (aceito 27/12/2026) |
| F2-13 | Saúde do servidor **[validar `GET /healthcheck.json`]** | dev-android | PRONTO (aceito 27/12/2026) |
| F2-14 | Atividade: estado vazio até a Fase 3 | dev-android | PRONTO (aceito 27/12/2026) |
| F2-15 | Ajustes (conta, servidor, segurança, aparência, registro, sobre) | dev-android | PRONTO (aceito 27/12/2026) |
| F2-16 | Sair e apagar chave (e o registro de chamadas, após aviso) | dev-android + dev-seguranca-app | PRONTO (aceito 27/12/2026) |
| F2-17 | Registro de chamadas à API com retenção de 90 dias (pedido do usuário, 27/12/2026) | dev-core (captura) + dev-seguranca-app (`CallLog`) + dev-android (tela) | PRONTO (aceito 27/12/2026) |
| F2-18 | Pendências da revisão da Fase 1 para o uso diário (TLS com as CAs do Android, autofill, host, `clear()`) | dev-core + dev-seguranca-app + dev-android | PRONTO (aceito 27/12/2026) |
| F2-19 | Testes da Fase 2 (JVM com núcleo e cofre falsos; roteiro no aparelho) | testes | PRONTO (aceito 27/12/2026) |
| F2-20 | Revisão de segurança da Fase 2 | seguranca | PRONTO |

### Critérios comuns da Fase 2 (C1 a C10)
Valem para todas as histórias de tela (F2-04 a F2-17), além do que cada uma diz.
- **C1 Carregando:** indicador visível; o botão ou gesto que dispara a chamada fica desabilitado até terminar; nenhuma chamada de rede na thread principal.
- **C2 Erro do servidor:** mensagem em pt-BR seguida do texto devolvido pelo servidor, com "Tentar novamente".
- **C3 Servidor inacessível** (timeout, DNS, conexão recusada, sem rota): "Servidor inacessível · Verifique a VPN da empresa e tente de novo." com "Tentar novamente".
- **C4 Certificado inválido:** mensagem própria; nunca há opção de ignorar.
- **C5 Sessão expirada** (`NO_SESSION`, 401 ou 403, exceto no `healthCheck`, ver F2-01): apaga os dados da memória e vai ao **Desbloqueio** com "Sessão expirada. Desbloqueie de novo." Sem conta guardada, vai para "Configurar este aparelho". Testável na JVM com gateway falso.
- **C6 Listas:** puxar para atualizar; estado vazio com texto explicativo.
- **C7 Tema:** conferida em claro e escuro; cores só por tokens do `ColorScheme` (seção 16); status com texto além da cor; contraste mínimo de 4,5:1; fundos lisos (os arcos decorativos do mockup **não** entram).
- **C8 Somente leitura:** nenhum botão de escrita na tela; nenhuma chamada de escrita ao núcleo.
- **C9 Segredos:** `FLAG_SECURE` ativo; chave, passphrase, código MFA e cookie nunca vão para log, `toString`, mensagem de erro ou disco fora do cofre.
- **C10 Textos:** pt-BR em `strings.xml`; "Simular..." do mockup não existe no app.

**Dados em memória:** usuários, grupos, saúde e `me()` ficam só na memória durante a sessão, compartilhados entre as abas (Painel e Usuários mostram os mesmos números da mesma carga) e apagados no bloqueio e no logoff (seção 18: o app não mantém cópia própria). Cada aba carrega ao abrir pela primeira vez na sessão e ao puxar para atualizar. A única coisa gravada além do cofre e das preferências é o registro de chamadas (F2-17), que não tem dados de usuários.

### Decisões de tela: o que fica oculto na Fase 2
Regra: **botões de escrita ficam ocultos, não desabilitados.** Nenhuma tela da Fase 2 depende deles para o layout (são linhas de lista ou botões soltos); botão desabilitado convida a tocar e não responde. O modo somente leitura é explicado em um só lugar, no rodapé da Central de ações (F2-09), e no estado vazio da Atividade (F2-14).

| Tela | Oculto na Fase 2 | Fica no lugar |
|---|---|---|
| Desbloqueio | "Trocar" servidor (vários servidores é Fase 8), indicador "online", "Simular sem conexão" | só o host do servidor |
| Usuários | "Selecionar vários", "+ Convidar" | busca e filtros sobem |
| Detalhe | Editar dados e papel, Gerenciar grupos, Reenviar ativação, Redefinir MFA, Ver atividade, toda a Zona de risco | seção "Grupos" somente leitura |
| Grupos | "Novo grupo" | lista |
| Grupo | "Alterar", "Adicionar membro", "Renomear grupo", "Excluir grupo" | lista de membros |
| Painel | ações rápidas Convidar e Suspender; "MFA não exigido"; idade do convite mais antigo | ações rápidas de leitura; "Atividade recente" com estado vazio |
| Central de ações | Convidar, Suspender ou reativar, Excluir, Desligar, Ações em lote, Criar grupo, Testar e-mail, Papéis, Políticas | atalhos de leitura e nota de somente leitura |
| Saúde do servidor | "Testar e-mail" (Fase 8) | "Verificar de novo" |
| Atividade | itens e "Exportar CSV" (F3-05) | estado vazio |
| Ajustes | escolha do tempo de bloqueio (fica fixo em 2 min) | linha informativa |

---

### F2-01 · Núcleo: `me()` e `healthCheck()`
Como admin, quero que o núcleo informe quem está logado e a saúde do servidor, para o app mostrar meu nome, esconder ações na minha conta e avisar problemas no servidor.
1. `me()` devolve JSON `User` no mesmo formato de `listUsers()` (`id`, `email`, `firstName`, `lastName`, `role`, `status`, `lastLogin`); sem login ou depois de `close()` dá `NO_SESSION`.
2. `healthCheck()` faz `GET /healthcheck.json` e devolve JSON `Health` do contrato (5.1): `application`, `database`, `gpg`, `ssl`, `smtp` com `ok | warn | fail | unknown`, `checkedAt` (UTC, RFC 3339, hora da consulta) e `details` opcional.
3. O mapeamento de cada item para os campos da resposta do servidor é feito lendo o `passbolt_api` (`c77ea0a`) e documentado em comentário no código; campo ausente ou desconhecido vira `unknown` **[validar no servidor real]**.
4. O núcleo copia **só** os campos do contrato: nada de caminhos, versões de bibliotecas, configuração SMTP, usuário ou senha de banco, chaves; `details` com no máximo 200 caracteres por item.
5. Servidor que responde 403 ou 404 no healthcheck devolve um erro **com código próprio** (o orquestrador define no contrato, por exemplo `HEALTH_UNAVAILABLE`), para o app mostrar "Saúde indisponível" **sem** tratar como sessão expirada (C5).
6. As duas chamadas funcionam com `setReadOnly(true)` e não chamam nenhuma rota de escrita.
7. Testes unitários com cliente falso: `me()` normal e sem sessão; healthcheck tudo ok, com warn, com fail, campo ausente, 403, 404, JSON malformado. Ponta a ponta no Passbolt local (Docker) com admin de teste. `go test ./...` passa e o `.aar` é regerado.

### F2-02 · Cofre (`Vault`)
Como admin, quero que minha chave e passphrase fiquem cifradas no celular e só abram com minha biometria, para não digitar tudo a cada uso sem deixar a chave exposta.
1. A chave privada é cifrada com chave AES-GCM do Android Keystore; a passphrase, com outra chave do Keystore que exige `BIOMETRIC_STRONG` a cada uso e `setInvalidatedByBiometricEnrollment(true)`; StrongBox quando o aparelho tiver.
2. Os arquivos cifrados ficam em `noBackupFilesDir`; `StoredAccount` (sem segredos) em preferências fora de backup; nada secreto em texto claro.
3. A impressão digital fixada do servidor não pode ser trocada por quem mexer nos arquivos do app sem ser detectado (por exemplo, guardada cifrada junto da chave ou com autenticação pelo Keystore). Se a verificação falhar, `unlock` devolve `Error` **[validar com orquestrador e seguranca: o contrato 5.3 põe `fingerprint` em `StoredAccount`]**.
4. `biometricStatus()` diferencia `AVAILABLE`, `NONE_ENROLLED` e `UNAVAILABLE` (sem sensor forte).
5. `save` mostra o `BiometricPrompt`; confirmado devolve `Ok`; cancelado, `Cancelled`; falha de Keystore, `Error`. Se não der `Ok`, nada fica gravado (nem parcial).
6. `unlock` mostra o `BiometricPrompt` com o botão negativo "Usar passphrase" (devolve `Cancelled`); na 3ª leitura não reconhecida, fecha o prompt e devolve `TooManyFailures`; bloqueio do sistema por tentativas, `LockedOut`; chave invalidada (biometria cadastrada ou removida), apaga o cofre e devolve `Invalidated`; sem conta, `NoAccount`.
7. `loadKey()` devolve só a chave, sem biometria.
8. `Secrets.toString()` não mostra conteúdo; `close()` zera a passphrase; `VaultResult.Error` não carrega detalhe.
9. `wipe()` apaga arquivos, preferências da conta e entradas do Keystore; depois dele `account()` é `null`; chamar duas vezes não dá erro.
10. Testável na JVM: `Secrets` (`toString`, `close`), validações puras. Só no aparelho: Keystore, prompt, 3 falhas, `LockedOut`, invalidação por digital nova, ausência no backup.

### F2-03 · Bloqueio automático (`AutoLock`)
Como admin, quero que o app se bloqueie quando eu saio dele ou o deixo parado, para ninguém ver ou usar a sessão se eu largar o celular.
1. `start(lifecycle do processo)`: `ON_STOP` do processo põe `locked = true`. Girar a tela ou trocar o tema não bloqueia.
2. Inatividade: com o app à frente, `locked = true` quando passam 120 000 ms desde o último `onUserInteraction()` ou `unlocked()`; o relógio é `elapsedRealtime` (mudar a hora do celular não adia o bloqueio).
3. `lockNow()` bloqueia na hora; `unlocked()` desbloqueia e zera a contagem.
4. `AutoLock` não decide o que fazer com o bloqueio; a interface aplica as regras de F2-06.
5. Testes na JVM com relógio falso e lifecycle de teste: 119 999 ms não bloqueia, 120 000 ms bloqueia; interação zera; `ON_STOP` bloqueia; `lockNow`; `unlocked` zera. No aparelho: tela apagada bloqueia.

### F2-04 · Primeiro acesso
Como admin, quero importar minha chave uma única vez e ativar a biometria, para nas próximas vezes entrar só com a digital (seções 6 e 18).
1. Sem conta guardada (`vault.account() == null`), o app abre "Configurar este aparelho" com o subtítulo "Sua chave fica cifrada somente neste celular.", os campos da Fase 1 (servidor só `https://`, "Escolher arquivo da chave", passphrase com olho para mostrar e ocultar), botão "Verificar e continuar", a nota "Depois de importar, apague o arquivo da chave dos downloads." e o rodapé de créditos.
2. Ir ao seletor de arquivos e voltar não perde o que foi digitado.
3. Segue o fluxo da Fase 1: confirmar a impressão digital (com "Confira com o administrador do Passbolt"), login, MFA se pedido, erros `INSECURE_URL`, `BAD_KEY`, `AUTH_REFUSED`, `NOT_ADMIN`, C3, C4.
4. Depois do login, o app chama `me()` e abre "Ativar biometria": "Use sua digital ou rosto para entrar nas próximas vezes, sem digitar a passphrase." com "Ativar biometria" e "Agora não".
5. "Ativar biometria" chama `vault.save` com servidor, impressão digital confirmada, nome do arquivo, nome e e-mail de `me()`. Com `Ok`: aviso "Chave guardada. Agora apague o arquivo <nome do arquivo> de onde ele veio (Downloads, por exemplo)." com "Entendi" → Painel. O app não apaga o arquivo.
6. `Cancelled`: continua na tela com "Biometria cancelada."; `Error`: "Não foi possível guardar a chave." Nos dois casos os dois botões continuam disponíveis.
7. `NONE_ENROLLED`: a tela mostra "Nenhuma digital ou rosto cadastrado no Android. Sem isso o app não guarda a chave e você vai precisar importar o arquivo de novo da próxima vez." e só "Continuar". `UNAVAILABLE`: mesma regra com "Este aparelho não tem biometria forte disponível."
8. "Agora não" e "Continuar" vão ao Painel sem gravar nada; o próximo bloqueio ou abertura leva a "Configurar este aparelho".
9. "Voltar" na tela "Ativar biometria" encerra a sessão e volta a "Configurar este aparelho" com só o servidor preenchido.
10. Chave e passphrase digitadas saem da memória depois do `save` ou da recusa.
11. Testável na JVM (gateway e cofre falsos): cada resultado de `save` e de `biometricStatus`, nada gravado sem `Ok`. Só no aparelho: o prompt real e o seletor de arquivos.

### F2-05 · Desbloqueio
Como admin, quero abrir o app com minha digital, para chegar ao Painel sem digitar servidor, arquivo e passphrase, com a mesma conferência de segurança do primeiro acesso.
1. Com conta guardada, o app abre o Desbloqueio: logo e nome PassGestor (logo próprio do app, não o do Passbolt), "Gestão de usuários para Passbolt", cartão com o host do servidor, iniciais, nome e e-mail da conta, "Entrar com biometria" (cor de destaque), "Usar passphrase" e o rodapé "Desenvolvido por Iago Oliveira · v<versão>".
2. Ao chegar na tela (abertura do app ou bloqueio) o prompt de biometria abre sozinho uma vez; depois de cancelar, só abre pelo botão.
3. `Ok` → `prepare` com o servidor guardado → compara a impressão digital **sem mostrar a tela de confirmação** → `login` com a guardada → MFA se pedido → `me()` → `updateProfile` se nome ou e-mail mudaram → Painel. Durante isso os botões ficam desabilitados.
4. **Impressão digital diferente:** tela "A chave do servidor mudou" com a guardada e a recebida (grupos de 4) e "Pode ser uma troca legítima no servidor ou um ataque. Confirme com o administrador do Passbolt antes de continuar." Botões só "Sair e apagar chave" (abre F2-16) e "Voltar" (Desbloqueio). Não existe opção de aceitar; `login` não é chamado (testável na JVM).
5. **"Usar passphrase"**, `TooManyFailures` ou `LockedOut`: campo de passphrase com olho e "Entrar" (desabilitado vazio). `TooManyFailures`/`LockedOut` mostram "Muitas tentativas de biometria. Digite a passphrase." A chave vem de `loadKey()`. `BAD_KEY`: "Passphrase incorreta.", campo limpo.
6. `Invalidated`: "A biometria do aparelho mudou. Por segurança, a chave guardada foi apagada. Importe a chave de novo." → "Configurar este aparelho". `NoAccount` → "Configurar este aparelho". `Error`: "Não foi possível abrir a chave guardada." com "Usar passphrase" e "Sair e apagar chave".
7. Conta guardada e `biometricStatus()` diferente de `AVAILABLE`: "Entrar com biometria" desabilitado com "Nenhuma biometria disponível no aparelho."; "Usar passphrase" funciona.
8. `AUTH_REFUSED`: "O servidor recusou a conta (suspensa, removida ou chave trocada)." com "Tentar novamente" e "Sair e apagar chave". `NOT_ADMIN`: "Esta conta não é mais administradora do Passbolt." com "Sair e apagar chave" e "Voltar".
9. C3: "Tentar novamente" volta ao Desbloqueio e pede a biometria de novo (os segredos não ficam na memória entre tentativas). C4 e C2 conforme os critérios comuns.
10. **MFA:** tela "Verificação em duas etapas", só dígitos, "Confirmar" habilitado com 6 dígitos. `MFA_INVALID`: "Código recusado.", campo limpo, nova tentativa com sessão nova sem pedir biometria de novo. "Voltar" descarta tudo e volta ao Desbloqueio.
11. **MFA e segundo plano:** sair do app para abrir o autenticador não perde a tela de MFA por até 2 minutos; depois disso os segredos são descartados e a volta é ao Desbloqueio **[validar com seguranca]**.
12. `Secrets.close()` e `gateway.clear()` são chamados no sucesso, no erro e no abandono; segredos não ficam guardados para "tentar novamente".
13. Os campos de passphrase não oferecem salvar no autofill (Samsung Pass, Google), conferido no aparelho (B4 da revisão).
14. Testável na JVM com gateway e cofre falsos: cada `VaultResult`, impressão digital diferente sem `login`, nova sessão no MFA, `close()` chamado em todos os caminhos. Só no aparelho: prompt automático, 3 falhas reais, `LockedOut`, autofill.

### F2-06 · Bloqueio e sessão expirada na interface
Como admin, quero que o bloqueio realmente encerre a sessão e esconda os dados, para que outra pessoa com meu celular não veja nada.
1. `MainActivity` estende `FragmentActivity`, repassa `onUserInteraction` ao `AutoLock` e o inicia com o lifecycle do processo.
2. Com sessão aberta, quando `locked` vira `true`: `gateway.logout()` em segundo plano (falha ignorada) seguido de `close`, apaga usuários, grupos, saúde e `me()` da memória, e vai ao Desbloqueio limpando a pilha. "Voltar" no Desbloqueio sai do app e nunca mostra dados.
3. Bloqueia com: Home, recentes, troca de app, tela apagada, 2 minutos sem tocar com o app aberto, "Bloquear agora" (Ajustes e Central de ações).
4. Sem conta guardada (biometria não ativada), o bloqueio leva a "Configurar este aparelho".
5. Antes do login ("Configurar este aparelho", seletor de arquivos, confirmação da impressão digital) o bloqueio não reinicia o fluxo; a tela de MFA segue F2-05 item 11.
6. Sessão expirada (C5) vai ao Desbloqueio, não a "Configurar este aparelho".
7. Depois de desbloquear, `AutoLock.unlocked()` é chamado e o app abre o Painel.
8. Testável na JVM com `AutoLock` e gateway falsos: `logout` chamado, dados apagados, destino correto com e sem conta. Só no aparelho: Home, tela apagada, 2 minutos parado (bloqueia entre 120 e 130 s).

### F2-07 · Navegação
Como admin, quero uma navegação inferior com as áreas principais, para achar rápido o que preciso (seção 14).
1. Barra inferior com Painel, Usuários, Ações, Grupos, Atividade (ícone e texto), item atual na cor de destaque.
2. Depois do login ou desbloqueio abre o Painel.
3. Barra superior com fundo azul-marinho do tema e linha de destaque: título da tela, subtítulo com o host do servidor e avatar com as iniciais de `me()` (sem `me()`, as de `StoredAccount`; sem nome, a primeira letra do e-mail). Tocar no avatar abre Ajustes.
4. Telas internas (Detalhe, Grupo, Saúde, Ajustes, Sobre, Registro de chamadas) têm seta de voltar e mantêm a barra inferior. Desbloqueio, Configurar, MFA, Ativar biometria, Alerta de impressão digital e Sair não têm barra inferior.
5. "Voltar": tela interna → anterior; raiz de outra aba → Painel; Painel → sai do app (e o app bloqueia).
6. Tocar de novo na aba atual volta à raiz dela.
7. Trocar de aba mantém busca, filtro e rolagem durante a sessão; o bloqueio limpa tudo.
8. Valem C7, C9, C10.

### F2-08 · Painel
Como admin, quero um resumo ao abrir o app, para ver números, pendências e a saúde do servidor de relance.
1. Topo: data por extenso em pt-BR ("Domingo, 27 de dezembro") e "Olá, <primeiro nome de `me()`>".
2. Contadores Usuários, Ativos, Pendentes, Suspensos calculados de `listUsers()` pelo `status`; tocar num contador abre Usuários com o filtro correspondente (Usuários → Todos). Os números batem com os da aba Usuários.
3. "Ações rápidas" (4 blocos, só leitura): Pendentes (Usuários filtrado), Suspensos (Usuários filtrado), Grupos (aba Grupos), Todas (aba Ações).
4. "Servidor": resultado de `healthCheck()`. Algum `fail` → "Falha em <itens>" com selo "Falha"; senão algum `warn` → "Requer atenção: <itens>" com selo "Atenção"; senão algum `ok` → "Tudo operando" com selo "Saudável"; tudo `unknown` → "Sem informação". Segunda linha "Verificado às HH:MM" (de `checkedAt`, hora local). Tocar abre Saúde do servidor.
5. Healthcheck com erro de código próprio (F2-01 item 5) ou erro genérico: "Saúde indisponível" e "O servidor não liberou a verificação."; não derruba os contadores nem é sessão expirada.
6. "Precisa de atenção", só com dados que o app já tem: (a) com pendentes > 0, "N convite(s) sem ativação" com selo "Revisar" → Usuários filtro Pendentes; (b) com `warn` ou `fail` na saúde, "Servidor: <itens>" com selo "Ver" → Saúde. Sem itens: "Nada precisa de atenção."
7. Não entram: idade do convite mais antigo (o `User` não tem data de criação, só `lastLogin`) e "MFA não exigido" (exige ler políticas, Fase 8).
8. "Atividade recente": "Nenhuma ação feita neste aparelho ainda." (o registro de ações é F3-05; o registro de chamadas à API, F2-17, não aparece aqui).
9. Puxar para atualizar recarrega usuários e saúde. Falha em `listUsers` segue C2/C3/C5.
10. Testável na JVM: contadores, regra do selo do servidor, itens de atenção, plural ("1 convite", "2 convites").

### F2-09 · Central de ações (só leitura)
Como admin, quero uma lista de atalhos, para chegar a qualquer consulta em um toque.
1. Grupos da seção 14, só com itens de leitura:
   - **Usuários:** "Buscar usuários" (aba Usuários), "Convites pendentes" (filtro Pendentes), "Suspensos" (filtro Suspensos), "Administradores" (filtro Admins).
   - **Grupos:** "Grupos e membros" (aba Grupos).
   - **Auditoria e segurança:** "Saúde do servidor", "Atividade neste aparelho" (aba Atividade), "Registro de chamadas à API" (F2-17), "Bloquear agora".
2. Rodapé: "Modo somente leitura. Convidar, editar, suspender e reativar chegam na Fase 3."
3. Nenhum item da tabela "Decisões de tela" aparece.
4. Valem C7, C8, C10.

### F2-10 · Usuários
Como admin, quero buscar e filtrar usuários e abrir o detalhe, para consultar qualquer conta.
1. Mantém tudo de F1-06 (nome, e-mail, papel, status por texto e cor, último acesso, busca, puxar para atualizar, vazio).
2. Filtros: Todos, Ativos, Pendentes, Suspensos, Admins, cada um com contagem (seção 7.3).
3. Busca por nome ou e-mail, sem diferenciar maiúsculas nem acentos; placeholder "Nome ou e-mail".
4. A própria conta (mesmo `id` de `me()`) mostra a marca "Você".
5. Tocar em qualquer usuário (inclusive suspenso) abre o Detalhe; não existe tela de Reativar nesta fase.
6. Sem "Selecionar vários" e "+ Convidar".
7. Pode abrir com filtro vindo do Painel ou da Central de ações.
8. Valem C1 a C10. Testável na JVM: filtros, contagens, busca com acento, marca "Você".

### F2-11 · Detalhe do usuário
Como admin, quero ver os dados e os grupos de um usuário, para responder rápido quem é e a que tem acesso.
1. Cabeçalho: iniciais, nome, e-mail, status (texto e cor), papel e "último acesso dd/MM HH:mm" (hora local) ou "nunca entrou".
2. Os dados vêm do usuário já carregado na lista; não há chamada só para o detalhe.
3. Seção "Grupos": grupos de `listGroups()` em que o `id` do usuário aparece em `members`, em ordem alfabética, cada um com "Gerente" ou "Membro"; tocar abre o Grupo (F2-12). Sem grupos: "Não participa de nenhum grupo."
4. Falha ao carregar grupos não esconde os dados do usuário: a seção mostra o erro (C2/C3) com "Tentar novamente"; C5 vale normalmente.
5. Na própria conta, aparece "Esta é a sua conta." Nenhuma ação aparece em nenhuma conta nesta fase (ver "Decisões de tela").
6. Valem C1 a C10. Testável na JVM: derivação dos grupos e do papel em cada um, ordem, vazio.

### F2-12 · Grupos e membros (leitura)
Como admin, quero ver os grupos e quem participa de cada um, para conferir acessos sem abrir o computador.
1. Lista de `listGroups()` em ordem alfabética: nome e "N membro(s) · M gerente(s)".
2. Tocar abre o Grupo: título "Grupo <nome>", membros com iniciais, nome e "Gerente" ou "Membro"; gerentes primeiro, depois por nome.
3. Membro cujo `userId` não está em `listUsers()`: "Usuário não encontrado" com os 8 primeiros caracteres do id.
4. Tocar num membro abre o Detalhe do usuário.
5. Grupo sem membros: "Grupo sem membros."; nenhum grupo: "Nenhum grupo cadastrado."
6. Sem "Novo grupo", "Alterar", "Adicionar membro", "Renomear grupo" e "Excluir grupo".
7. Totais iguais aos do Passbolt no computador (o núcleo usa `contain[groups_users]`, seção 20).
8. Valem C1 a C10. Testável na JVM: contagens, plural, ordem, membro não encontrado.

### F2-13 · Saúde do servidor
Como admin, quero ver o estado de cada parte do servidor, para saber se um problema é do Passbolt ou da rede.
1. Itens: Aplicação, Banco de dados, Chave GPG do servidor, Certificado SSL, Envio de e-mail. Selo por texto e cor: `ok` "OK", `warn` "Atenção", `fail` "Falha", `unknown` "Não informado".
2. Linha secundária: texto fixo em pt-BR por estado ("Sem problemas", "Requer atenção", "Com falha", "Sem informação do servidor") e, se houver, o `details` do servidor como veio.
3. "Verificado às HH:MM" e botão "Verificar de novo" (C1).
4. Erro com código próprio do healthcheck: "Saúde indisponível. O servidor não liberou esta verificação para a sua conta ou versão." Não é sessão expirada.
5. Sem "Testar e-mail" (Fase 8).
6. Valem C1 a C4, C7 a C10. **[validar `GET /healthcheck.json` no servidor real]**; se der indisponível, a tela fica assim e a fase não é reprovada por isso.

### F2-14 · Atividade
Como admin, quero saber o que a aba Atividade vai mostrar, para não achar que está quebrada.
1. Estado vazio: "Nada registrado ainda." e "O registro das ações feitas neste aparelho começa quando convidar, editar e suspender forem liberados. Ele fica só neste celular, cifrado."
2. Sem "Exportar CSV" e sem lista (F3-05). As chamadas técnicas à API ficam em Ajustes > "Registro de chamadas à API" (F2-17), não nesta aba.
3. Valem C7, C10.

### F2-15 · Ajustes e Sobre
Como admin, quero ver minha conta, o servidor e as opções de segurança e aparência, para conferir onde estou conectado e controlar o app.
1. **Conta:** nome e "e-mail · papel" de `me()`.
2. **Servidor:** host e "Impressão digital" fixada, em grupos de 4 (a mesma confirmada no primeiro acesso).
3. **Segurança:** "Bloqueio automático · Após 2 minutos" (informativa, sem toque); "Bloquear agora" bloqueia na hora (F2-06).
4. **Aplicativo** (a mesma seção tem, nesta ordem, Aparência, Registro de chamadas à API e Sobre o aplicativo):
   - **Aparência:** mostra a escolha atual; tocar abre Sistema, Claro, Escuro. A troca vale na hora em todas as telas e é lembrada ao fechar e abrir (preferência sem backup, não secreta). Padrão: Sistema.
   - **Registro de chamadas à API:** subtítulo "Últimos 90 dias"; tocar abre a tela de F2-17.
   - **Sobre o aplicativo:** abre Sobre: logo próprio, "PassGestor", "Gestão de usuários para Passbolt", "Versão <versionName>", "Desenvolvido por Iago Oliveira", "Projeto independente, sem vínculo com a Passbolt." Sem o logo do Passbolt (seção 15). Sem "Projeto de código aberto" até a publicação ser autorizada **[validar]**.
5. **Sair e apagar chave**, em vermelho, abre F2-16.
6. Valem C7, C9, C10. Testável na JVM: grupos de 4, preferência de tema lida e gravada.

### F2-16 · Sair e apagar chave
Como admin, quero sair e apagar tudo deste aparelho, para entregar ou perder o celular sem deixar acesso (seção 9).
1. Tela "Sair deste aparelho?" com "A sessão termina e a chave é apagada. O registro de chamadas à API deste aparelho também será apagado. Para voltar, importe a chave de novo." e os botões "Sair e apagar" (vermelho) e "Cancelar".
2. "Sair e apagar": `gateway.logout()` (até alguns segundos; falha de rede não impede), `close`, `vault.wipe()`, `callLog.clear()`, limpeza da memória, e vai para "Configurar este aparelho" com a pilha limpa.
3. Depois disso, fechar e abrir o app vai para "Configurar este aparelho"; `vault.account()` é `null`; não há arquivo cifrado, preferência da conta, entrada no Keystore nem registro de chamadas (a lista do registro fica vazia).
4. A preferência de aparência fica (não é dado da conta) **[validar]**.
5. Sem VPN, o apagamento local acontece do mesmo jeito; a sessão expira sozinha no servidor.
6. "Cancelar" volta a Ajustes sem mudar nada.
7. Valem C1, C7, C9, C10. Testável na JVM: ordem `logout` → `close` → `wipe` e `clear` do registro, os dois chamados mesmo com falha de rede. Só no aparelho: entradas do Keystore removidas.

### F2-17 · Registro de chamadas à API
Como admin, quero ver todas as chamadas que o app faz ao servidor nos últimos 90 dias, para saber o que o app acessa e investigar falhas (contrato 5.5).

**Captura no núcleo (dev-core)**
1. Toda requisição HTTP do núcleo, de qualquer `Session` (inclusive a de sonda do `prepare`), passa pelo `RoundTripper` de registro e gera uma entrada `CallEntry` (`at`, `method`, `path`, `status`, `durationMs`, `outcome`).
2. As chamadas do login aparecem: busca da chave do servidor, verificação, login, MFA e logout, além de usuários, grupos, `me` e healthcheck.
3. `path` é só o caminho da URL: **nunca** query string, fragmento, host, corpo, cabeçalhos, cookies, token ou código MFA. IDs de usuário e grupo no caminho são permitidos.
4. `outcome`: `ok` (2xx e 3xx), `http_error` (4xx/5xx), `timeout`, `tls_error`, `network_error` (resto sem resposta); `status` 0 quando não houve resposta.
5. Buffer de no máximo 1000 entradas; cheio, descarta as mais antigas. `DrainCalls()` devolve e esvazia.
6. Testes unitários (Go): requisição com query string, cookie e corpo grava só o `path`; cada `outcome` (servidor de teste devolvendo 200, 404, 500, conexão fechada, timeout, certificado inválido); buffer com mais de 1000; `DrainCalls` esvazia.

**Armazenamento (dev-seguranca-app)**
7. `CallLog` grava cifrado com chave do Keystore sem autenticação, em `noBackupFilesDir`, com gravação atômica (arquivo nunca fica pela metade se o app morrer no meio).
8. `append` ignora entradas inválidas sem perder as válidas do mesmo lote; `list` devolve as mais recentes primeiro e já sem as vencidas.
9. Retenção: entradas com mais de 90 dias somem sozinhas (`purgeExpired` ao abrir o app e a cada `append`), sem ação do usuário.
10. `clear()` apaga tudo; chamar duas vezes não dá erro.
11. Testável na JVM (com relógio falso e cifra substituível): ordem, entrada inválida, 90 dias exatos fica e 90 dias + 1 ms some, `clear`. Só no aparelho: cifra com Keystore, arquivo fora do backup, conteúdo ilegível ao abrir o arquivo direto.

**Integração e tela (dev-android)**
12. O gateway chama `Core.drainCalls()` depois de cada operação, inclusive em erro e no login, e entrega ao `CallLog.append` fora da thread principal; falha ao gravar o registro nunca derruba a operação nem mostra erro ao usuário.
13. Tela "Registro de chamadas à API" (Ajustes > Aplicativo): lista com a mais recente primeiro; cada linha mostra data e hora local (dd/MM HH:mm:ss), método, caminho, status (ou "—" quando 0), duração ("182 ms", "1,2 s") e resultado por texto e cor: `ok` "OK", `http_error` "Erro HTTP", `timeout` "Tempo esgotado", `tls_error` "Certificado inválido", `network_error` "Sem conexão".
14. Filtro "Só erros" (tudo que não é `ok`), com a contagem de cada opção.
15. Puxar para atualizar relê o registro. Estado vazio: "Nenhuma chamada registrada nos últimos 90 dias." (com "Só erros" ligado: "Nenhum erro nos últimos 90 dias.").
16. "Apagar registro" abre a confirmação "Apagar as N entradas do registro? Não dá para desfazer." com "Apagar" e "Cancelar"; depois de apagar, a lista fica vazia. O botão fica desabilitado com a lista vazia.
17. Texto fixo no topo: "Chamadas feitas por este aparelho ao servidor. Guardadas cifradas por 90 dias. Não inclui dados enviados nem recebidos."
18. A tela só lê o registro local: não faz chamada ao servidor e funciona sem VPN.
19. Logoff apaga o registro depois do aviso (F2-16).
20. Valem C6, C7, C9, C10. Testável na JVM: formatação de data, duração e resultado, filtro, contagens, estado vazio, confirmação com N. Só no aparelho: chamadas reais do login e do uso aparecem, e as de VPN desligada aparecem como "Sem conexão" ou "Tempo esgotado".

### F2-18 · Pendências da revisão da Fase 1 para o uso diário
Como admin, quero que as observações da revisão da Fase 1 estejam resolvidas, para usar o app todos os dias com a mesma segurança do Android (`docs/security/REVISAO-FASE1.md`).
1. **B3:** o núcleo confia nas mesmas autoridades certificadoras que o Android (CAs atualizadas e desativadas pelo usuário respeitadas), sem nenhum caminho que ignore a validação. Funciona com o certificado do servidor real. O formato da API é definido pelo orquestrador no contrato.
2. **B4:** coberto por F2-05 item 13.
3. Validar que a URL `https://` tem host antes de `prepare`.
4. `clear()` quando a nova tentativa for recusada.
5. Subtítulo usa o host preparado (o que foi usado no login).
6. Testes na JVM para 3 a 5; B3 conferido no aparelho contra o servidor real.

### F2-19 · Testes da Fase 2
Como desenvolvedor, quero testes automáticos dos critérios, para a fase ser aceita sem regressão.
1. JVM com gateway, cofre, `AutoLock` e `CallLog` falsos: os itens "testável na JVM" de F2-02 a F2-18 e C5.
2. Os testes da Fase 1 continuam passando.
3. Um roteiro de aparelho (passo a passo para o usuário) com os itens "só no aparelho", alinhado ao "Aceite da fase".
4. Nenhum teste usa chave, passphrase ou servidor real.

### F2-20 · Revisão de segurança da Fase 2
Como responsável pelo app, quero a revisão da seção 8 antes de entregar, para não guardar a chave de forma insegura.
1. Revisão de `security/`, fluxos de desbloqueio, bloqueio, logoff, `healthCheck` (sem vazamento de dados do servidor), registro de chamadas (nada além do contrato 5.5 gravado), dependências novas (`androidx.biometric`, `lifecycle-process`) e logs, em `docs/security/`.
2. Achado grave bloqueia a entrega.

### Fora da Fase 2 (destino)
- Convidar, editar, suspender, reativar, reenviar ativação, redefinir MFA, registro de ações (Atividade) e exportação CSV: Fase 3 (já listados).
- Excluir, criar/renomear/excluir grupo, alterar membros, desligar colaborador, ações em lote: Fase 6 (já listados).
- Vários servidores ("Trocar"), testar e-mail, papéis, políticas e alerta "MFA não exigido": Fase 8.
- Idade do convite pendente no Painel: precisa de data de criação no `User`, que o contrato não tem. Fica sem fase até o orquestrador decidir se entra no contrato.
- Busca de usuário por nome de grupo (placeholder do mockup): sem fase; a Fase 2 busca por nome e e-mail.

## Fase 3 · Usuários (somente leitura desligado; backup do Passbolt antes)
**Aceita pelo usuário em 27/12/2026** (roteiro completo no celular, com usuário de teste; backup dispensado por ele).
Entrega (seção 11): convidar, editar, suspender, reativar, mais os extras da seção 15 marcados para a Fase 3 (reenviar ativação e redefinir MFA), o registro local de atividade e o filtro avançado de Usuários (pedido do usuário, 27/12/2026). Ordem (seção 17): MVP (F3-08, F3-09, F3-01 a F3-04) antes de F3-05 a F3-07; F3-12 por último. "Desligar colaborador", excluir, grupos e lote continuam na Fase 6.

### Aceite da fase (ciclo completo em usuário de teste, no celular do usuário, com o servidor real)
**Pré-requisitos (o usuário confirma antes de instalar):** (a) backup recente do Passbolt feito e conferido (seção 12) — **dispensado pelo usuário em 27/12/2026** para este aceite, que só mexe no usuário de teste; (b) um e-mail de teste que o **próprio usuário cria e indica**, com caixa de entrada que ele consegue abrir; (c) em nenhum passo o app é usado em usuário real. Os agentes não recebem esse e-mail nem acessam o servidor real (seção 18).

1. **Instalar** a versão da Fase 3 por cima da Fase 2 (sem desinstalar): o Desbloqueio continua com a conta guardada; entra só com a digital.
2. **Somente leitura por padrão:** Painel, Usuários, Detalhe e Central de ações iguais à Fase 2 (sem "+ Convidar", sem ações no Detalhe). Ajustes mostra "Permitir alterações" desligado.
3. **Ligar alterações:** Ajustes > "Permitir alterações": pede a digital; cancelar deixa desligado; confirmar liga. Aparecem "+ Convidar" em Usuários, as ações no Detalhe e os itens de escrita na Central de ações.
4. **Convidar** o e-mail de teste com nome, sobrenome e papel "user": "Convite enviado"; o usuário aparece como Pendente na lista e no Painel (+1 pendente). O e-mail de ativação chega na caixa de teste. Não ativar ainda.
5. **E-mail repetido:** tentar convidar o mesmo e-mail de novo: o app avisa que já existe e não envia.
6. **Reenviar ativação** no usuário de teste (Pendente): "E-mail de ativação reenviado"; um segundo e-mail chega na caixa de teste **[validar rota no servidor de teste: conferido pelo usuário]**.
7. **Editar** o usuário de teste: trocar nome e sobrenome: Detalhe e lista mostram o novo nome; o e-mail aparece sem poder ser editado.
8. **Ativar** o usuário de teste pelo navegador do computador (com a extensão), como qualquer usuário. Puxar para atualizar: vira Ativo.
9. **Papel:** editar o papel para "admin" (confirmação aparece) e voltar para "user" (confirmação aparece): o Passbolt no computador mostra o mesmo papel a cada passo.
10. **Redefinir MFA** no usuário de teste (Ativo): pede confirmação; "MFA redefinido". Se o usuário de teste tinha MFA, no próximo acesso dele pelo computador o Passbolt pede para configurar de novo; se não tinha, o app mostra a mensagem do servidor **[validar rota e resposta no servidor de teste: conferido pelo usuário]**.
11. **Suspender** o usuário de teste: pede confirmação; cancelar não muda nada; confirmar mostra "Acesso de <nome do usuário de teste> suspenso." e volta a Usuários com o status Suspenso. No computador, o usuário de teste não consegue entrar.
12. **Reativar** o usuário de teste: "Acesso reativado"; volta a Ativo; no computador ele entra de novo com a mesma chave.
13. **Travas:** abrir o próprio Detalhe (marca "Você"): nenhuma ação aparece, só "Esta é a sua conta." Conferir no computador que nada da própria conta mudou. (A trava do último admin não é alcançável no servidor real, ver F3-09 item 6; é conferida nos testes automáticos e no Passbolt local.)
14. **Bloqueio volta ao somente leitura:** apertar Home e voltar: depois da digital, "Permitir alterações" está desligado e as ações sumiram.
15. **Sem resposta no meio da ação:** com alterações ligadas, abrir a tela de suspender do usuário de teste, desligar a VPN, tocar "Suspender": "Sem resposta do servidor..." (item C12); religar a VPN; a lista atualizada mostra o estado real; nada foi feito duas vezes.
16. **Atividade:** a aba Atividade lista os passos 4 a 12, mais recente primeiro, com quem fez, quando e o resultado; o passo 15 aparece como "Sem resposta". O Painel mostra as 3 últimas em "Atividade recente". Nenhuma linha tem chave, passphrase, código MFA, cookie ou token.
17. **Exportar CSV:** Atividade > "Exportar CSV": aviso de privacidade; "Continuar" abre o seletor do sistema; salvar em uma pasta escolhida pelo usuário; abrir no computador ou no celular: mesmas linhas da tela, acentos corretos. Apagar o arquivo depois.
18. **Filtro avançado (F3-12):** Usuários > "Filtros": combinar Status "Ativo" + Grupo (um grupo real conhecido) + "Sem acesso há mais de 90 dias"; o resultado bate com o que o usuário confere no computador; os chips aparecem, o "x" tira cada um, "Limpar tudo" volta à lista completa. Funciona com "Permitir alterações" desligado.
19. **Tema:** as telas novas (Convidar, Editar, confirmações, Atividade, Filtros) conferidas em Claro e Escuro.
20. **Sair e apagar chave:** o aviso agora cita o registro de chamadas **e a atividade**; depois de sair, nada fica.
21. **Limpeza:** o usuário decide o destino do usuário de teste (manter suspenso para a Fase 6, que vai testar a exclusão).

| # | História | Agente | Status |
|---|---|---|---|
| F3-01 | Convidar (e-mail, nome, sobrenome, papel; padrão user) | dev-android A | PRONTO |
| F3-02 | Editar nome, sobrenome, papel (e-mail não muda; proteger último admin) | dev-android A | PRONTO |
| F3-03 | Suspender com confirmação | dev-android A | PRONTO |
| F3-04 | Reativar | dev-android A | PRONTO |
| F3-05 | Registro local de atividade cifrado, exportação CSV | dev-seguranca-app (`ActivityLog`, CSV) + dev-android B (tela, Painel, logoff) + dev-android A (gravar após cada ação) | PRONTO |
| F3-06 | Reenviar ativação `POST /users/recover.json` **[validar]** | dev-core + dev-android A | PRONTO |
| F3-07 | Redefinir MFA `DELETE /mfa/setup/{id}.json` **[validar]** | dev-core + dev-android A | PRONTO |
| F3-08 | "Permitir alterações": sair do somente leitura com biometria; volta a ele no bloqueio | dev-seguranca-app (confirmação biométrica) + dev-android B (Ajustes, Central) + dev-android A (gateway) | PRONTO |
| F3-09 | Núcleo e gateway de escrita: travas, códigos de erro, sem repetição automática | dev-core + dev-android A | PRONTO |
| F3-10 | Testes da Fase 3 (JVM, Go, roteiro no aparelho) | testes | PRONTO |
| F3-11 | Revisão de segurança da Fase 3 | seguranca | PRONTO |
| F3-12 | Filtro avançado em Usuários (popup): status, papel, grupo, último acesso (pedido do usuário, 27/12/2026) | dev-android A + testes | PRONTO |
| F3-13 | Menu "⋮" por usuário na lista, com as ações do status (pedido do usuário, 27/12/2026) | dev-android A + testes | PRONTO |

### Divisão de arquivos (proposta ao orquestrador; ninguém edita arquivo de outro)
| Arquivos | Dono |
|---|---|
| `core/**` (funções novas em arquivo próprio, por exemplo `core/phase3.go`, e testes) | dev-core |
| `security/**` (`ActivityLog`, exportação CSV, confirmação biométrica no `Vault`), `res/values/strings_security.xml` | dev-seguranca-app |
| **A (ações):** `data/GoPassboltGateway.kt`, `ui/users/**` (Usuários, Detalhe, Convidar, Editar, confirmações, filtro avançado), `res/values/strings_users.xml` (novo) | dev-android A |
| **B (modo e atividade):** `ui/main/**` (Ajustes, Central de ações, Atividade, Painel, `MainShell`/navegação, estado do modo de alterações), `res/values/strings_main.xml` | dev-android B |
| `data/PassboltGateway.kt`, `data/*.kt` de modelo, `data/CoreError.kt`, `docs/CONTRATO.md` | orquestrador |
| `app/src/test/**`, `app/src/androidTest/**` | testes |

- A não edita `strings_main.xml` (só referencia o que já existe); strings novas de A vão em `strings_users.xml`.
- B cria as rotas novas na navegação (`ui/main`) chamando os composables de A (Convidar, Editar); A expõe as telas, B só as chama.
- O estado "alterações permitidas" vive em B (`ui/main`); A só lê. O `ActivityLog` é criado em B (`MainDeps`) e A recebe por parâmetro para gravar.
- Se houver um só dev-android, a divisão vale como ordem de trabalho (A primeiro).

### Critérios comuns da Fase 3
Valem C1 a C7, C9 e C10 da Fase 2. **C8 muda** (ver C11). Novos:
- **C11 Modo de alterações:** com "Permitir alterações" desligado, a tela é a da Fase 2 (botões de escrita **ocultos**, não desabilitados) e nenhuma chamada de escrita chega ao núcleo. Ligado, as ações aparecem conforme a tabela "O que aparece na Fase 3". Se mesmo assim o núcleo devolver `READ_ONLY`: "Modo somente leitura ligado. Ative em Ajustes > Permitir alterações."
- **C12 Ação de escrita:** durante a chamada o botão mostra carregando, campos e botões da tela ficam desabilitados e "Voltar" é ignorado até a resposta (o núcleo tem timeout de 30 s). Uma ação por vez. **Nenhuma ação de escrita é repetida automaticamente**; não há "Tentar novamente" automático: o usuário toca o botão de novo.
  - Sucesso: mensagem curta (snackbar) com o resultado e a lista de usuários recarregada (`listUsers`); Painel, Usuários e Detalhe mostram os mesmos números da carga nova.
  - Erro do servidor (C2): mensagem em pt-BR + texto do servidor, na própria tela, com o que foi digitado preservado.
  - Servidor inacessível ou timeout durante a escrita: "Sem resposta do servidor. A alteração pode ou não ter sido feita. Confira na lista." O app tenta recarregar a lista uma vez; se a recarga também falhar, vale C3.
- **C13 Sessão expirada no meio da ação** (C5): vai ao Desbloqueio com "Sessão expirada. Desbloqueie de novo."; o formulário é descartado; o registro de atividade grava a tentativa como "Falha · sessão expirada"; depois do desbloqueio o app está em somente leitura (F3-08).
- **C14 Travas (seção 8.8):** na própria conta (mesmo `id` de `me()`) nenhuma ação aparece; `SELF_ACTION` e `LAST_ADMIN` vindos do núcleo viram mensagem (F3-09). Trava nunca é contornável pela interface.
- **C15 Registro:** toda ação de escrita que chega ao núcleo gera **exatamente uma** entrada de atividade (F3-05), com o resultado; ação cancelada na confirmação ou barrada por validação local não gera entrada.
- **C16 Sem segredos:** nenhuma tela nova pede passphrase, chave ou código MFA; nada disso vai para atividade, CSV, log ou mensagem.

### O que aparece na Fase 3 (com "Permitir alterações" ligado)
Desligado: tudo como na tabela "Decisões de tela" da Fase 2.

| Tela | Aparece | Continua oculto (Fase 6 ou 8) |
|---|---|---|
| Usuários | "+ Convidar"; botão "Filtros" (F3-12, aparece também desligado) | "Selecionar vários" |
| Detalhe (outro usuário) | seção "Ações" conforme o status (abaixo) | Gerenciar grupos, Ver atividade, Desligar colaborador, Excluir |
| Detalhe (própria conta) | nada; "Esta é a sua conta. Alterações nela são feitas no Passbolt pelo computador." | tudo |
| Central de ações | "Convidar usuário", "Suspender ou reativar" (abre Usuários, filtro Todos) | Excluir, Desligar, Lote, Criar grupo, Testar e-mail, Papéis, Políticas |
| Painel | "Atividade recente" com as 3 últimas (F3-05); ações rápidas iguais à Fase 2 | ações rápidas Convidar e Suspender, "MFA não exigido" |
| Atividade | lista e "Exportar CSV" (F3-05, aparece também desligado) | |

**Ações no Detalhe por status** (outro usuário; ordem de cima para baixo):
| Status | Ações |
|---|---|
| Pendente | Editar dados e papel; Reenviar e-mail de ativação |
| Ativo | Editar dados e papel; Redefinir MFA; Suspender acesso (vermelho, na "Zona de risco") |
| Suspenso | Reativar acesso (botão principal, como a tela 16 do mockup); Editar dados e papel; Redefinir MFA |

- Suspender pendente fica fora da Fase 3 (o caso "cancelar convite" é a exclusão, Fase 6) **[validar com o usuário]**.
- Reenviar ativação só em Pendente: em Ativo a mesma rota enviaria recuperação de conta, que está fora do escopo (seção 1).
- Redefinir MFA não aparece em Pendente (quem não ativou não configurou MFA).

---

### F3-08 · Permitir alterações (sair do somente leitura)
Como admin, quero ligar as alterações só quando vou mexer em usuários, confirmando com a digital, para não alterar o Passbolt real por engano (seção 8.9).
1. Ajustes > Segurança ganha o interruptor "Permitir alterações", com o subtítulo "Desligado: só consulta" ou "Ligado até o próximo bloqueio". **Desligado ao entrar** (depois de todo login ou desbloqueio).
2. Ligar abre o `BiometricPrompt` "Confirme para permitir alterações". `Ok` → `gateway.setReadOnly(false)` na sessão atual e o interruptor fica ligado. `Cancelled` → continua desligado, sem mensagem. `TooManyFailures`/`LockedOut` → continua desligado com "Muitas tentativas de biometria. Tente de novo mais tarde." `Invalidated` → mesma regra de F2-05 item 6 (aviso, cofre apagado, "Configurar este aparelho"). `Error` → "Não foi possível confirmar a biometria."
3. A confirmação usa chave do Keystore com autenticação biométrica forte (não só o resultado do prompt) e **não** libera nem mantém a passphrase na memória (dev-seguranca-app define; API no contrato pelo orquestrador).
4. Sem conta guardada (o usuário escolheu "Agora não") ou `biometricStatus()` diferente de `AVAILABLE`: interruptor desabilitado com "Para permitir alterações, a biometria precisa estar ativa neste aparelho."
5. Desligar não pede biometria: `setReadOnly(true)` na hora e as ações somem de todas as telas.
6. **Bloqueio volta ao somente leitura:** qualquer bloqueio (F2-06), sessão expirada e "Sair e apagar chave" deixam o modo desligado. Não existe preferência gravada: o estado vive só na memória da sessão (a sessão nova do núcleo já começa com `setReadOnly(true)`).
7. Rodapé da Central de ações: desligado, "Modo somente leitura. Para convidar, editar, suspender e reativar, ligue Permitir alterações." com o botão "Permitir alterações" (mesmo fluxo do item 2); ligado, "Alterações permitidas até o próximo bloqueio." com "Voltar ao somente leitura".
8. Nenhuma ação individual pede biometria de novo (a confirmação do item 2 vale até o bloqueio, que acontece em no máximo 2 minutos sem uso). Suspender, redefinir MFA e mudança de papel envolvendo admin pedem confirmação na tela (F3-02, F3-03, F3-07).
9. Valem C1, C7, C9, C10, C11. Testável na JVM (cofre e gateway falsos): cada resultado da confirmação; `setReadOnly(false)` só com `Ok`; bloqueio, sessão expirada e logoff voltam a `true`; interruptor desabilitado sem conta. Só no aparelho: prompt real.

### F3-09 · Núcleo e gateway de escrita
Como admin, quero que as ações de escrita passem pelas travas do núcleo e devolvam erros claros, para o app nunca deixar o servidor sem admin nem mexer na minha conta.
1. O gateway (contrato pelo orquestrador) ganha: `setReadOnly(Boolean)`, `listRoles()`, `inviteUser(email, firstName, lastName, role): String` (id), `updateUser(id, firstName, lastName, role)`, `suspend(id)`, `reactivate(id)`, `resendInvite(id)` (F3-06), `resetMfa(id)` (F3-07). Todas seguem as regras de `call` (mutex, fora da thread principal, registro de chamadas).
2. Travas do núcleo, já existentes e mantidas: `SELF_ACTION` (própria conta) em editar papel, suspender, reenviar e redefinir MFA; `LAST_ADMIN` em rebaixar ou suspender o último admin ativo. O núcleo é a trava final; a interface só esconde.
3. `ResetMFA` usa a mesma trava `SELF_ACTION`. `ResendInvite` recebe o `id`, busca o e-mail no servidor e recusa com `INVALID_INPUT` se o usuário não estiver Pendente (evita enviar recuperação de conta a ativo).
4. 403 ou 404 nas rotas de F3-06 e F3-07 viram um **código próprio** (o orquestrador define, por exemplo `ACTION_UNAVAILABLE`), para o app mostrar "O servidor não permite esta ação." **sem** tratar como sessão expirada (mesma lógica do `HEALTH_UNAVAILABLE`).
5. Mensagens do app: `SELF_ACTION` "Não é permitido alterar a própria conta pelo app."; `LAST_ADMIN` "<nome> é o último administrador ativo. Promova outro administrador antes."; `UNKNOWN_ROLE` "Papel não existe mais no servidor. Atualize a lista."; `INVALID_INPUT` texto do núcleo em pt-BR; `READ_ONLY` conforme C11.
6. **Onde a trava aparece:** própria conta → ações **ocultas** no Detalhe (C14); último admin → **mensagem** na tela da ação (o botão não é escondido, porque o núcleo decide com dados atuais do servidor). Na prática a trava do último admin não é alcançável: quem opera é admin ativo e não pode agir sobre si (seção 20). Ela é conferida em teste Go com cliente falso e na JVM com gateway falso.
7. `Reactivate` não precisa de trava (a própria conta não pode estar suspensa com sessão aberta).
8. Testes Go: cada função com cliente falso (sucesso, `READ_ONLY`, `SELF_ACTION`, `LAST_ADMIN`, 400 com mensagem, 403, 404, timeout); `ResendInvite` em ativo e suspenso recusado. Ponta a ponta no Passbolt local (Docker) com usuários de teste. `go test ./...` passa e o `.aar` é regerado.

### F3-01 · Convidar
Como admin, quero convidar uma pessoa pelo e-mail com nome, sobrenome e papel, para ela ativar a conta no Passbolt sem eu usar o computador.
1. Abre por "+ Convidar" (Usuários) ou "Convidar usuário" (Central de ações), só com alterações ligadas. Tela "Convidar usuário" (mockup): "E-mail corporativo" (placeholder "nome@empresa.com", teclado de e-mail), "Nome", "Sobrenome", "Papel", a nota "A ativação é feita no computador, com a extensão." e "Enviar convite".
2. **Papel:** lista de `listRoles()` (sem "guest"), carregada ao abrir a tela; padrão "user". Se "user" não vier na lista, nenhum papel fica escolhido e é preciso escolher. Falha ao carregar papéis: o campo mostra o erro (C2/C3) com "Tentar novamente" e "Enviar convite" fica desabilitado.
3. **Validação local** (antes de enviar; o núcleo valida de novo): espaços nas pontas são removidos; e-mail com exatamente um "@", parte antes e depois não vazias, domínio com ponto e sem espaços; nome e sobrenome não vazios. Mensagem sob o campo: "E-mail inválido.", "Informe o nome.", "Informe o sobrenome." "Enviar convite" fica desabilitado enquanto algo estiver inválido.
4. **E-mail já existe:** se o e-mail (sem diferenciar maiúsculas) já está na lista carregada, mensagem sob o campo "Já existe um usuário com este e-mail (<status>)." com o link "Abrir usuário" (Detalhe) e "Enviar convite" desabilitado. Se a lista estava desatualizada e o servidor recusar, vale C2 com o texto do servidor **[validar o texto e o código que o servidor devolve no servidor de teste]**.
5. Envio: `inviteUser(email, nome, sobrenome, papel)`, com C12.
6. Sucesso: volta a Usuários com "Convite enviado para <e-mail>." e a lista recarregada; o novo usuário aparece como Pendente; o contador do Painel muda.
7. Erros: C2, C12, C13; `INVALID_INPUT` e `UNKNOWN_ROLE` conforme F3-09.
8. O que foi digitado some no bloqueio (o formulário não é guardado).
9. Grava atividade (F3-05): "Convite enviado para <nome completo>" com o e-mail e o papel.
10. Valem C1 a C7, C9 a C16. Testável na JVM: validação de cada campo, e-mail repetido com maiúsculas diferentes, papel padrão, papel sem "user", botão desabilitado, sucesso recarrega lista, cada erro.

### F3-02 · Editar
Como admin, quero corrigir nome, sobrenome e papel de um usuário, para manter o cadastro certo e dar ou tirar acesso de admin.
1. Detalhe > "Editar dados e papel" abre "Editar usuário" (mockup): "E-mail (não editável)" só leitura, "Nome", "Sobrenome" e "Papel" preenchidos, "Salvar alterações".
2. Papel: lista de `listRoles()` como em F3-01 item 2; se o papel atual não vier na lista, ele aparece mesmo assim como opção atual.
3. "Salvar alterações" só habilita quando algo mudou e nome e sobrenome não estão vazios (mesma validação de F3-01 item 3).
4. **Mudança envolvendo admin pede confirmação:** de outro papel para admin, "Tornar <nome> administrador? Ele poderá gerenciar todos os usuários do Passbolt." com "Tornar administrador" e "Cancelar"; de admin para outro, "Remover <nome> dos administradores?" com "Remover" e "Cancelar". Outras mudanças salvam direto.
5. Envio: `updateUser(id, nome, sobrenome, papel)`, com C12. O e-mail nunca é enviado.
6. Sucesso: volta ao Detalhe com "Alterações salvas." e os dados recarregados.
7. `LAST_ADMIN` e `SELF_ACTION`: mensagem de F3-09, nada muda, a tela continua com o que foi digitado.
8. Grava atividade: "Dados de <nome> alterados" com o que mudou ("nome", "papel user → admin").
9. Valem C1 a C7, C9 a C16. Testável na JVM: botão só com mudança, confirmação só com admin envolvido, papel atual fora da lista, `LAST_ADMIN`, sucesso volta ao Detalhe.

### F3-03 · Suspender
Como admin, quero suspender o acesso de alguém com confirmação, para cortar o acesso na hora sem apagar nada (seção 8.7).
1. Detalhe de usuário Ativo > "Suspender acesso" (vermelho, "Zona de risco") abre "Suspender <nome>?" com "Ele perde o acesso até ser reativado. Nada é apagado.", "Suspender" (vermelho) e "Cancelar".
2. "Cancelar" volta ao Detalhe sem chamada nem atividade.
3. "Suspender": `suspend(id)` com C12.
4. Sucesso: volta a Usuários com "Acesso de <nome> suspenso." e a lista recarregada; o usuário aparece Suspenso.
5. `LAST_ADMIN`/`SELF_ACTION`: mensagem de F3-09 na tela de confirmação.
6. Grava atividade: "Acesso de <nome> suspenso".
7. Valem C1 a C7, C9 a C16. Testável na JVM: cancelar não chama o gateway; sucesso; trava.

### F3-04 · Reativar
Como admin, quero reativar um usuário suspenso, para ele voltar a entrar com a mesma chave.
1. Detalhe de usuário Suspenso mostra no topo das ações o botão "Reativar acesso" e "Ele volta a entrar com a mesma chave." (tela 16 do mockup, dentro do Detalhe).
2. Sem confirmação (a ação devolve o acesso e é desfeita suspendendo de novo).
3. `reactivate(id)` com C12.
4. Sucesso: volta a Usuários com "Acesso de <nome> reativado." e a lista recarregada; o status volta a Ativo (ou Pendente, se ele nunca ativou a conta).
5. Grava atividade: "Acesso de <nome> reativado".
6. Valem C1 a C7, C9 a C16. Testável na JVM: sucesso, erro, status resultante.

### F3-05 · Registro de atividade (aba Atividade) e CSV
Como admin, quero ver e exportar o que fiz por este aparelho, para prestar contas sem auditoria central (seção 14; não é o log do servidor Passbolt).

**Armazenamento (dev-seguranca-app)**
1. `ActivityLog` grava cifrado como o `CallLog` (chave do Keystore sem autenticação, `noBackupFilesDir`, gravação atômica); API no contrato pelo orquestrador.
2. Cada entrada: data e hora (UTC), **quem** (nome e e-mail de `me()` do admin), **ação** (`invite`, `update`, `suspend`, `reactivate`, `resend_invite`, `reset_mfa`), **alvo** (id, nome e e-mail do usuário), **detalhe** (só para `update` e `invite`: campos alterados e papel antes → depois) e **resultado** (`success`, `failed`, `blocked` para `SELF_ACTION`/`LAST_ADMIN`, `no_response` para C12 sem resposta) com o código do erro (`ErrorKind`), **sem** o texto livre do servidor.
3. **Nunca entra:** chave, passphrase, código MFA, segredo TOTP, cookie, token, corpo de requisição ou resposta, texto livre do servidor, impressão digital, URL do servidor.
4. **Retenção:** 90 dias, igual ao registro de chamadas (removidas sozinhas ao abrir o app e a cada gravação); no máximo 2000 entradas (descarta as mais antigas). Quem precisar guardar por mais tempo exporta o CSV.
5. `clear()` apaga tudo; chamado em "Sair e apagar chave".
6. Testável na JVM (relógio falso, cifra substituível): ordem, 90 dias exatos fica, 90 dias + 1 ms some, limite de 2000, entrada inválida ignorada, `clear`. Só no aparelho: arquivo ilegível, fora do backup.

**Gravação (dev-android A)**
7. Depois de cada ação de escrita que chegou ao núcleo (C15), uma entrada com o resultado; falha ao gravar a atividade nunca derruba a ação nem mostra erro.

**Tela e Painel (dev-android B)**
8. Aba Atividade: título de seção "Feito neste aparelho"; lista com a mais recente primeiro; cada linha com o texto da ação ("Convite enviado para Diego Rocha", "Acesso de Elisa Prado suspenso", "Acesso de Elisa Prado reativado", "Dados de Carla Mendes alterados", "Papel de Carla Mendes: admin", "MFA de Bruno Lima redefinido", "Ativação reenviada para Diego Rocha"), segunda linha "Hoje, 01:12 · Ana Souza" (Hoje, Ontem ou dd/MM; hora local) e selo por texto e cor: "Sucesso", "Falha", "Bloqueada", "Sem resposta".
9. Texto fixo: "Ações feitas neste aparelho nos últimos 90 dias. Guardadas cifradas, só aqui."; vazio: "Nada registrado nos últimos 90 dias."
10. Painel > "Atividade recente": as 3 últimas, com "Ver tudo" (aba Atividade); vazio como na Fase 2.
11. A aba funciona com "Permitir alterações" desligado e sem VPN (só lê o local).
12. "Sair e apagar chave" (F2-16): o texto passa a "O registro de chamadas à API e a atividade deste aparelho também serão apagados."; apaga os dois.

**Exportar CSV (dev-seguranca-app gera; dev-android B mostra)**
13. "Exportar CSV" (desabilitado com a lista vazia) abre antes o aviso: "O arquivo terá nomes e e-mails de usuários e ficará fora da proteção do app. Salve em local seguro, não envie por canais abertos e apague quando não precisar mais." com "Continuar" e "Cancelar".
14. "Continuar" abre o seletor do sistema para criar arquivo (`ACTION_CREATE_DOCUMENT`, sem permissão de armazenamento), nome sugerido `passgestor-atividade-AAAA-MM-DD.csv`. O app usa `AutoLock.expectExternal` para não bloquear durante o seletor (como no seletor da chave). Cancelar o seletor não grava nada.
15. Sem compartilhamento automático: o app não abre "Compartilhar", não envia e não guarda cópia.
16. Formato: UTF-8 com BOM, separador ";" (abre direto no Excel em pt-BR), cabeçalho `data_hora;administrador;acao;usuario_nome;usuario_email;detalhe;resultado`; data e hora local com fuso (`2026-12-27 10:00:00 -03:00`); ação e resultado em pt-BR como na tela. Campos com `;`, aspas ou quebra de linha entre aspas.
17. **Injeção de fórmula:** célula que começa com `=`, `+`, `-`, `@`, tab ou CR ganha um `'` na frente.
18. Sucesso: "Atividade exportada (N linhas)."; falha ao gravar: "Não foi possível salvar o arquivo."
19. Valem C6, C7, C9, C10, C16. Testável na JVM: texto de cada ação, selos, CSV (BOM, separador, escape, fórmula, acentos), aviso antes do seletor. Só no aparelho: seletor real, abrir o arquivo.

### F3-06 · Reenviar e-mail de ativação
Como admin, quero reenviar o convite a quem não ativou, para destravar a pessoa sem criar o usuário de novo.
1. Núcleo (dev-core): `ResendInvite(id)` faz `POST /users/recover.json` com o `username` do usuário **[validar rota e comportamento no servidor de teste: conferido pelo usuário]**; regras de F3-09 itens 3 e 4.
2. Detalhe de usuário **Pendente** > "Reenviar e-mail de ativação". Sem confirmação (não altera dados; o pior caso é um e-mail repetido).
3. C12 durante a chamada; sucesso: fica no Detalhe com "E-mail de ativação reenviado para <e-mail>." A resposta do servidor pode não provar o envio: o aceite é o e-mail chegar na caixa de teste.
4. Código próprio (rota indisponível): "O servidor não permite reenviar a ativação." Se isso acontecer no servidor real, o botão sai do app (seção 14) por decisão do usuário.
5. Grava atividade: "Ativação reenviada para <nome>".
6. Valem C1 a C7, C9 a C16. Testes Go conforme F3-09 item 8; JVM: botão só em Pendente, mensagens.

### F3-07 · Redefinir MFA
Como admin, quero redefinir o MFA de um usuário que perdeu o celular, para ele configurar de novo no próximo acesso.
1. Núcleo (dev-core): `ResetMFA(id)` faz `DELETE /mfa/setup/{id}.json` **[validar rota, permissão de admin no CE e resposta para usuário sem MFA no servidor de teste: conferido pelo usuário]**; regras de F3-09 itens 2 a 4.
2. Detalhe de usuário **Ativo ou Suspenso** > "Redefinir MFA" abre "Redefinir o MFA de <nome>?" com "As verificações em duas etapas dele serão removidas. No próximo acesso, o Passbolt pede para configurar de novo." e "Redefinir" (vermelho) e "Cancelar".
3. C12; sucesso: fica no Detalhe com "MFA de <nome> redefinido."
4. Usuário sem MFA configurado: mostra o texto do servidor (C2) **[validar a resposta]**.
5. Código próprio: "O servidor não permite redefinir o MFA." Mesma regra de F3-06 item 4.
6. Grava atividade: "MFA de <nome> redefinido".
7. Valem C1 a C7, C9 a C16. JVM: cancelar não chama; botão em Ativo e Suspenso, não em Pendente nem na própria conta.

### F3-10 · Testes da Fase 3
Como desenvolvedor, quero testes dos critérios, para aceitar a fase sem regressão nem alteração acidental no servidor.
1. JVM com gateway, cofre, `AutoLock`, `ActivityLog` e relógio falsos: os itens "testável na JVM" de F3-01 a F3-12 e C11 a C15 (inclusive: com modo desligado nenhuma função de escrita do gateway é chamada).
2. Os testes das Fases 1 e 2 continuam passando.
3. Roteiro no aparelho alinhado ao "Aceite da fase".
4. Nenhum teste usa chave, passphrase, e-mail ou servidor real; ponta a ponta só no Passbolt local.

### F3-11 · Revisão de segurança da Fase 3
1. Revisão em `docs/security/`: confirmação biométrica de F3-08, fluxo de escrita e travas, `ActivityLog` e CSV (conteúdo, injeção de fórmula, aviso), rotas novas, mensagens de erro sem dados indevidos.
2. Achado grave bloqueia a entrega.

### F3-12 · Filtro avançado em Usuários (pedido do usuário, 27/12/2026)
Como admin, quero combinar filtros de status, papel, grupo e último acesso num popup, para achar rápido, por exemplo, ativos de um grupo que não entram há 90 dias.
1. **Decisão tomada (OK do usuário em 27/12/2026):** "equipe" é o mesmo que **grupo** do Passbolt (o Passbolt não tem equipe).
2. Botão "Filtros" ao lado da busca, com o número de critérios ativos (ex.: "Filtros · 2"). Abre um bottom sheet "Filtros" com:
   - **Status** (vários): Ativo, Pendente, Suspenso.
   - **Papel** (vários): os papéis presentes na lista já carregada (sem chamada nova; o mesmo conjunto que `listRoles` daria para usuários existentes).
   - **Grupo** (vários): de `listGroups()` (já em memória, carregado uma vez se ainda não foi), em ordem alfabética, mais "Sem nenhum grupo".
   - **Último acesso** (um): Qualquer (padrão), Nunca entrou, Sem acesso há mais de 30 dias, 60 dias, 90 dias. "Mais de N dias" = `lastLogin` preenchido e anterior a agora − N dias; "Nunca entrou" = `lastLogin` vazio (são opções separadas).
   - **MFA:** fora. O `User` da listagem (`userView` em `core/users.go`) não traz MFA; exigiria mudança no núcleo e no contrato **[validar se `GetUsers` traz o dado; sem fase]**.
3. **Combinação:** dentro do mesmo critério, OU (Ativo ou Pendente; grupo NOC ou Suporte); entre critérios, E; tudo E a busca por texto.
4. **Filtros rápidos** (Todos, Ativos, Pendentes, Suspensos, Admins) continuam e viram atalhos do filtro avançado: Ativos = Status {Ativo}; Admins = Papel {admin}; Todos = limpa tudo. O atalho fica marcado só quando o filtro avançado é exatamente aquele. Painel e Central de ações abrem Usuários com o atalho, como na Fase 2.
5. No sheet: "Aplicar (N)" com a prévia da quantidade de resultados e "Limpar". Fechar arrastando ou "Voltar" descarta o que não foi aplicado.
6. Na tela: chips dos critérios ativos abaixo da busca ("Status: Ativo, Pendente", "Papel: admin", "Grupo: NOC", "Último acesso: mais de 90 dias"), cada um com "x" que tira o critério, e "Limpar tudo". Contador "N de M usuários".
7. Vazio: "Nenhum usuário com estes filtros." com "Limpar filtros".
8. Falha ao carregar grupos: a seção Grupo do sheet mostra o erro (C2/C3) com "Tentar novamente"; os outros critérios funcionam. Sessão expirada vale C5.
9. Só memória: mantido ao trocar de aba (F2-07 item 7), apagado no bloqueio e no logoff; nada é gravado no aparelho.
10. Funciona com "Permitir alterações" desligado; é filtro local, sem chamada à API além da carga de grupos do item 2.
11. Depois de uma ação de escrita que recarrega a lista, o filtro continua aplicado.
12. Valem C1, C6, C7, C9, C10. Testável na JVM: cada critério, OU dentro e E entre critérios, com busca, limites de 30/60/90 dias com relógio falso, "Nunca entrou", "Sem nenhum grupo", atalhos marcados, contador, vazio.

### F3-13 · Menu "⋮" por usuário na lista (pedido do usuário, 27/12/2026)
Como admin, quero agir sobre um usuário direto da lista, sem abrir o Detalhe, para ganhar tempo.
1. Cada linha de Usuários ganha à direita um botão "⋮" (descrição para leitor de tela: "Ações de <nome>"). Tocar na linha continua abrindo o Detalhe.
2. **Só aparece com "Permitir alterações" ligado** (C11) e **nunca na própria conta** (C14). Desligado, a linha fica como na Fase 2.
3. O menu mostra as mesmas ações do Detalhe para o status (tabela "Ações no Detalhe por status"): Pendente: Editar, Reenviar e-mail de ativação; Ativo: Editar, Redefinir MFA, Suspender acesso; Suspenso: Reativar acesso, Editar, Redefinir MFA. "Suspender" e "Redefinir MFA" em vermelho.
4. **Mesmo fluxo do Detalhe:** Editar abre "Editar usuário"; Suspender e Redefinir MFA abrem a mesma confirmação; Reativar e Reenviar vão direto; C12 (carregando, uma por vez), C13, C15 (uma entrada de atividade) e as mensagens de F3-09 valem igual. Reaproveitar o ViewModel e os diálogos do Detalhe (sem duplicar regra).
5. Durante uma ação, os "⋮" de todas as linhas ficam desabilitados.
6. **Excluir** entra no menu só na Fase 6 (exclusão), com o dry-run e a digitação do e-mail da seção 8.7. "Convidar" não é ação de um usuário: continua no botão "+ Convidar".
7. Valem C1, C6, C7, C9 a C16. Testável na JVM: itens por status, ausência na própria conta e com o modo desligado, confirmação antes de suspender e redefinir MFA, uma entrada de atividade por ação.

### Fora da Fase 3 (destino)
- Excluir, Gerenciar grupos, Desligar colaborador, Selecionar vários / lote, suspender pendente (cancelar convite): Fase 6.
- "Ver atividade" do usuário no Detalhe (atividade filtrada por usuário): sem fase.
- Ações rápidas Convidar e Suspender no Painel: sem fase (a Central de ações já cobre).
- Filtro por MFA: sem fase (item 2 de F3-12).

## Nova ordem das fases (aprovada pelo usuário em 27/12/2026)
| Fase | Entrega | Antes |
|---|---|---|
| 3 | Usuários | sem mudança |
| 4 | Senhas (leitura + TOTP) | nova |
| 5 | Senhas (escrita) | nova |
| 6 | Exclusão e grupos | era a 4 |
| 7 | Equipe | era a 5 |
| 8 | Comunidade (seção 15) | era a 6 |
| 9 | Preenchimento automático (Android Autofill; executada logo depois da Fase 5, decisão de 27/12/2026) | nova |

**Mudança de escopo:** a seção 1 da especificação põe "ver, criar ou compartilhar senhas" fora do escopo e a seção 11 tem a ordem antiga. A aprovação de 27/12/2026 muda as duas coisas; falta registrar na especificação (por exemplo, numa seção 21 que valha sobre as anteriores) **[validar com o orquestrador quem escreve]**.

---

## Fase 4 · Senhas (leitura + TOTP)
Entrega: ver no app as senhas que a conta já vê no Passbolt web e os códigos TOTP guardados nelas. **Só leitura de senhas:** nenhuma senha é criada, alterada, compartilhada, movida ou marcada como favorita (isso é a Fase 5). Funciona com "Permitir alterações" desligado. Ordem: núcleo (F4-01 a F4-03) e segurança (F4-04) antes das telas; F4-12 (expiração) por último.

### Premissas
- **P1 O que aparece:** só o que a conta logada vê no Passbolt web: senhas pessoais, compartilhadas com ela e as dos grupos de que ela é membro. **Ser admin do Passbolt não dá acesso às senhas dos outros:** cada segredo é cifrado de ponta a ponta para as chaves de quem tem permissão. Senha de um grupo em que o admin não é membro não aparece, nem na web nem no app.
- **P2 Códigos TOTP:** são os segredos TOTP guardados em recursos do Passbolt dos tipos "senha + TOTP" e "só TOTP". Aparecem sozinhos para quem tem esses recursos, sem configurar nada no celular. **O código MFA do login no Passbolt fica fora:** o segredo dele está no autenticador da pessoa, não no Passbolt.
- **P3 Quem entra:** continua só admin (`NOT_ADMIN`, seção 18). Decidido pelo usuário em 27/12/2026.
- **P4 Versão do servidor (validada em 27/12/2026 pelo `/settings.json` do servidor real, informado pelo usuário):** **Passbolt CE 5.10.0**, `server_timezone` UTC. Plugins ligados que importam: `metadata` 1.0.0 (metadados cifrados, fora de beta), `totpResourceTypes`, `resourceTypes`, `passwordExpiry`, `folders` 2.0.0, `previewPassword`, `secretRevisions` (beta), `multiFactorAuthentication`, `selfRegistration`, `rbacs`, `passwordPolicies`, `log`. A fase mira o Passbolt 5; o 4 fica sem garantia. O Docker de teste usa a imagem CE 5.10.x.
- **P5 Segurança (proposta aprovada):** a lista vem do servidor a cada desbloqueio e fica só na memória; a senha só é decifrada ao tocar; a área de transferência é marcada como sensível (`EXTRA_IS_SENSITIVE`) e limpa em 30 s; nenhuma senha ou segredo TOTP é gravado no aparelho; cache offline cifrado fica fora (sem fase, opcional no futuro); `FLAG_SECURE` já existe.

### Decisões do usuário (27/12/2026)
1. Barra inferior: Painel, Usuários, Senhas, Códigos, Ações; Grupos e Atividade abrem pela Central de ações e pelo Painel. **OK.**
2. Senhas e Códigos só para admin (P3 resolvida). **OK.**
3. "Minhas" = senhas de que o usuário é **dono**. **OK.**
4. Revelar e copiar sem pedir a digital de novo (o desbloqueio já é com a digital e o app trava em 2 min sem uso). **OK.**
5. Usuário e URL: cópia normal; só senha e código TOTP são sensíveis, com limpeza em 30 s. **OK.**
6. Atalho "Senhas" no Painel entra. **OK.**
7. Preenchimento automático: Fase 9, executada logo depois da Fase 5, **só com autorização explícita do usuário** (ele ativa o serviço nas configurações do Android e o app não liga nada sozinho). **OK.**
8. Fase 5: ler QR code pela câmera, com a permissão pedida só ao tocar "Ler QR"; colar o link `otpauth://` também funciona. **OK.**

### Aceite (27/12/2026)
**Fase 4 aceita pelo usuário** no celular, com as senhas reais da conta (decisão dele, só leitura, nada alterado no servidor): lista, pastas, busca, filtros, Detalhe, mostrar/ocultar, copiar com limpeza, bloqueio, Sobre e tema validados. TOTP não testado no aparelho porque a conta não tem itens com TOTP; coberto pelo ponta a ponta no Docker 5.10 (códigos iguais a um cálculo RFC 6238 independente nos três algoritmos). Exclusão de item e expiração não testadas no aparelho para não alterar o servidor real; cobertas no Docker.

### Aceite da fase (no celular do usuário, com o servidor real, só com dados de teste)
**Pré-requisitos (o usuário prepara no computador, pelo Passbolt web):** (a) uma pasta "PassGestor teste" com itens **fictícios** criados por ele: 1 senha simples; 1 senha com descrição e duas URLs; 1 "senha + TOTP"; 1 "só TOTP" (segredos TOTP de teste, de nenhuma conta real); 1 item compartilhado com um grupo de que ele é membro; 1 item marcado como favorito. (b) Os agentes não recebem esses dados nem acessam o servidor real (seção 18). (c) Durante o aceite, **só os itens da pasta de teste são revelados ou copiados**; as senhas reais aparecem apenas pelo nome na lista.

1. **Instalar** por cima da Fase 3: entra só com a digital; "Permitir alterações" desligado.
2. **Lista:** aba Senhas; o total de "Todas" é igual ao total de itens do Passbolt web.
3. **Pastas:** abrir "PassGestor teste" mostra os mesmos itens da web, com os mesmos nomes.
4. **Busca:** parte do nome de um item de teste, sem acento e em maiúsculas, encontra o item.
5. **Filtros:** Minhas, Compartilhadas comigo, Favoritas, o grupo do item compartilhado e a pasta de teste: as contagens batem com a web.
6. **Detalhe** do item com descrição: nome, usuário, as duas URLs, descrição e "Quem tem acesso" iguais aos da web.
7. **Mostrar senha:** igual à web; "Ocultar" esconde; sair do Detalhe e voltar: está oculta de novo.
8. **Copiar senha:** colar num app de notas dá a senha certa; depois de 30 s colar de novo não dá a senha. No Android 13 ou mais novo, a prévia do sistema não mostra a senha.
9. **TOTP no Detalhe:** os códigos do "senha + TOTP" e do "só TOTP" são iguais aos da extensão do Passbolt no computador no mesmo instante; a contagem regressiva zera e o código troca; copiar segue o passo 8.
10. **Aba Códigos:** os itens TOTP aparecem sozinhos, sem configurar nada no celular, com os mesmos códigos da extensão. O código MFA do login dele **não** aparece.
11. **Bloqueio:** Home e voltar pede a digital; depois dela, nenhuma senha está revelada; "Voltar" não mostra nada de antes.
12. **Sem VPN:** desligar a VPN, abrir um item de teste e tocar "Mostrar": "Servidor inacessível"; a senha não aparece. Religar e tentar de novo funciona.
13. **Acesso removido:** no computador, excluir o item de teste "senha simples"; no app, sem atualizar, tocar "Mostrar" nele: "Este item não está mais disponível para você." e a lista é recarregada sem ele.
14. **Expiração** (só se o servidor tiver; F4-12): definir expiração vencida num item de teste pela web; o app mostra "Expirada" e o filtro "Expiradas" conta 1.
15. **Registro de chamadas:** Ajustes > "Registro de chamadas à API" lista as leituras de recursos, pastas e segredos só com método, caminho e status; nenhuma linha tem nome de item, senha ou código.
16. **Tema:** Senhas, Detalhe e Códigos conferidas em Claro e Escuro.
17. **Sair e apagar chave:** depois, nada de senha fica no aparelho (nada era gravado).
18. **Limpeza:** o usuário decide se mantém a pasta de teste (útil para a Fase 5) ou a apaga pela web.
19. **Versão:** o usuário informa a versão do servidor (4 ou 5), que fica registrada no aceite.

| # | História | Agente | Status |
|---|---|---|---|
| F4-01 | Núcleo: listar senhas, pastas e permissões, com metadados decifrados (Passbolt 4 e 5) | dev-core | PRONTO |
| F4-02 | Núcleo: decifrar o segredo de um item sob demanda | dev-core | PRONTO |
| F4-03 | Núcleo: TOTP RFC 6238 completo (algoritmo, dígitos e período de cada item) | dev-core | PRONTO |
| F4-04 | Área de transferência sensível com limpeza e vida curta do segredo na memória | dev-seguranca-app | PRONTO |
| F4-05 | Navegação com as abas Senhas e Códigos **[decisão do usuário: barra inferior]** | dev-android B | PRONTO |
| F4-06 | Lista de senhas com busca e pastas | dev-android A | PRONTO |
| F4-07 | Filtros: todas, minhas, compartilhadas comigo, favoritas, por grupo, por pasta | dev-android A | PRONTO |
| F4-08 | Detalhe da senha: nome, usuário, URLs, descrição, campos extras, quem tem acesso | dev-android A | PRONTO |
| F4-09 | Revelar e copiar a senha | dev-android A + dev-seguranca-app | PRONTO |
| F4-10 | Código TOTP no Detalhe com contagem regressiva e cópia | dev-android A | PRONTO |
| F4-11 | Aba "Códigos" com todos os TOTP | dev-android B | PRONTO |
| F4-12 | Senhas expiradas (se o servidor tiver expiração) **[validar]** | dev-core + dev-android A | PRONTO |
| F4-13 | Erros e sessão expirada nas telas de senha | dev-android A + B | PRONTO |
| F4-14 | Passbolt local descartável (Docker) com dados fictícios para ponta a ponta | testes + dev-core | PRONTO (só Passbolt 5.10; não há imagem do 4) |
| F4-15 | Testes da Fase 4 (Go, JVM, roteiro no aparelho) | testes | PRONTO |
| F4-16 | Revisão de segurança da Fase 4 | seguranca | PRONTO |

### Divisão de arquivos (proposta ao orquestrador; ninguém edita arquivo de outro)
| Arquivos | Dono |
|---|---|
| `core/**` (arquivos novos, por exemplo `core/resources.go`, `core/totp.go`, e testes) | dev-core |
| `security/**` (área de transferência sensível, guarda do segredo revelado), `res/values/strings_security.xml` | dev-seguranca-app |
| **A:** `ui/passwords/**` (Senhas, Filtros, Detalhe, revelar, TOTP do Detalhe), `res/values/strings_passwords.xml` (novo) | dev-android A |
| **B:** `ui/main/**` (barra inferior, rotas, `MainShell`), `ui/codes/**` (aba Códigos), `res/values/strings_main.xml` | dev-android B |
| `data/PassboltGateway.kt`, `data/GoPassboltGateway.kt` (funções novas), `data/*.kt` de modelo, `data/CoreError.kt`, `docs/CONTRATO.md` | orquestrador (o gateway pode ser delegado a A, como na Fase 3) |
| `app/src/test/**`, `app/src/androidTest/**`, ambiente Docker e dados fictícios | testes |

- O componente de código TOTP (código, contagem, copiar) é feito por A em `ui/passwords/**` e reaproveitado por B na aba Códigos.

### Critérios comuns da Fase 4
Valem C1 a C7, C9, C10 da Fase 2 e C11 da Fase 3 (nenhuma escrita aparece nas telas de senha, nem com alterações ligadas). Novos:
- **C17 Só memória:** lista de itens, pastas e permissões é carregada ao abrir a aba Senhas ou Códigos pela primeira vez depois de cada login ou desbloqueio, e ao puxar para atualizar; fica só na memória da sessão (Senhas e Códigos usam a mesma carga); é apagada no bloqueio, na sessão expirada e em "Sair e apagar chave". Nada de itens, nomes, pastas ou segredos vai para disco, preferências, cache ou backup.
- **C18 Segredo só por ação:** senha, notas cifradas e campos extras secretos só são decifrados por toque explícito ("Mostrar", "Copiar"). O código TOTP é calculado ao abrir o Detalhe de um item com TOTP ou a aba Códigos (P2: "aparecem sozinhos"). Abrir a lista nunca decifra segredo. *Nota (revisão da Fase 4, B4, aceito):* nos itens "senha + TOTP" o segredo é uma única mensagem cifrada, então calcular o código decifra também a senha dentro do núcleo; o núcleo tira só o TOTP e descarta a senha na hora, sem ela sair para o app.
- **C19 Nada vaza:** senha, segredo TOTP, código TOTP, notas e campos extras nunca vão para log, `toString`, mensagem de erro, notificação, registro de chamadas (só caminho, contrato 5.5), registro de atividade, `SavedStateHandle`/`rememberSaveable`/Bundle (depois de o sistema matar o app, nada volta revelado) nem para a área de transferência sem F4-04.
- **C20 Sessão expirada** (C5) em qualquer tela de senha, inclusive com senha revelada ou código na tela: apaga o segredo e a lista, vai ao Desbloqueio com "Sessão expirada. Desbloqueie de novo."
- **C21 Item indisponível:** 403 ou 404 ao ler o segredo ou as permissões de um item (excluído ou acesso removido) vira código próprio (o orquestrador define, por exemplo `RESOURCE_GONE`), **não** é sessão expirada: "Este item não está mais disponível para você." e a lista é recarregada. *Nota (revisão da Fase 4, B4, aceito):* o código TOTP de um item cujo acesso acabou continua sendo calculado da memória do núcleo até a próxima carga da lista (puxar para atualizar ou novo desbloqueio).
- **C22 Leitura:** nenhuma função da Fase 4 chama rota de escrita; tudo funciona com `setReadOnly(true)`. Ler senha não gera entrada na aba Atividade (que registra só ações de escrita, C15).

---

### F4-01 · Núcleo: listar senhas, pastas e permissões
Como usuário do app, quero que o núcleo traga as senhas e pastas que vejo na web com os metadados já legíveis, para listar e buscar sem decifrar nenhuma senha.
1. `listResources()` devolve JSON (contrato pelo orquestrador) com, no mínimo, o que F4-06 a F4-12 precisam: `id`, nome, usuário, URLs (lista; no Passbolt 4 vem uma só), descrição quando estiver nos metadados, pasta (`folderParentId`), tipo do recurso, `hasPassword`, `hasTotp`, favorito, se a conta é dona, quais grupos têm acesso (para o filtro por grupo), modificado em e expiração (F4-12).
2. **Nunca** devolve senha, segredo TOTP, notas cifradas, chaves de metadados ou chaves de sessão.
3. **Passbolt 5:** os metadados cifrados são decifrados no núcleo com a go-passbolt (`helper.GetResourceFromData`, `api/metadata*.go`). **Passbolt 4:** metadados em claro. O mesmo JSON nas duas versões.
4. Item cujo metadado não decifra não derruba a lista: vem com nome vazio e uma marca de "ilegível". Tipo de recurso desconhecido vem com o tipo cru, `hasPassword` e `hasTotp` falsos.
5. `listFolders()` devolve `id`, nome e pasta pai, com o mesmo cuidado do item 3 se o servidor cifrar nomes de pastas **[validar no Passbolt 5]**.
6. `resourcePermissions(id)` devolve quem tem acesso: tipo (pessoa ou grupo), id, nome (e e-mail da pessoa) e nível (dono, pode editar, pode ler); 403/404 seguem C21.
7. Favoritos, "compartilhado com grupo" e "sou dono" vêm da mesma carga, sem uma chamada por item **[validar rotas e `contain`/`filter` de `GET /resources.json` no Passbolt 4 e 5]**.
8. Funciona com `setReadOnly(true)`; segue as regras de sessão, mutex e registro de chamadas das fases anteriores; 401 vira `NO_SESSION`.
9. **Desempenho:** o tempo da carga com 500 itens fictícios (com metadados cifrados no Passbolt 5) é medido no ponta a ponta e registrado; meta **[validar com o usuário]**.
10. Testes Go com cliente falso: tipos do Passbolt 4 (senha, senha com descrição, senha + TOTP, só TOTP) e do 5; metadado que não decifra; tipo desconhecido; pastas aninhadas; zero itens; 401, 403, 404, timeout; JSON sem nenhum segredo. Ponta a ponta no Docker (F4-14). `go test ./...` passa e o `.aar` é regerado.

### F4-02 · Núcleo: decifrar o segredo sob demanda
Como usuário do app, quero que a senha só seja decifrada quando eu tocar, para ela não ficar exposta na memória sem necessidade.
1. `getSecret(resourceId)` busca o segredo daquele item no servidor e decifra com a chave da sessão aberta, sem pedir passphrase de novo; devolve só os campos do segredo do tipo: senha, notas/descrição cifrada e campos extras **[validar suporte a campos extras na v0.8.5 e no servidor]**.
2. **O segredo TOTP não é devolvido** por `getSecret` (fica no núcleo, F4-03).
3. Sem cache no núcleo: cada chamada busca e decifra de novo.
4. 403/404 → código de C21. Falha ao decifrar → código próprio (por exemplo `DECRYPT_FAILED`), com mensagem sem nenhum trecho do segredo.
5. Funciona com `setReadOnly(true)`.
6. Testes Go: cada tipo; segredo que não decifra; 403; 404; o texto de erro nunca contém o segredo. Ponta a ponta no Docker com segredo fictício conhecido.

### F4-03 · Núcleo: TOTP RFC 6238 completo
Como usuário do app, quero que o código TOTP seja igual ao da extensão do Passbolt, para usar qualquer item TOTP, mesmo os que não usam 6 dígitos, 30 s e SHA1.
1. Implementação RFC 6238/4226 própria no núcleo (o `helper.GenerateOTPCode` da v0.8.5 só gera 6 dígitos, 30 s e SHA1): algoritmos SHA1, SHA256 e SHA512; 6, 7 ou 8 dígitos; período do item (padrão 30 s quando ausente); segredo base32 aceito com ou sem `=`, em minúsculas e com espaços.
2. `totpCode(resourceId)` devolve o código, o número de dígitos, o período e quantos segundos faltam para trocar. **O segredo TOTP nunca sai do núcleo** (proposta; formato no contrato pelo orquestrador).
3. Para não buscar e decifrar o segredo a cada período, o núcleo pode manter os segredos TOTP decifrados **só na memória da sessão**, apagados em `close()`, logout e bloqueio **[decisão do seguranca]**.
4. Parâmetros inválidos (algoritmo desconhecido, dígitos fora de 6 a 8, período zero ou negativo, base32 inválido) → código próprio (por exemplo `TOTP_INVALID`), sem o segredo na mensagem.
5. Usa a hora do celular (relógio injetável nos testes).
6. Testes Go: todos os vetores do Apêndice B do RFC 6238 (SHA1, SHA256, SHA512, 8 dígitos, T = 59, 1111111109, 1111111111, 1234567890, 2000000000, 20000000000); 6 dígitos com zero à esquerda; período 60; limites do período (segundo 29 e 30); base32 com espaços, minúsculas e sem `=`; cada inválido. Ponta a ponta: o código do item fictício no Docker é igual ao calculado de forma independente a partir do segredo fictício conhecido.

### F4-04 · Área de transferência sensível e vida curta do segredo
Como usuário do app, quero que a senha copiada não fique exposta, para ninguém achá-la depois na área de transferência ou na prévia do teclado.
1. Copiar senha, código TOTP ou campo extra secreto põe `ClipDescription.EXTRA_IS_SENSITIVE = true` no `ClipData` (o Android 13 ou mais novo esconde a prévia; versões anteriores ignoram o extra).
2. **Limpeza em 30 s:** depois de 30 s a área é limpa **só se ainda contém o que o app copiou** (se o usuário copiou outra coisa, nada é apagado). A limpeza acontece com o app em segundo plano ou bloqueado; o mecanismo é escolha do dev-seguranca-app **[validar no aparelho, Android 10 ou mais novo, e o caso em que o sistema encerra o app antes dos 30 s]**.
3. O bloqueio **não** limpa a área antes dos 30 s (o uso normal é copiar, trocar de app e colar, o que já bloqueia). "Sair e apagar chave" limpa na hora, se ainda for o conteúdo do app.
4. Mensagem do app: "Senha copiada. A área de transferência será limpa em 30 s." (para código: "Código copiado..."). No Android 13 ou mais novo, o app não repete a confirmação do sistema **[validar no aparelho]**.
5. Copiar usuário ou URL não é sensível: cópia normal, sem limpeza, com "Usuário copiado." / "URL copiada." **[decisão do usuário]**.
6. **Segredo revelado na interface:** fica num guardador próprio, só enquanto o Detalhe está aberto; é descartado ao sair do Detalhe, no bloqueio, na sessão expirada e no logoff; nunca entra em estado salvo (C19).
7. Revelar ou copiar **não** pede a digital de novo: a sessão já foi aberta com biometria e bloqueia em 2 minutos parado **[decisão do usuário]**.
8. Testável na JVM (área de transferência e relógio falsos): extra sensível presente; limpa aos 30 s; não limpa se o conteúdo mudou; logoff limpa; guardador vazio depois de sair, bloquear e expirar. Só no aparelho: prévia escondida no Android 13 ou mais novo, limpeza com o app em segundo plano.

### F4-05 · Navegação com Senhas e Códigos
Como usuário do app, quero Senhas e Códigos na barra inferior, para chegar a eles em um toque.
1. **Proposta [decisão do usuário]:** a barra fica com 5 itens (limite do padrão do Android): **Painel, Usuários, Senhas, Códigos, Ações**. Grupos e Atividade passam a ser telas internas abertas pela Central de ações (que já tem os atalhos "Grupos e membros" e "Atividade neste aparelho") e pelo Painel (ação rápida "Grupos" e "Ver tudo" da atividade recente).
2. Grupos e Atividade, como telas internas, ganham seta de voltar e mantêm a barra inferior (F2-07 item 4).
3. Todas as outras regras de F2-07 continuam (voltar, tocar de novo na aba, estado mantido ao trocar de aba, bloqueio limpa).
4. Painel ganha a ação rápida "Senhas" (abre a aba Senhas) **[decisão do usuário: entra ou não]**.
5. Valem C7, C9, C10. Testável na JVM: rotas, voltar, aba repetida.

### F4-06 · Lista de senhas com busca e pastas
Como usuário do app, quero ver e buscar as senhas que acesso, organizadas nas mesmas pastas da web, para achar um item rápido.
1. Aba Senhas carrega `listResources()` e `listFolders()` conforme C17; indicador de carregamento (C1); puxar para atualizar.
2. Linha: ícone por tipo (senha, senha + TOTP, só TOTP), nome, segunda linha com o usuário (ou a primeira URL, se não houver usuário), estrela se favorita, selo "Expirada" (F4-12). Ordem alfabética pelo nome, sem diferenciar maiúsculas nem acentos.
3. **Busca** por nome, usuário, URLs e descrição dos metadados, sem diferenciar maiúsculas nem acentos; placeholder "Nome, usuário ou URL". Nunca busca no conteúdo da senha. A busca procura em todas as pastas, e cada resultado mostra o caminho da pasta.
4. **Pastas:** a raiz mostra primeiro as pastas (em ordem alfabética, com a quantidade de itens) e depois os itens sem pasta; tocar numa pasta mostra subpastas e itens dela; trilha no topo ("Raiz / Pasta / Subpasta") com toque para subir; "Voltar" sobe um nível.
5. Contador "N itens" da visão atual.
6. Item ilegível (F4-01 item 4): "Item sem nome legível"; tipo desconhecido: "Tipo não suportado"; os dois abrem o Detalhe com a explicação.
7. Vazio: "Nenhuma senha disponível para a sua conta." Pasta vazia: "Pasta vazia." Busca sem resultado: "Nenhum item encontrado."
8. Tocar num item abre o Detalhe (F4-08).
9. Valem C1 a C7, C9, C10, C17 a C22. Testável na JVM: ordem, busca com acento, busca em todas as pastas, navegação por pasta e trilha, vazios, item ilegível.

### F4-07 · Filtros de senhas
Como usuário do app, quero filtrar as senhas como na web, para ver só as minhas, as compartilhadas, as favoritas ou as de um grupo.
1. Filtros (um de cada vez, como na web), cada um com contagem: **Todas**, **Minhas**, **Compartilhadas comigo**, **Favoritas**, **Por grupo** (abre a lista de grupos), **Por pasta** (abre a árvore de pastas) e **Expiradas** (só com F4-12).
2. **Minhas** = itens em que a conta é dona; **Compartilhadas comigo** = itens em que a conta não é dona **[validar com o usuário: "minhas/pessoais" é "sou dono" ou "só eu tenho acesso"]**.
3. **Por grupo:** a lista mostra os grupos de que a conta é membro (de `listGroups()`, já em memória ou carregado uma vez), em ordem alfabética, com a quantidade de itens; o filtro mostra os itens com acesso desse grupo.
4. **Por pasta:** itens diretos da pasta escolhida (sem subpastas), igual a navegar até ela (F4-06 item 4).
5. A busca vale junto com o filtro (E). O filtro ativo aparece como chip com "x" que volta a Todas.
6. Vazio por filtro: "Nenhum item neste filtro."
7. Só memória: mantido ao trocar de aba, apagado no bloqueio (C17).
8. Falha ao carregar grupos: a lista de grupos mostra o erro (C2/C3) com "Tentar novamente"; os outros filtros funcionam.
9. Valem C1, C6, C7, C9, C10. Testável na JVM: cada filtro e contagem, filtro com busca, grupos só os da conta, chip.

### F4-08 · Detalhe da senha
Como usuário do app, quero ver os dados de um item e quem tem acesso, para usar a senha e saber com quem ela está compartilhada.
1. Cabeçalho: ícone do tipo, nome, caminho da pasta, estrela se favorita, selo "Expirada" (F4-12) e "Modificado em dd/MM/aaaa".
2. **Usuário** com "Copiar" (F4-04 item 5).
3. **URLs:** todas, cada uma com "Copiar" e "Abrir" (só `http://` e `https://`, no navegador do sistema; o app bloqueia ao sair, como sempre). Outros esquemas: só "Copiar".
4. **Senha:** mascarada ("••••••••") com "Mostrar" e "Copiar" (F4-09). Item "só TOTP" não tem esta seção.
5. **Código TOTP** (itens com TOTP): F4-10.
6. **Descrição/notas:** a dos metadados aparece direto; a que fica dentro do segredo aparece como "Notas protegidas" com "Mostrar", que usa a mesma decifragem de F4-09 (uma chamada revela senha e notas).
7. **Campos extras** (se o item tiver) **[validar suporte na v0.8.5 e no servidor]**: nome e valor; valores secretos mascarados com "Mostrar" e "Copiar".
8. **Quem tem acesso:** `resourcePermissions(id)` ao abrir o Detalhe; pessoas e grupos com "Dono", "Pode editar" ou "Pode ler"; donos primeiro, depois por nome. Tocar numa pessoa abre o Detalhe do usuário; num grupo, o Grupo. Falha mostra o erro na seção (C2/C3) com "Tentar novamente", sem esconder o resto.
9. Nenhum botão de editar, excluir, compartilhar, mover ou favoritar (Fase 5).
10. Item ilegível ou de tipo não suportado: "Não foi possível ler os dados deste item." / "Este tipo de item ainda não é suportado no app."
11. Valem C1 a C7, C9, C10, C17 a C22. Testável na JVM: campos por tipo, URLs com e sem `https`, ordem de quem tem acesso, erro só na seção.

### F4-09 · Revelar e copiar a senha
Como usuário do app, quero ver ou copiar a senha com um toque, para usá-la em outro app sem abrir o computador.
1. "Mostrar": `getSecret(id)` com C1 (só o botão daquele campo fica carregando); mostra a senha em fonte monoespaçada; o botão vira "Ocultar".
2. "Copiar": decifra se ainda não foi e copia com F4-04, sem mostrar.
3. Enquanto o Detalhe está aberto, o segredo decifrado é reaproveitado ("Mostrar" e depois "Copiar" fazem uma chamada só). Ao sair do Detalhe, no bloqueio ou na sessão expirada, é descartado (F4-04 item 6); voltar ao Detalhe mostra a senha oculta e decifra de novo no próximo toque.
4. Erros: C2; C3 ("Servidor inacessível", a senha não aparece); C20; C21; falha ao decifrar: "Não foi possível decifrar este item com a sua chave."
5. Não gera entrada na Atividade (C22); o registro de chamadas grava só o caminho (C19).
6. Valem C1 a C7, C9, C10, C17 a C22. Testável na JVM: uma chamada para mostrar e copiar; descarte ao sair, bloquear e expirar; cada erro; nada em estado salvo.

### F4-10 · Código TOTP no Detalhe
Como usuário do app, quero ver o código TOTP do item com o tempo que falta, para entrar no sistema que pede esse código sem outro autenticador.
1. Itens com TOTP mostram a seção "Código" ao abrir o Detalhe (C18): `totpCode(id)`, código em grupos ("123 456"; 7 dígitos "123 4567"; 8 dígitos "1234 5678") e contagem regressiva em segundos com indicador circular.
2. Ao zerar, o código novo aparece sozinho. A contagem só roda com a tela visível.
3. "Copiar" (ou tocar no código) copia com F4-04: "Código copiado. A área de transferência será limpa em 30 s."
4. Ajuda fixa abaixo: "O código depende da hora do celular. Se for recusado, confira se data e hora estão automáticas."
5. `TOTP_INVALID`: "Os dados do TOTP deste item são inválidos. Corrija no Passbolt pelo computador."
6. Erros C2, C3, C20, C21 como em F4-09.
7. Valem C1 a C7, C9, C10, C17 a C22. Testável na JVM (relógio falso): agrupamento por dígitos, contagem, troca ao zerar, pausa fora da tela, erro.

### F4-11 · Aba Códigos
Como usuário do app, quero uma aba com todos os meus códigos TOTP, para pegar qualquer código sem procurar o item.
1. Lista de todos os itens com `hasTotp` da carga de C17, em ordem alfabética: nome, usuário (ou primeira URL), código e contagem (componente de F4-10).
2. Os códigos aparecem sozinhos ao abrir a aba, sem configurar nada no celular (P2). Com muitos itens, só os visíveis são calculados.
3. Cada item troca o código no próprio período (itens de 30 s e de 60 s convivem).
4. Tocar no código copia (F4-04); tocar no nome abre o Detalhe.
5. Busca por nome, usuário ou URL, sem diferenciar maiúsculas nem acentos.
6. Um item com erro (`TOTP_INVALID`, C21, falha ao decifrar) mostra o erro só naquela linha; os outros continuam.
7. Rodapé fixo: "O código de verificação do seu login no Passbolt fica no seu autenticador e não aparece aqui."
8. Vazio: "Nenhum código TOTP nos itens que você acessa. Os códigos aparecem aqui quando um item do Passbolt tem TOTP."
9. Valem C1 a C7, C9, C10, C17 a C22. Testável na JVM: só itens com TOTP, períodos diferentes, erro por linha, vazio, busca.

### F4-12 · Senhas expiradas [validar]
Como usuário do app, quero ver quais senhas venceram, para trocá-las a tempo.
1. **[validar se o servidor tem expiração de senhas ativa e em que campo da API ela vem, no Passbolt 4 e 5]**. O núcleo devolve a data de expiração em `listResources()` (F4-01 item 1), sem chamada extra por item.
2. Item com expiração vencida: selo "Expirada" na lista e no Detalhe, com "Expirou em dd/MM/aaaa. Troque no Passbolt pelo computador." (trocar pelo app é Fase 5).
3. Filtro "Expiradas" (F4-07) com contagem, só quando o servidor informa expiração em algum item.
4. Servidor sem expiração: nada aparece e não é erro.
5. Testável na JVM (relógio falso): vencida hoje, amanhã, sem data; filtro oculto sem expiração.

### F4-13 · Erros e sessão expirada nas telas de senha
Como usuário do app, quero mensagens claras quando algo falhar com uma senha, para saber se o problema é de rede, de acesso ou do item.
1. Lista e Códigos: C2, C3 e C4 com "Tentar novamente"; dados de antes não aparecem como se fossem atuais.
2. Sessão expirada em qualquer tela de senha: C20.
3. Item indisponível: C21 em "Mostrar", "Copiar", código TOTP e "Quem tem acesso".
4. Falha ao decifrar, metadado ilegível, tipo não suportado e TOTP inválido: mensagens de F4-06, F4-08, F4-09 e F4-10; nunca com trecho do segredo.
5. Bloqueio com senha revelada ou código na tela: depois do desbloqueio, nada revelado; "Voltar" não mostra a tela anterior.
6. Valem C1 a C7, C9, C10, C17 a C22. Testável na JVM com gateway falso: cada código de erro em cada tela; segredo descartado em C20.

### F4-14 · Passbolt local descartável com dados fictícios
Como desenvolvedor, quero um Passbolt local com senhas fictícias, para testar de ponta a ponta sem tocar no servidor real nem em senha verdadeira (seção 18).
1. Passbolt CE em Docker na máquina de desenvolvimento, versão 4 e versão 5 **[validar as imagens disponíveis]**, apagável a qualquer momento; nunca o servidor real.
2. Script de dados fictícios: admin e usuário de teste com chaves geradas na hora (fora do Git); um grupo de teste com os dois; pastas aninhadas; itens de cada tipo do Passbolt 4 e do 5; TOTP com SHA1/6/30, SHA256/8/60 e SHA512/7/30; um TOTP inválido; item compartilhado com o grupo, com o outro usuário e só do admin; um favorito; um expirado (se o servidor permitir); 500 itens para medir F4-01 item 9.
3. Todos os segredos são fictícios e conhecidos pelo teste, para comparar senha e código esperados.
4. Nenhuma chave, passphrase ou segredo do ambiente entra no Git, em log ou em relatório.

### F4-15 · Testes da Fase 4
Como desenvolvedor, quero testes dos critérios, para aceitar a fase sem regressão e sem vazar segredo.
1. Go: os testes de F4-01 a F4-03 e o ponta a ponta no Docker (F4-14) nas duas versões, se disponíveis.
2. JVM com gateway, área de transferência, relógio e cofre falsos: os itens "testável na JVM" de F4-04 a F4-13 e C17 a C22 (inclusive: abrir a lista não chama `getSecret`; nenhuma função de escrita é chamada).
3. Os testes das Fases 1 a 3 continuam passando.
4. Roteiro no aparelho alinhado ao "Aceite da fase", só com a pasta de teste que o usuário cria.
5. Nenhum teste usa chave, passphrase, senha ou servidor real.

### F4-16 · Revisão de segurança da Fase 4
1. Revisão em `docs/security/`: decifragem sob demanda, tempo de vida do segredo na memória (Go e Kotlin), segredo TOTP sem sair do núcleo, área de transferência (extra sensível e limpeza), estado salvo e morte do processo, abertura de URLs, decifragem de metadados do Passbolt 5 e chaves de metadados, registro de chamadas e mensagens de erro sem segredo.
2. Achado grave bloqueia a entrega.

### Fora da Fase 4 (destino)
- Criar, editar, excluir, compartilhar, mover, favoritar, gerador, criar e editar TOTP: Fase 5.
- Preenchimento automático em outros apps: Fase 9 (logo depois da Fase 5).
- Cache offline cifrado das senhas: sem fase (opcional no futuro).
- Senhas expiradas em "Precisa de atenção" do Painel: sem fase.
- Código MFA do login no Passbolt: fora (P2).

---

## Fase 5 · Senhas (escrita)
Exige "Permitir alterações" ligado (C11), segue C12 a C16 da Fase 3 e grava atividade (F3-05) sem nenhum segredo. Testes só no Passbolt local (F4-14) e, no aceite, só na pasta de teste do usuário.

| # | História | Agente | Status |
|---|---|---|---|
| F5-01 | Criar senha (nome, usuário, URLs, senha, notas; pasta de destino); no Passbolt 5, metadados cifrados com a chave certa **[validar chave de metadados pessoal ou compartilhada]** | dev-core + dev-android | A FAZER |
| F5-02 | Editar senha e metadados (só com permissão "pode editar" ou "dono") | dev-core + dev-android | A FAZER |
| F5-03 | Excluir senha com confirmação (só dono) | dev-core + dev-android | A FAZER |
| F5-04 | Gerador de senhas (tamanho, maiúsculas, números, símbolos; gerado no aparelho, sem rede) | dev-android + dev-seguranca-app | A FAZER |
| F5-05 | Compartilhar com pessoas e grupos e mudar o nível de acesso (recifra o segredo para cada destinatário; sempre um dono) | dev-core + dev-android | A FAZER |
| F5-06 | Mover entre pastas | dev-core + dev-android | A FAZER |
| F5-07 | Marcar e desmarcar favorita | dev-core + dev-android | A FAZER |
| F5-08 | Criar e editar TOTP (digitar segredo, algoritmo, dígitos e período; ler QR code com a câmera **[decisão do usuário: exige permissão de câmera]**) | dev-core + dev-android | A FAZER |
| F5-09 | Testes da Fase 5 | testes | A FAZER |
| F5-10 | Revisão de segurança da Fase 5 | seguranca | A FAZER |

## Fase 6 · Exclusão e grupos (só dados de teste)
| # | História | Agente | Status |
|---|---|---|---|
| F6-01 | Excluir: dry-run, digitar e-mail, exclusão bloqueada com motivos | dev-android | A FAZER |
| F6-02 | Grupos: criar, renomear, excluir (`CreateGroup`, `UpdateGroup`, `DeleteGroup`) | dev-core | A FAZER |
| F6-03 | Membros: adicionar, remover, definir gerente (sempre um gerente) **[validar admin como gerente]** | dev-core + dev-android | A FAZER |
| F6-04 | Desligar colaborador (etapas com resultado) | dev-android | A FAZER |
| F6-05 | Ações em lote com relatório de falhas | dev-android | A FAZER |

## Fase 7 · Equipe
| # | História | Agente | Status |
|---|---|---|---|
| F7-01 | APK assinado (keystore fora do Git) | orquestrador | A FAZER |
| F7-02 | Guia de instalação para colegas | po | A FAZER |

## Fase 8 · Comunidade (seção 15)
Vários servidores, testar e-mail, papéis personalizados, políticas (leitura), RBAC, notificação de convites, textos em inglês, README, SECURITY.md, política de privacidade, CI, releases assinadas.

## Fase 9 · Preenchimento automático (Android Autofill; executada logo depois da Fase 5, decisão de 27/12/2026)
Proposta: número 9, sem renumerar de novo; posição em aberto (pode ser feita logo depois da Fase 5 ou depois da Fase 8). Depende da Fase 4 (leitura) e é a de maior risco de exposição, por entregar senha a outros apps.
- Serviço de preenchimento do Android que sugere itens pela URL ou pelo pacote do app; nunca preenche sem o usuário escolher o item.
- Exige o app desbloqueado (digital) para entregar a senha; nada é gravado para o serviço funcionar.
- Preenche usuário, senha e código TOTP.
- Revisão de segurança própria (apps falsos se passando por outro domínio ou pacote).

---

## Achados da revisão de segurança da Fase 1 (corrigir antes da Fase 2)
Ver `docs/security/REVISAO-FASE1.md`.
- [x] **M1** (dev-core): `Login` confere a impressão digital numa busca da chave e cifra o desafio com outra busca; usar a mesma chave nas duas.
- [x] **M2** (dev-android, testes ServerUrlPolicyTest): recusar no app URL que não seja `https://` (loopback só em `BuildConfig.DEBUG`).
- [x] **M3** (feito 27/12/2026): tirar a URL da empresa de `docs/ESPECIFICACAO.md` antes do primeiro commit.
- [x] B2 com `Session.close()` no núcleo e no gateway; B6 e B7 feitos.
- [x] B1, B5 feitos; B4 (autofill) a conferir no celular.
- [ ] B8 (checksum do gradle-wrapper.jar).
- [x] Fase 2: validar host em URL https no app; `clear()` quando o retry for recusado; subtítulo usar o host preparado (feito em F2-18, aceito em 27/12/2026).

## Pendências de validação
- [x] Aceite da Fase 1 no celular: lista igual à do computador (validado pelo usuário em 27/12/2026).
- [x] Versão do servidor real: **Passbolt CE 5.10.0**, metadados cifrados ligados (27/12/2026, `/settings.json` informado pelo usuário). Ver P4 da Fase 4.
- [ ] Se o servidor exige MFA para admin.
- [ ] Fase 4, rotas e campos a conferir no Passbolt 5.10 (código da go-passbolt v0.8.5 e Docker local): `GET /resources.json` com `contain`/`filter` para favoritos, dono, compartilhado com grupo e expiração; `GET /folders.json` (nome de pasta cifrado no 5?); `GET /secrets/resource/{id}.json`; permissões do recurso; tipos de recurso (`/resource-types.json`); chaves de metadados do 5 (`api/metadata*.go`); campos extras; campo de expiração.
- [ ] Fase 4: imagem Docker do Passbolt CE 5.10.x para o ponta a ponta.
- [x] Servidor real usa UTC (`server_timezone`, 27/12/2026): o formato de `disabled` do núcleo vale.
- [ ] Nome PassGestor livre (Play Store, GitHub, INPI).
