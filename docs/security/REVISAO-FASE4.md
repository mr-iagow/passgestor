# Revisão de segurança · Fase 4 (F4-16)

Data: 27/12/2026 · Revisor: agente `seguranca` · Base: árvore de trabalho sem commit sobre `40da2b0` (branch `fase-4`), lida até 06:55. Durante a revisão outro agente alterou `core/phase4.go` (06:50): `decryptItem` passou a recusar segredo de item com metadado inconsistente (`object_type`/`resource_type_id` trocados). Essa versão foi incluída na revisão, e os números de linha abaixo são os dela.

## Resultado

**Nenhum achado grave. A Fase 4 não está bloqueada pela segurança.**
Não há achado de gravidade média. Há 5 de gravidade baixa, todos riscos aceitáveis nesta fase de só leitura, desde que as decisões sejam registradas. Uma pendência deve ser resolvida antes do aceite no aparelho: o `core.aar` está mais velho que o `core/phase4.go` atual (veja Pendências).

| # | Gravidade | Resumo |
|---|---|---|
| B1 | baixa | Android 10+ com o app em segundo plano: a área de transferência é limpa aos 30 s sem conferir se ainda é a cópia do app. Isso diverge da letra de F4-04 item 2 |
| B2 | baixa | O alarme inexato pode atrasar a limpeza além de 30 s (até cerca de 50 s, ou mais em Doze ou app standby) |
| B3 | baixa | A go-passbolt v0.8.5 não confere assinatura de metadado nem de segredo, e na leitura aceita a chave de metadados sem conferir a confiança. Um servidor comprometido pode forjar nome, usuário e URL, ou trocar segredos entre itens |
| B4 | baixa | TOTP: o código continua aparecendo para item excluído ou com acesso removido até a próxima carga da lista. Ao calcular o TOTP de itens "senha + TOTP", a senha também é decifrada no núcleo, sem toque do usuário |
| B5 | baixa | Nomes, usuários e URLs aparecem sem filtrar caracteres de formatação (bidi, largura zero), o que permite disfarçar a URL que "Abrir" vai abrir |

## Escopo revisado

- **Núcleo Go:**
  - `core/phase4.go` inteiro (versão das 06:50) e `core/totp.go` inteiro. Os dois estavam no commit `40da2b0` e nunca tinham sido revisados.
  - Partes de `core/core.go` (`vault` na `Session`, `Close`, `Logout`, `begin`) e de `core/calllog.go` (`maskPath`, `callRecorder`).
- **go-passbolt v0.8.5, lida no cache de módulos:**
  - `api/encryption.go:160-224`: `DecryptSecretWithResourceID` e `decryptMessageWithPrivateKeyDirect`, que decifram sem chave de verificação.
  - `api/metadata.go:14-104` e `api/client.go:515-595`: `GetDecryptedMetadataKeyCached`, que não confere a confiança.
  - `api/metadatakey.go:150-220`: `GetMetadataKey`, com assinatura e callback, usada só na escrita.
  - `api/metadata_sessionkey.go:240-300`: fila de chaves pendentes.
  - `api/auth.go:120-180`: `Login` com `PreFetchCaches`, e `Logout` com `ClearCache` e zeragem da chave.
  - `api/client.go:233`: `log` só imprime com `Debug`, e o núcleo nunca liga `Debug`.
  - Nenhuma função de leitura da biblioteca faz escrita por conta própria. `SavePendingSessionKeys` não é chamada.
