# Especificação: PassGestor (app Android de administração para Passbolt)

## 0. Instruções de desenvolvimento
- Responda em português, direto ao ponto.
- Trabalhe **uma fase por vez** (seção 11). Entregue código funcionando, diga como testar e espere meu OK.
- Itens **[validar]** não foram confirmados: confira no código ou contra o servidor antes de usar.
- **Nunca** me peça para colar senha, passphrase, chave privada ou segredo TOTP no chat, e não leia arquivos de chave.
- Não convide, edite, suspenda ou exclua usuário ou grupo real em teste. Use só os de teste que eu indicar.
- Antes da Fase 1, leia o código de `go-passbolt` na versão que for fixar.

## 1. O que é
App Android para mim e minha equipe administrarmos usuários do Passbolt pelo celular. **Sem servidor próprio:** nada novo rodando na empresa nem na nuvem. O app fala direto com o Passbolt pela VPN já usada no celular.

**Fora do escopo** (senhas entraram depois: ver seção 21): ver, criar ou compartilhar senhas; recuperação de conta; configurações globais do Passbolt; iOS.

## 2. Ambiente
| Item | Valor |
|---|---|
| Passbolt | definido no app (padrão vazio; exemplo: https://pass.empresa.com) |
| Edição | CE |
| Plugin `jwtAuthentication` | ativo |
| Versão do servidor | **[validar]** |
| MFA para admin | **[validar]** |
| Aparelho principal | Galaxy S25 Ultra |

## 3. Arquitetura
```
Celular: [UI Kotlin] -> [núcleo Go: go-passbolt] --VPN + HTTPS--> Passbolt
              |
   Android Keystore (protege chave e passphrase)
```
- Cada pessoa usa **a própria conta admin** do Passbolt. Não há chave compartilhada.
- A URL do servidor é configurável, com a da empresa como padrão.

## 4. Tecnologia
- **Kotlin + Jetpack Compose** na interface.
- **Go** como núcleo, usando `github.com/passbolt/go-passbolt`, empacotado em `.aar` com `gomobile bind` **[validar que compila para Android: é o maior risco, provar na Fase 1]**.
- O `go.mod` da biblioteca pedia Go 1.26.12 no commit `ba4566e` (18/12/2026). Fixar a versão.
- A fachada Go expõe tipos simples (strings/JSON), por causa das limitações do `gomobile`.

## 5. O que a biblioteca já oferece (lido no código)
| Necessidade | Função |
|---|---|
| Cliente | `api.NewClient(httpClient, userAgent, url, chavePrivada, passphrase)` |
| Sessão | `Login`, `CheckSession`, `Logout` |
| Verificar o servidor | `SetupServerVerification`, `VerifyServer` |
| MFA TOTP | `helper.AddMFACallbackTOTP`; para digitar o código na hora, implementar `MFACallback` próprio |
| Usuários | `GetUsers`, `GetUser`, `GetMe` |
| Convidar | `helper.CreateUser(ctx, c, papel, email, nome, sobrenome)` |
| Editar | `helper.UpdateUser` |
| Excluir | `DeleteUserDryrun`, `DeleteUser` |
| Papéis | `GetRoles` |
| Grupos | `GetGroups`, `helper.GetGroup`, `helper.UpdateGroup` |

### Armadilhas
1. **Suspender:** `api.User` tem o campo `Disabled`; usar `UpdateUser` com a data. Formato aceito **[validar]**.
2. **Reativar:** `Disabled` usa `omitempty`, então `nil` não é enviado. Usar `DoCustomRequest` com `{"disabled": null}` em `PUT /users/{id}.json` **[validar]**.
3. **Excluir dono único de senha ou grupo:** `DeleteUser` não envia transferência de propriedade. No MVP, se o dry-run falhar, bloquear e mostrar o motivo.
4. **Grupos:** `helper.UpdateGroup` recriptografa os segredos para o novo membro. O admin provavelmente precisa ser gerente do grupo **[validar]**.

## 6. Primeiro acesso (cada pessoa)
1. Instalar o APK.
2. Importar o próprio arquivo de chave privada do Passbolt e digitar a passphrase.
3. O app verifica o servidor, testa o login e confirma que a conta é admin.
4. Ativar biometria.
5. O app lembra o usuário de apagar o arquivo de chave da pasta de downloads.

## 7. Telas
1. **Configuração inicial** (seção 6).
2. **Desbloqueio** por biometria, e código MFA quando o servidor pedir.
3. **Usuários:** busca, filtros (ativos, pendentes, suspensos, admins), nome, e-mail, papel, status, último acesso.
4. **Detalhe:** grupos, Editar, Suspender/Reativar, Excluir.
5. **Convidar:** e-mail, nome, sobrenome, papel (padrão: user).
6. **Grupos:** membros, adicionar, remover, definir gerente.
7. **Ajustes:** servidor, sair e apagar a chave do aparelho.

Interface em pt-BR, tema claro e escuro, aviso claro quando a VPN estiver desligada.

## 8. Segurança (obrigatório)
1. Chave e passphrase cifradas com chave do Android Keystore, liberada por biometria.
2. Bloqueio automático ao sair do app ou após inatividade.
3. `allowBackup=false`, sem backup em nuvem; `FLAG_SECURE` contra captura de tela.
4. Só HTTPS, com validação normal de certificado. Nunca desativar.
5. Nada de telemetria ou serviços de terceiros.
6. Nunca registrar chave, passphrase, TOTP ou cookie em log.
7. Confirmação para suspender; para excluir, digitar o e-mail.
8. Bloquear ação sobre a própria conta e sobre o último admin.
9. Modo somente leitura ligado até a Fase 3.

**Limite:** sem servidor próprio, não há auditoria central do app.

## 9. Distribuição para a equipe
- APK assinado, enviado por canal interno.
- Guardar o keystore de assinatura fora do Git e com backup; sem ele não dá para atualizar o app.
- Mostrar a versão nos Ajustes.
- Celular perdido: suspender ou revogar o acesso daquela conta no Passbolt **[validar o procedimento de troca de chave]**.

## 10. Testes
- Unitários no núcleo Go, com cliente falso.
- Integração só com usuários e grupo de teste.
- No aparelho: VPN desligada, passphrase errada, MFA, sessão expirada, biometria cancelada.

## 11. Fases
| Fase | Entrega | Aceite |
|---|---|---|
| 1. Prova | núcleo Go no Android: login e lista de usuários | lista no meu celular igual à do computador |
| 2. Leitura | importação segura da chave, biometria, usuários e grupos | uso diário sem erro |
| 3. Usuários | convidar, editar, suspender, reativar | ciclo completo em usuário de teste |
| 4. Exclusão e grupos | dry-run, exclusão, membros | só com dados de teste |
| 5. Equipe | APK assinado, guia de instalação | um colega instala sozinho |

## 12. O que preciso preparar
- [ ] Aprovação da empresa para usar um app próprio com conta admin
- [ ] Lista de quem vai usar (todos precisam ser admin no Passbolt e ter Android)
- [ ] Android Studio no computador
- [ ] Usuário e grupo de teste
- [ ] Backup recente do Passbolt antes da Fase 3

## 13. Telas do mockup (referência visual e de comportamento)
Mockup: imagens em `mockup/telas/` (dados fictícios; esta tabela resume as telas).

Navegação inferior: Usuários, Grupos, Ajustes. Telas internas têm botão voltar.

| Tela | Conteúdo | Ações e destino | Regras e erros |
|---|---|---|---|
| 1. Primeiro acesso | servidor, arquivo da chave, passphrase | verificar -> Login | chave inválida, passphrase errada, conta não admin |
| 2. Login | conta e servidor | biometria ou passphrase -> MFA ou Usuários | 3 falhas de biometria: pedir passphrase |
| 3. MFA | 6 dígitos | confirmar -> Usuários | só quando o servidor pedir; código inválido |
| 4. Sem VPN | aviso | tentar novamente | também em timeout |
| 5. Usuários | busca, filtros, lista | tocar -> Detalhe ou Reativar; convidar | lista vazia; puxar para atualizar |
| 6. Detalhe | dados e grupos | editar, suspender, excluir | ações ocultas na própria conta |
| 7. Convidar | e-mail, nome, sobrenome, papel | enviar -> Usuários | e-mail inválido ou já existente |
| 8. Editar | nome, sobrenome, papel | salvar -> Detalhe | e-mail não muda; proteger último admin |
| 9. Suspender | confirmação | suspender -> Usuários | mostrar resultado |
| 10. Excluir | dry-run aprovado, digitar e-mail | excluir -> Usuários | botão só habilita com e-mail igual |
| 11. Exclusão bloqueada | itens de que é único dono | suspender ou voltar | nada é excluído |
| 12. Grupos | nome e total de membros | tocar -> Membros | |
| 13. Membros | gerente ou membro | alterar, adicionar, remover | sempre manter um gerente |
| 14. Ajustes | conta, servidor, bloqueio, versão | bloquear; sair | |
| 15. Logoff | confirmação | sair e apagar chave -> Primeiro acesso | apagar chave, passphrase e cookies |
| 16. Reativar | usuário suspenso | reativar -> Usuários | mostrar resultado |

Estados comuns a toda ação: carregando (botão desabilitado), sucesso, erro com a mensagem do servidor, sessão expirada (volta ao Login).

O "Simular..." que aparece no mockup existe só para navegar; não vai para o app.

## 14. Redesenho (vale sobre a seção 13 quando houver diferença)
- **Identidade:** barra azul-marinho #101828, destaque vermelho #a30d22, fonte IBM Plex Sans, listas densas no padrão de apps corporativos.
- **Navegação:** Painel, Usuários, Ações, Grupos, Atividade. Ajustes pelo avatar no topo. Após o login, abre o Painel.
- **Painel:** contadores, ações rápidas, pendências e atividade recente.
- **Central de ações:** todas as ações agrupadas em Usuários, Grupos, Auditoria e segurança.
- **Grupos:** também criar, renomear e excluir (`helper.CreateGroup`, `UpdateGroup`, `DeleteGroup`).
- **Reenviar ativação e redefinir MFA:** **[validar]** se a API do CE permite; se não, remover os botões.
- **Atividade:** registro local das ações feitas neste aparelho, com exportação CSV. Não é o log do servidor Passbolt; guardar cifrado e sem segredos. Apagar no logoff somente após avisar.
- **Créditos:** "Desenvolvido por Iago Oliveira" no login e em Sobre.
- **Logo:** usar o arquivo oficial do Passbolt fornecido por mim, respeitando as regras de marca da Passbolt; informar que o projeto é independente.

## 15. Versão para a comunidade (vale sobre as seções anteriores)
**Nome:** PassGestor, "Gestão de usuários para Passbolt". Usar esse nome no app, repositório e pacote. Conferir se está livre (Play Store, GitHub, INPI). Em "Sobre", informar que é um projeto independente, sem vínculo com a Passbolt; não usar o logo do Passbolt sem autorização.

### Recursos extras
Rotas vistas no código do servidor (`passbolt_api`, commit c77ea0a, 10/12/2026). A versão instalada pode diferir: **[validar]** cada uma, inclusive permissão e edição.

| Recurso | API | Fase |
|---|---|---|
| Saúde do servidor | `GET /healthcheck.json` (admin) | 2 |
| Redefinir MFA de usuário | `DELETE /mfa/setup/{userId}.json` | 3 |
| Reenviar ativação | `POST /users/recover.json` com `username`; **[validar o e-mail enviado a ativo, pendente e suspenso]** | 3 |
| Testar e-mail | `POST /smtp/email.json` **[validar caminho e payload; não expor a senha SMTP]** | 6 |
| Papéis personalizados | criar, editar, excluir em `/roles` | 6 |
| Políticas (MFA, auto cadastro, expiração, notificações) | rotas de settings de cada plugin; somente leitura primeiro | 6 |
| Permissões por papel (RBAC) | `GET`/`PUT /rbacs.json` | 6 |

### Recursos do próprio app (compostos)
- **Desligar colaborador:** suspender, remover dos grupos, redefinir MFA e simular exclusão, com resultado por etapa. Não desfaz o conhecimento de senhas: recomendar a troca.
- **Ações em lote:** uma chamada por usuário, relatório de falhas e confirmação.
- **Vários servidores:** cada um com chave e passphrase isoladas.
- **Notificação** de convites sem ativação.

### Para publicar
- Sem nenhum dado da empresa no código, histórico do Git, ícones ou capturas; servidor vazio por padrão.
- Autorização da empresa para publicar.
- Licença: a biblioteca `go-passbolt` é MIT; o servidor Passbolt é AGPL (não copiar código dele sem cumprir a licença).
- Textos em pt-BR e inglês; README, SECURITY.md, política de privacidade, CI e releases assinadas.
- Revisão de segurança por outra pessoa antes do primeiro release.
- Testar contra mais de uma versão do servidor.
- Créditos: "Desenvolvido por Iago Oliveira".

## 16. Tema claro e escuro (obrigatório)
- Todas as telas funcionam nos dois modos.
- Padrão: seguir o sistema. Em Ajustes > Aparência: Sistema, Claro ou Escuro, lembrando a escolha.
- Cores definidas como tokens do tema (Compose `ColorScheme`), nunca fixas nas telas.
- Contraste mínimo de 4,5:1 para texto; status também identificados por texto, não só por cor.
- Fundos lisos, sem padrões decorativos.
- Aceite: conferir cada tela nos dois modos antes de encerrar a fase.

| Token | Claro | Escuro |
|---|---|---|
| fundo | #F4F5F7 | #0B1020 |
| superfície | #FFFFFF | #151C2F |
| texto | #101828 | #EEF1F7 |
| texto secundário | #566074 | #A7B0C4 |
| destaque | #A30D22 | #FF8A98 |

## 17. Equipe de agentes (vale sobre o "uma fase por vez" da seção 0 só dentro da fase)

### Como funciona
- A sessão principal é o **orquestrador**. Os demais são subagentes, um arquivo de definição por papel.
- Primeira tarefa: criar esses arquivos (frontmatter `name`, `description`, `tools`; corpo com as regras abaixo) e o quadro `docs/BACKLOG.md`.
- Só o orquestrador fala comigo. Dúvidas dos agentes passam por ele.
- Mais agentes consomem mais do limite de uso; rode em paralelo só tarefas independentes.

| Agente | Faz | Pode alterar | Ferramentas |
|---|---|---|---|
| orquestrador (sessão principal) | distribui, integra, faz commits, mantém o quadro | tudo | todas |
| po | histórias, critérios de aceite, prioridade | `docs/` | Read, Grep, Glob, Write, Edit |
| dev-core | núcleo Go e gomobile | `core/` | Read, Grep, Glob, Write, Edit, Bash |
| dev-android | telas Compose, tema claro/escuro, navegação | `app/src/main/` (menos segurança) | Read, Grep, Glob, Write, Edit, Bash |
| dev-seguranca-app | Keystore, biometria, bloqueio, armazenamento | `app/src/main/**/security/` | Read, Grep, Glob, Write, Edit, Bash |
| seguranca (revisor) | revisa cada entrega contra a seção 8, dependências e logs | só `docs/security/` | Read, Grep, Glob, Bash, Write |
| testes | testes unitários, de integração e de tela | pastas de teste | Read, Grep, Glob, Write, Edit, Bash |

### Fluxo de cada tarefa
1. **po** escreve a história com critério de aceite.
2. **orquestrador** define o contrato entre núcleo e telas (interfaces e modelos) em `docs/CONTRATO.md`.
3. **devs** implementam em paralelo, cada um na sua pasta; telas usam dados falsos até o núcleo ficar pronto.
4. **testes** valida o critério de aceite.
5. **seguranca** revisa. Achado grave bloqueia a entrega.
6. **orquestrador** integra e me entrega com o passo a passo para testar.

### Regras para não atrapalhar a pressa
- A **Fase 1 (prova) é sequencial**: se o go-passbolt não compilar para Android, o resto muda. Sem telas antes disso.
- Dois agentes nunca editam o mesmo arquivo. Mudou o contrato, o orquestrador avisa os afetados.
- Tarefa pronta = compila, testes passam, revisão de segurança sem achado grave.
- Fim de cada fase: parar e esperar meu OK.
- Ordem de entrega: MVP (login, usuários, convidar, suspender, reativar) antes dos extras da seção 15.

## 18. Acesso e credenciais

### Como o usuário entra
1. No computador, no Passbolt: **Perfil > Inspetor de chaves > Privada** baixa o arquivo `.asc` (kit de recuperação).
2. No app, uma única vez: URL do servidor, o arquivo `.asc`, a passphrase e o código MFA se o servidor pedir.
3. O app confirma que a conta é admin e **a lista de usuários já aparece**.
4. Depois é só biometria (e MFA quando o servidor exigir).

O login do app oficial do Passbolt não é aproveitado: cada app guarda a própria chave.

### Onde ficam
| Item | Onde fica |
|---|---|
| Chave privada e passphrase | só no celular, cifradas pelo Android Keystore com biometria |
| Sessão | memória do app; encerra no bloqueio ou logoff |
| Usuários e grupos | no Passbolt; o app consulta, não mantém cópia própria |
| Keystore de assinatura do APK | fora do Git, com backup seu |

- Não existe cadastro de senhas no PassGestor nem servidor de contas. Quem é admin no Passbolt entra; quem deixa de ser perde o acesso.
- Transfira o `.asc` por cabo, evite e-mail e WhatsApp, e apague o arquivo depois de importar.
- Se a passphrase mudar, baixe o arquivo novamente.

### Credenciais no desenvolvimento
- **Nenhum agente recebe minha chave, passphrase ou TOTP**, nem acessa o Passbolt da empresa.
- Agentes testam contra um Passbolt local descartável (Docker), com conta admin de teste que eu ativo uma vez no navegador.
- O teste no servidor real é feito por mim, no celular, com usuário de teste.

## 19. Pré-validação feita (27/12/2026)
- go-passbolt no commit `ba4566e`: os pacotes `api` e `helper` **compilam para `GOOS=android GOARCH=arm64` com `CGO_ENABLED=0`**, e os testes deles passam em Linux.
- No ambiente do teste, `golang.org/x/{crypto,sys,text}` vieram dos espelhos `github.com/golang/*` (via `replace`, sem conferência no sumdb). No computador, use os módulos normais.
- **Falta validar na Fase 1:** `gomobile bind` com o Android NDK (usa cgo), execução no aparelho e login no servidor real.

## 20. Núcleo Go já escrito e testado (vale sobre o que divergir acima)
Pasta `core/`. Testado de ponta a ponta em um Passbolt CE local (passbolt_api `c77ea0a`, MariaDB), só com dados fictícios.

**Pronto e testado:** login com conferência da chave do servidor, MFA TOTP, exigência de admin, somente leitura (padrão), listar usuários, convidar, editar nome e papel, suspender, reativar, simular exclusão com motivo, excluir com confirmação por e-mail, proteção da própria conta, listar grupos, logoff.
**Escrito, sem teste:** listar papéis e a trava do último admin (hoje inalcançável, pois quem opera também é admin ativo).
**Falta:** criar e alterar grupos, transferir propriedade, reenviar convite, redefinir MFA, extras da seção 15, `gomobile bind`, app Android.

### Descobertas do teste
- Suspender: `disabled` só é aceito como `AAAA-MM-DD HH:MM:SS` (UTC). Com fuso (RFC 3339, o que a biblioteca envia) dá erro 400. Confirme que o servidor real usa fuso UTC.
- Grupos: pedir `contain[groups_users]`; com `contain[users]` o gerente vem como falso.
- Conta suspensa falha na verificação do servidor, sem motivo específico: o núcleo devolve `AUTH_REFUSED`.

### Como rodar os testes
`go test -v ./...` pula os testes de ponta a ponta sem `PB_URL`, `PB_INVITE` e `PB_TOKENDB` (ver `core/e2e_test.go`). O de MFA usa `PB_MFA=1` e precisa de banco limpo. **Nunca aponte para o Passbolt da empresa.**

## 21. Mudança de escopo: senhas e TOTP (decidida pelo usuário em 27/12/2026; vale sobre a seção 1)
- **Entram:** ver as senhas que a conta logada já vê no Passbolt web (pessoais, compartilhadas e de grupos de que ela é membro) e os códigos TOTP guardados nelas (Fase 4, só leitura); criar, editar, compartilhar e TOTP por QR (Fase 5); preenchimento automático em outros apps (Fase 9, logo depois da 5, só com autorização explícita do usuário).
- **Continuam fora:** recuperação de conta, configurações globais do Passbolt, iOS, cache offline das senhas e o código MFA do login no Passbolt (fica no autenticador da pessoa).
- Ser admin do Passbolt não dá acesso às senhas dos outros: cada segredo é cifrado só para quem tem permissão.
- Regras de segurança próprias: BACKLOG, Fase 4, P5 e C17 a C22 (segredo só por toque, área de transferência sensível com limpeza em 30 s, nada de senha gravado no aparelho).
- Nova ordem das fases: 3 Usuários, 4 Senhas (leitura + TOTP), 5 Senhas (escrita), 9 Autofill, 6 Exclusão e grupos, 7 Equipe, 8 Comunidade.
