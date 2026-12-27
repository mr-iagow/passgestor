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
11. **Uso real:** usar o app para consultas do dia a dia em pelo menos 2 dias diferentes sem travamento, fechamento inesperado ou dado diferente do computador **[validar o prazo com o usuário]**.
12. **Sair e apagar chave:** a confirmação avisa que o registro também será apagado; confirmar; o app vai para "Configurar este aparelho"; fechar e abrir continua em "Configurar este aparelho" (nada guardado).
13. Em nenhuma tela aparece botão de convidar, editar, suspender, reativar, excluir, criar grupo ou alterar membro.

Opcional (apaga a chave guardada): cadastrar uma digital nova no Android e abrir o app: aviso de biometria alterada e volta para "Configurar este aparelho".

| # | História | Agente | Status |
|---|---|---|---|
| F2-01 | Núcleo: `me()` e `healthCheck()` | dev-core | REVISÃO |
| F2-02 | Cofre (`Vault`): chave e passphrase cifradas no Keystore, liberadas por biometria | dev-seguranca-app | REVISÃO |
| F2-03 | Bloqueio automático (`AutoLock`): ao sair do app, após 2 min parado, "Bloquear agora" | dev-seguranca-app | REVISÃO |
| F2-04 | Primeiro acesso com "Ativar biometria" e lembrete de apagar o `.asc` | dev-android | REVISÃO |
| F2-05 | Desbloqueio: biometria, "Usar passphrase", impressão digital fixada, MFA, falhas | dev-android | REVISÃO |
| F2-06 | Bloqueio e sessão expirada na interface (voltam ao Desbloqueio) | dev-android | REVISÃO |
| F2-07 | Navegação: Painel, Usuários, Ações, Grupos, Atividade; Ajustes pelo avatar | dev-android | REVISÃO |
| F2-08 | Painel: data, saudação, contadores, ações rápidas de leitura, servidor, precisa de atenção | dev-android | REVISÃO |
| F2-09 | Central de ações (só leitura) | dev-android | REVISÃO |
| F2-10 | Usuários: filtro Ativos, toque abre Detalhe | dev-android | REVISÃO |
| F2-11 | Detalhe do usuário: dados, último acesso, grupos | dev-android | REVISÃO |
| F2-12 | Grupos e membros (leitura) | dev-android | REVISÃO |
| F2-13 | Saúde do servidor **[validar `GET /healthcheck.json`]** | dev-android | REVISÃO |
| F2-14 | Atividade: estado vazio até a Fase 3 | dev-android | REVISÃO |
| F2-15 | Ajustes (conta, servidor, segurança, aparência, registro, sobre) | dev-android | REVISÃO |
| F2-16 | Sair e apagar chave (e o registro de chamadas, após aviso) | dev-android + dev-seguranca-app | REVISÃO |
| F2-17 | Registro de chamadas à API com retenção de 90 dias (pedido do usuário, 27/12/2026) | dev-core (captura) + dev-seguranca-app (`CallLog`) + dev-android (tela) | REVISÃO |
| F2-18 | Pendências da revisão da Fase 1 para o uso diário (TLS com as CAs do Android, autofill, host, `clear()`) | dev-core + dev-seguranca-app + dev-android | REVISÃO |
| F2-19 | Testes da Fase 2 (JVM com núcleo e cofre falsos; roteiro no aparelho) | testes | FAZENDO |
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
| Desbloqueio | "Trocar" servidor (vários servidores é Fase 6), indicador "online", "Simular sem conexão" | só o host do servidor |
| Usuários | "Selecionar vários", "+ Convidar" | busca e filtros sobem |
| Detalhe | Editar dados e papel, Gerenciar grupos, Reenviar ativação, Redefinir MFA, Ver atividade, toda a Zona de risco | seção "Grupos" somente leitura |
| Grupos | "Novo grupo" | lista |
| Grupo | "Alterar", "Adicionar membro", "Renomear grupo", "Excluir grupo" | lista de membros |
| Painel | ações rápidas Convidar e Suspender; "MFA não exigido"; idade do convite mais antigo | ações rápidas de leitura; "Atividade recente" com estado vazio |
| Central de ações | Convidar, Suspender ou reativar, Excluir, Desligar, Ações em lote, Criar grupo, Testar e-mail, Papéis, Políticas | atalhos de leitura e nota de somente leitura |
| Saúde do servidor | "Testar e-mail" (Fase 6) | "Verificar de novo" |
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
7. Não entram: idade do convite mais antigo (o `User` não tem data de criação, só `lastLogin`) e "MFA não exigido" (exige ler políticas, Fase 6).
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
5. Sem "Testar e-mail" (Fase 6).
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
- Excluir, criar/renomear/excluir grupo, alterar membros, desligar colaborador, ações em lote: Fase 4 (já listados).
- Vários servidores ("Trocar"), testar e-mail, papéis, políticas e alerta "MFA não exigido": Fase 6.
- Idade do convite pendente no Painel: precisa de data de criação no `User`, que o contrato não tem. Fica sem fase até o orquestrador decidir se entra no contrato.
- Busca de usuário por nome de grupo (placeholder do mockup): sem fase; a Fase 2 busca por nome e e-mail.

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