- **`data/`:** `Resource.kt` (novo), diffs de `GoPassboltGateway.kt`, `PassboltGateway.kt` e `CoreError.kt`; `ui/UiError.kt`.
- **`security/`:** `SecureClipboard.kt`, `SecureClipboardImpl.kt` (com `RevealedSecrets`), `ClipboardGuard.kt` e `ClipboardClearReceiver.kt`.
- **Raiz do app:** `AndroidManifest.xml`, `PassGestorApp.kt`, `MainActivity.kt` e `ui/unlock/AccessViewModel.kt` (diffs).
- **`ui/passwords/**`:** todos os arquivos, com leitura completa de `PasswordDetailViewModel.kt`, `PasswordsApi.kt`, `PasswordsViewModel.kt`, de `PasswordDetailScreen.kt` (linhas 1-480) e de `PasswordRules.kt` (URLs).
- **`ui/codes/**`:** `CodesViewModel.kt` e `CodesScreen.kt` (cópia).
- **`ui/main/`:** diffs de `MainShell.kt`, `MainRepository.kt`, `MainNavigator.kt`, `MainRules.kt` e `SettingsScreens.kt`.
- **Strings novas:** `strings_passwords.xml` e `strings_codes.xml` (rótulos e mensagens), além de `strings.xml`.
- **Comandos (só leitura):**
  - `go vet ./...`: sem avisos, antes e depois da mudança das 06:50.
  - `go mod verify`: "all modules verified".
  - `go list -m all`: 79 módulos, os mesmos da Fase 3.
  - `git diff 40da2b0`, `git status` e buscas com grep.
  - `unzip -p app/libs/core.aar`: o `libgojni.so` traz os textos da Fase 4, mas foi gerado às 06:17.
  - Gradle e `go test` não foram executados, como pedido.

## Situação das pendências da Fase 3

| Item | Situação |
|---|---|
| B2 (o modo de alterações só é conferido na composição) | Aberto. A Fase 4 não tem escrita: telas de senha e Códigos não chamam nenhuma função de escrita (grep), e o núcleo só usa `GET` |
| B3 ("Sem resposta" gravado em todo cancelamento) | Aberto, sem relação com a Fase 4. Ler senha não grava atividade |
| B5 (cache do `ActivityStore` na memória) | Aberto |
| B8 (teste de `LAST_ADMIN`) | Aberto |

## Respostas aos itens obrigatórios (F4-16)

### 1. Decifragem sob demanda
- **Lista:** `loadResources` pede só `contain[favorite|permission|permissions]`, nunca `contain[secret]` (`core/phase4.go:441`). Os metadados são lidos com `GetResourceFieldMaps(..., decryptSecret=false)` (`core/phase4.go:349`). O JSON de `resourceView` não tem campo de segredo (`core/phase4.go:53-69`). **OK.**
- **App:** `getSecret` só é chamado em `withSecret` (`PasswordDetailViewModel.kt:213-235`), a partir de "Mostrar" ou "Copiar". Uma chamada por Detalhe aberto. A lista e a aba Códigos não chamam `getSecret` (grep). **OK.**
- **TOTP:** é calculado ao abrir o Detalhe (`start`, `PasswordDetailViewModel.kt:99-104`) e a aba Códigos, como C18 permite. Ressalva sobre a senha decifrada junto em B4.

### 2. Tempo de vida do segredo no Go (mapa `vault`)
**Decisão: aceitável.** As condições abaixo foram conferidas:
- **Formato:** só o segredo TOTP decodificado (`[]byte`), mais algoritmo, dígitos e período, em `totpParams`. Os campos não são exportados e `String`/`GoString` são mascarados (`core/totp.go:25-44`).
- **Limpeza:** zerado e apagado em `Close()` (`core/core.go:188`), em `Logout()` (`core/core.go:198`) e em qualquer 401 tratado por `mapErr` (`core/phase4.go:271`).
- **Bloqueio, sessão expirada e "Sair":** o gateway chama `logout()` e depois `close()` (`GoPassboltGateway.kt`, `logout`). No pior caso a limpeza espera o mutex, até 30 s se houver uma chamada em andamento.
- **Carga nova:** saem os ids que sumiram ou que mudaram de `modified` (`core/phase4.go:161-179`). Quem substitui uma entrada zera a anterior (`put`).
- **Senha dos tipos "senha + TOTP":** o mapa decifrado é limpo na hora com `clear(secret)` (`core/phase4.go:764`), e a senha nunca é guardada.
- **`dropPendingKeys`:** roda em `defer` depois de toda decifração (lista, pastas, `getSecret`, `totpCode`, `fillTotp`), além de `Close` e `Logout`. O núcleo nunca chama `SavePendingSessionKeys`, que seria escrita. O cache de chaves de sessão de metadados e a chave de metadados decifrada ficam no cliente até `ClearCache`, chamado em `Close` e no `Logout` da biblioteca. **OK.**
- **Limite aceito:** as strings intermediárias (JSON decifrado, `secret_key` em base32, senha do tipo "senha + TOTP") não podem ser zeradas no Go e ficam no heap até o GC. Explorar isso exige ler a memória do processo, que é o mesmo limite aceito para a chave privada desde a Fase 1.
- **Alternativa recusada:** buscar e decifrar todos os segredos TOTP a cada período multiplicaria as decifrações (e as cópias não zeráveis) e as idas à rede. O mapa é o menor risco.

### 3. Tempo de vida do segredo no Kotlin
- **`RevealedSecrets`:** um guardador por Detalhe, num registro fraco (`SecureClipboardImpl.kt:229-272`). `toString` é mascarado.
- **Ao sair do Detalhe:** `LeaveEffect` chama `leave()` → `discard()`. O descarte cancela o `getSecret` em andamento e esvazia o guardador (`PasswordDetailScreen.kt:185-194`, `PasswordDetailViewModel.kt:266-287`). O cancelamento chega antes de `holder.put`, porque o `withContext` cancelado lança na volta.
- **Giro de tela:** `isChangingConfigurations` não conta como saída. O segredo continua porque o Detalhe continua aberto, o que é coerente com F4-04 item 6. **OK.**
- **Bloqueio:**
  - `RevealedSecrets.clearAll()` roda no coletor de `autoLock.locked` (`PassGestorApp.kt:72`), em `onSessionClosed` (`MainActivity.kt`) e no `onDispose` do `MainShell`.
  - O store do `MainShell` é limpo, o que chama `onCleared` → `discard()` e zera o estado.
- **Sessão expirada (C20):** `handleFatal` descarta tudo e zera o estado antes de avisar o repositório (`PasswordDetailViewModel.kt:242-260`). Na aba Códigos, o erro limpa os códigos antes de chamar `onSessionExpired` (`CodesViewModel.kt:121-127`).
- **"Sair e apagar chave":** `clearSecrets()` chama `RevealedSecrets.clearAll()` e `clipboard.clearIfOurs()` (`PassGestorApp.kt`, `AccessViewModel.kt`, `clearSecretsQuietly`).
- **Limite aceito:** `String` não pode ser zerada. Sobram cópias da resposta JSON do núcleo e do layout do `Text` até o GC.

### 4. O segredo TOTP nunca sai do núcleo
- `secretView` só tem `password`, `description` e `customFields` (`core/phase4.go:87-91`). O objeto `totp` do segredo nunca é serializado.
- `totpView` tem só o código, os dígitos, o período e o tempo restante.
- No Kotlin, `TotpCode.toString` omite o código.
- **OK.**

### 5. Área de transferência
- **Extra sensível:** `ClipDescription.EXTRA_IS_SENSITIVE` no API 33+. Antes dele vai a string literal de mesmo valor, que alguns teclados respeitam (`SecureClipboardImpl.kt:84-101`). Senha, código, notas e campos extras são copiados como sensíveis. Usuário e URL vão em cópia normal, por decisão 5 do usuário.
- **Rótulo:** genérico ("PassGestor", "Código TOTP"), sem o nome do item (`PasswordDetailViewModel.kt:297`, `strings_codes.xml:11`).
- **Marcador:** um token aleatório nos extras da descrição (`ClipboardGuard.kt:114-127`). Não é derivado do texto, e o texto nunca é guardado nem lido. O app só lê a `ClipDescription`, por isso não aparece o aviso de "colado".
- **Limpeza em 30 s:** dois caminhos, e o primeiro a chegar resolve.
  - Um `Handler`, enquanto o processo roda.
  - Um alarme `setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP)` com `PendingIntent` explícito, `FLAG_IMMUTABLE`, para um receiver `exported="false"`. O alarme recria o processo se ele tiver morrido, e o token vai no `Intent`.
  - Force-stop cancela o alarme. Ressalva de prazo em B2.
- **Abuso do receiver ou do `PendingIntent`: não encontrado.**
  - Receiver não exportado só recebe broadcast do próprio UID ou do sistema.
  - O `PendingIntent` é explícito e imutável, e fica só com o `AlarmManager`. Nenhum outro app recebe ou completa esse `PendingIntent`.
  - Mesmo forjado, o efeito máximo seria limpar a área de transferência. Não há leitura nem escrita de conteúdo.
  - Um app que ponha um clip com a chave do token só faz o logoff limpar esse clip.
- **Android 10+ sem foco:** o app não pode ler a descrição. Por isso `clearWhenUnverifiable = true` limpa sem conferir (`ClipboardGuard.kt:23,53,66`). **Avaliação: aceitável e mais segura que a alternativa.** Sem essa regra, a senha ficaria na área por tempo indeterminado sempre que o usuário trocasse de app. O custo é apagar algo que ele tenha copiado em outro app nesses 30 s. O comportamento contraria a letra de F4-04 item 2 e precisa ser registrado (B1).
- **Cancelamento:** uma cópia normal do próprio app, o aviso de troca do clip ou o foco de volta com outro conteúdo cancelam a limpeza (`onClipMaybeChanged`).
- **Bloqueio e logoff:** o bloqueio não limpa a área (F4-04 item 3), e o logoff limpa na hora se o clip for do app. **OK.**

### 6. Estado salvo e morte do processo
- Nenhum `rememberSaveable`, `SavedStateHandle` ou `onSaveInstanceState` em `ui/passwords`, `ui/codes` ou no `MainShell`. O único `rememberSaveable` do app é um booleano em `SettingsScreens.kt:100`.
- A busca fica no ViewModel. `OutlinedTextField(value: String)` não salva estado.
- A navegação (inclusive `PasswordDetail(resourceId)`) fica no ViewModel do store, não no Bundle. Só as posições de rolagem (inteiros) são salvas.
- Depois da morte do processo, o app volta travado e sem lista, segredo, código ou busca.
- `toString` de `PasswordsUiState` e `CodesState` não mostra a busca nem os códigos.
- **OK.**

### 7. Abertura de URLs
- `isOpenableUrl` faz `trim`, recusa espaço em branco e exige `java.net.URI` com esquema `http`/`https` e host não vazio (`PasswordRules.kt:303-313`). Assim `javascript:`, `intent:`, `file:`, `content:`, `data:` e URIs opacos (`https:host`) ficam só com "Copiar".
- A abertura é `Intent(ACTION_VIEW, Uri.parse(url.trim()))` com `CATEGORY_BROWSABLE` (`PasswordDetailScreen.kt:115-127`). Não há `Intent.parseUri`, extra nem componente: não existe caminho para injetar intent.
- A conferência e a abertura usam a mesma string. Barra invertida e espaço são recusados pelo `java.net.URI`.
- O app trava ao sair, sem tolerância. **OK.** Ressalva de exibição em B5.
- **Observação (funcional, não é achado):** com esquema em maiúsculas (`HTTPS://…`), a URL passa na conferência, mas o filtro dos navegadores não casa. O usuário vê "nenhum navegador". Sugestão: `Intent.normalizeScheme()`.

### 8. Metadados v5 e chaves de metadados
- A decifração segue o caminho da biblioteca. A chave pessoal é a do usuário, e a compartilhada vem de `GetDecryptedMetadataKeyCached` (`core/phase4.go:321-340`).
- **Proteções do núcleo:**
  - `metaConsistent` recusa `object_type` diferente de `PASSBOLT_RESOURCE_METADATA` e `resource_type_id` diferente do id do item (`core/phase4.go:369-377`). Desde 06:50 a regra vale também ao decifrar o segredo (`core/phase4.go:663-668`).
  - `fetchItem` exige que o item e o segredo sejam do id pedido (`core/phase4.go:642-645`).
  - Nenhuma chave (de metadados ou de sessão) sai do núcleo.
- **Assinatura:** a v0.8.5 não confere assinatura de metadado nem de segredo, e na leitura não confere a confiança da chave compartilhada. Avaliação e mitigação em B3. Para a Fase 5, a escrita usa `GetMetadataKey`, que exige assinatura pela chave do próprio usuário ou um callback (`api/metadatakey.go:167-217`).

### 9. Registro de chamadas e mensagens de erro
- **Registro:** grava só método, caminho com UUID trocado por `{id}`, status, duração e resultado. A query (`filter[has-id][]`) não entra (`core/calllog.go:38-42,83`).
- **Mensagens de erro:**
  - Toda falha de decifração ou de esquema vira `DECRYPT_FAILED` com texto fixo. O erro da `jsonschema`, que pode citar valores, nunca é repassado (`core/phase4.go:651-670`).
  - TOTP inválido tem textos fixos (`core/totp.go:49-72`, `core/phase4.go:711-732`). `errCode` só extrai o prefixo do código.
  - A interface mostra textos fixos para `RESOURCE_GONE`, `DECRYPT_FAILED` e `TOTP_INVALID`. `UNKNOWN` mostra só `APIError.Message` (C2).
- **Atividade:** ler senha não grava nada (C22).
- **OK.**

### 10. `toString` de modelos
- Mascarados: `SecretData`, `CustomField`, `TotpCode`, o guardador, `ClipboardGuard`, `PasswordsUiState` e `CodesState`.
- `Resource`, `Folder` e `Permission` são `data class` com metadados (não segredo), e nenhum vai para log.
- No Go: `secretView`, `customFieldView`, `totpView` e `totpParams` são mascarados.
- **OK.**

### 11. Nenhuma rota de escrita
- `core/phase4.go` só usa `http.MethodGet` (linha 233), e tudo passa por `begin(false)`, que funciona com `setReadOnly(true)`.
- A biblioteca não escreve sozinha: ver `dropPendingKeys` no item 2.
- Telas de senha e Códigos não chamam nenhuma função de escrita, nem mostram botão de escrita (C11).
- **OK.**

### 12. Logs
Nenhum `Log.*`, `println`, `printStackTrace`, `System.out`/`System.err` no app, nem `fmt.Print`/`log.` no núcleo fora dos testes. `api.Client.Debug` nunca é ligado. **OK.**

### 13. Dependências
Nenhuma nova. `core/go.mod`, `core/go.sum`, `gradle/` e os `*.gradle.kts` não mudaram desde `40da2b0`. `go mod verify` passou, com 79 módulos. O manifesto não pede permissão nova: o alarme inexato não precisa de `SCHEDULE_EXACT_ALARM`.

### 14. Seção 8 da especificação
- **Manifesto:** só ganhou o receiver não exportado. Continuam `allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules` e `usesCleartextTraffic="false"`.
- **Captura de tela:** `FLAG_SECURE` continua (`SecureWindow.kt`). O bottom sheet de filtros e os snackbars herdam a flag.
- **TLS:** nenhum `TrustManager`, `HostnameVerifier` ou `InsecureSkipVerify`.
- **Endpoints:** só rotas do Passbolt configurado: `/resources.json`, `/resources/{id}.json`, `/secrets/resource/{id}.json`, `/permissions/resource/{id}.json`, `/folders.json`, `/resource-types.json`, `/settings.json`, `/users.json` e `/groups.json`. No login, a biblioteca já buscava `/metadata/*` desde a Fase 1.
- Nenhuma telemetria. **OK.**

### 15. Seção 15 (dado da empresa)
Grep em todos os arquivos rastreados e não rastreados (fora os ignorados):
- **Hosts:** só `example.com`/`exemplo.test`/`*.test`, `localhost`/`127.0.0.1` e o placeholder `pass.empresa.com`/`nome@empresa.com`.
- **Fora do app:** `passbolt.com` aparece só como UID da chave fictícia gerada no teste ponta a ponta. `fonts.googleapis.com` aparece só no mockup HTML.
- **IPs:** só `10.0.0.x` fictícios nos testes.
- Nenhuma chave privada, keystore, `.asc` ou `local.properties` versionado. `test/e2e/.env`, `local.properties` e `app/libs/core.aar` estão no `.gitignore`.
- **OK.**

## Achados

### B1 · baixa · Limpeza sem conferir no Android 10+ em segundo plano
`ClipboardGuard.kt:60-69`: no prazo, se a área não pode ser lida (`Unreadable`), ela é limpa (`clearWhenUnverifiable = true`). Isso acontece sempre que o app está em segundo plano, bloqueado ou recriado pelo alarme no Android 10 ou mais novo, ou seja, no uso normal de "copiar, trocar de app e colar".

Consequência: se, nesses 30 s, o usuário copiar outra coisa em outro app e não voltar ao PassGestor, esse conteúdo é apagado. F4-04 item 2 diz "se o usuário copiou outra coisa, nada é apagado". Não há perda de confidencialidade, e o comportamento é o mais seguro possível, porque o Android não deixa conferir sem foco.

**Recomendação (orquestrador):**
- Registrar a decisão no BACKLOG (F4-04 item 2) e no CONTRATO 9.3: "no Android 10+ sem foco, a limpeza não confere o conteúdo".
- Avisar o usuário no aceite (passo 8).
- Não é preciso mudar o código.

### B2 · baixa · Prazo do alarme inexato
`SecureClipboardImpl.kt:146` usa `setAndAllowWhileIdle`, que é inexato. Para alarmes inexatos, o sistema aceita disparar até cerca de 75% do intervalo depois do horário, ou seja, por volta de 50 s em vez de 30 s. Com o aparelho em Doze ou o app num balde de standby restrito, o atraso pode ser maior. O `Handler` só cobre o caso de processo ativo e não congelado. A mensagem promete "será limpa em 30 s".

**Recomendação (dev-seguranca-app):**
- Medir no aparelho (S25 Ultra) com o app em segundo plano e com o processo encerrado.
- Se o atraso passar de alguns segundos, há duas saídas: ajustar o texto para "em cerca de 30 s", ou usar `setExactAndAllowWhileIdle` quando `AlarmManager.canScheduleExactAlarms()` for verdadeiro e manter o inexato como reserva.
- `SCHEDULE_EXACT_ALARM` não deve ser pedida ao usuário só para isso.

### B3 · baixa · Metadados e segredos sem verificação de assinatura
A v0.8.5 decifra sem chave de verificação (`api/encryption.go:201-224`). Na leitura, `GetDecryptedMetadataKeyCached` aceita qualquer chave de metadados que venha cifrada para o usuário, sem a checagem de confiança de `GetMetadataKey` (`api/client.go:515-595`). Quem controla o servidor ou o banco pode:
- forjar nome, usuário, URL e descrição de um item, cifrando com a chave **pública** de metadados (pública por definição);
- trocar o segredo cifrado entre dois itens que a conta acessa. O segredo não leva o id do item, por isso a conferência de `fetchItem` não pega a troca.

Impacto na Fase 4:
- item exibido com dados falsos;
- "Abrir" levando a uma URL forjada;
- copiar a senha do item X achando que é a do Y, por exemplo para colar num site do atacante.

Nenhum segredo é entregue ao servidor. `metaConsistent` só barra a troca de tipo. O modelo do Passbolt já confia no servidor para a integridade dos metadados, e a mitigação real (conferir assinaturas com as chaves públicas dos autores) é uma mudança de desenho, não uma correção pontual.

**Recomendação:**
- **Orquestrador:** registrar como risco aceito no CONTRATO 8.5 e, mais tarde, no `SECURITY.md` da versão comunitária.
- **dev-core, na Fase 5:**
  - Escrever metadados só com `GetMetadataKey`. Não definir um `MetadataKeyUpdatedCallback` que aceite qualquer chave, e tratar o erro "metadata Key has changed" como recusa visível.
  - Avaliar fixar no cofre a impressão digital da chave de metadados aceita, como já se faz com a chave do servidor.
- **Futuro, opcional:** conferir a assinatura de metadados e segredos quando a chave do autor for conhecida (`/users.json` com `gpgkey`) e mostrar "assinatura não confere" sem bloquear.

### B4 · baixa · TOTP em cache depois de o acesso acabar e senha decifrada sem toque
1. Com os parâmetros no `vault`, `TotpCode` (`core/phase4.go:789-791`) e `TotpCodes` não vão ao servidor. Um item excluído, ou com acesso removido depois da carga, continua gerando código no Detalhe e na aba Códigos até a próxima `listResources` (puxar para atualizar ou o próximo desbloqueio). O C21 não é disparado nesse caminho. Quem perdeu o acesso já conhecia o segredo, por isso o impacto é pequeno.
2. Para os tipos "senha + TOTP", calcular o código decifra o segredo inteiro no núcleo, inclusive a senha (`core/phase4.go:756-771`). Isso vale ao abrir o Detalhe e, na aba Códigos, para **todos** os itens com TOTP de uma vez (`fillTotp`). A senha é descartada na hora, mas a string fica no heap do Go até o GC (item 2). C18 diz que a senha só é decifrada por toque. A decifração conjunta é inevitável, porque é uma única mensagem OpenPGP. F4-11 item 2 ("só os visíveis são calculados") também não é seguido.

**Recomendação:**
- **Orquestrador:** registrar as duas exceções em C18/C21, ou no CONTRATO 8.2.
- **dev-core, opcional:**
  - Fazer `totpCode(id)` ignorar o cache quando chamado ao abrir o Detalhe. Isso confere o acesso uma vez por abertura e mantém o cache para as trocas de período.
  - Dar às entradas do `vault` um tempo de vida (por exemplo, 10 min).

### B5 · baixa · Caracteres de formatação em nomes e URLs
Nome, usuário, URLs, descrição e pastas aparecem como vieram (`PasswordsScreen.kt:594`, `PasswordDetailScreen.kt:236-256,284`). `isOpenableUrl` recusa espaço em branco, mas aceita U+202A-202E, U+2066-2069 e U+200B-200F no caminho, porque `java.net.URI` os aceita como "other". Outro usuário que compartilhe um item com o admin pode usar isso para disfarçar a URL exibida: o "Abrir" vai para o host real, mas o texto mostra outro. O mesmo vale para homógrafos IDN no host. É o mesmo tipo de problema do B6 da Fase 3, que foi corrigido só na Atividade.

**Recomendação (dev-android A):**
- Na exibição, aplicar a mesma limpeza de `ActivityRules.sanitize`, que troca `Character.FORMAT` e U+2028/U+2029 por espaço, em nome, usuário, URL, descrição e nome de pasta.
- Em `isOpenableUrl`, recusar URL com caractere `Cf`.
- Opcional: mostrar o host em punycode (`IDN.toASCII`) ao lado do "Abrir".
- Teste na JVM com uma URL que contenha U+202E.

## Pendências (não cobradas como achado)

1. **`core.aar` desatualizado:** gerado às 06:17. O `core/phase4.go` mudou às 06:50 (conferência de metadado em `decryptItem`). Regerar o `.aar` e rodar de novo `go test ./...` e os testes da JVM antes do aceite no aparelho.
2. **No aparelho (aceite da Fase 4):**
   - Android 13+: a prévia da cópia não mostra a senha.
   - O histórico do teclado (Samsung Keyboard e Gboard) não guarda a senha.
   - Limpeza com o app em segundo plano e com o processo encerrado antes dos 30 s, medindo o atraso real (B2).
   - Copiar outra coisa em outro app antes dos 30 s: confirmar o comportamento de B1.
   - "Voltar" depois do bloqueio não mostra nada revelado.
   - O registro de chamadas mostra só `{id}`.
3. **Observações opcionais:**
   - `Intent.normalizeScheme()` em "Abrir" (item 7).
   - No Android 14+, marcar os textos revelados como sensíveis para acessibilidade (`setAccessibilityDataSensitive`), se o Compose em uso permitir.
4. **Herdado:** B2, B3, B5 e B8 da Fase 3, e a revisão por outra pessoa antes do primeiro release (seção 15).

## Correções (orquestrador, 27/12/2026)
- **B5 corrigido:** `data/Resource.kt` remove caracteres de controle, de formatação (`Character.FORMAT`: bidi, largura zero) e U+2028/U+2029 de nome, usuário, URLs, descrição (mantém quebra de linha), pasta, nome e e-mail de quem tem acesso e nome de campo extra, na leitura do JSON do núcleo. Segredos não são tocados. `isOpenableUrl` recusa URL com qualquer desses caracteres. Testes em `app/src/test/java/app/passgestor/data/ResourceParseTest.kt`.
- **B1 aceito e registrado** no CONTRATO 9.3 (decisão do dev-seguranca-app, confirmada pelo seguranca; o usuário foi avisado).
- **B2:** medir no aparelho no aceite (passo 8); se passar muito de 30 s, ajustar texto ou usar alarme exato quando permitido.
- **B3 aceito** como risco do modelo do Passbolt (servidor confiável para metadados); na Fase 5, escrever metadados só com a chave obtida por `GetMetadataKey`, sem callback permissivo.
- **B4 aceito e registrado** nas notas de C18 e C21 do BACKLOG.
- **Pendência do `.aar`:** regerado às 06:53, depois da correção em `decryptItem` (metadado adulterado → `DECRYPT_FAILED`); ponta a ponta no Docker passou de novo com a correção (`TestE2EFase4Nucleo` agora falha se `getSecret` entregar segredo de item ilegível).

