# Revisão de segurança · Fase 5 (F5-10)

Data: 27/12/2026 · Revisor: agente `seguranca` · Base: árvore de trabalho sem commit sobre `cb5be15` (branch `fase-4`), lida até 08:30. Escopo: `git diff cb5be15` mais os arquivos não rastreados de `git status`. O `app/libs/core.aar` (08:06) é mais novo que `core/phase5.go` (07:54), `core/phase4.go` e `core/core.go`, e o `libgojni.so` traz os códigos da Fase 5.

## Resultado

**Nenhum achado grave. A Fase 5 não está bloqueada pela segurança.**
Não há achado de gravidade média. Há 8 de gravidade baixa. Dois deles (B1 e B2) são extensões do risco B3 da Fase 4: só se exploram com o servidor comprometido. Os outros seis são ajustes pontuais. Nenhum deles impede o aceite no aparelho. As pendências de aparelho estão no fim do documento.

| # | Gravidade | Resumo |
|---|---|---|
| B1 | baixa | Compartilhar recifra o segredo para a lista `added` de uma **segunda** simulação, que não é comparada com o resumo que o usuário confirmou. Destinatários e chaves públicas vêm do servidor (modelo do Passbolt) |
| B2 | baixa | Na escrita, o segredo decifrado não é amarrado ao item nem à conta: `mySecret` aceita `resource_id`/`user_id` vazios, e `ShareResource` não confere nenhum dos dois |
| B3 | baixa | C28 / B3 da Fase 3 só em parte: o cancelamento grava "Sem resposta" mesmo quando a escrita ainda esperava o `Mutex` do gateway, que é dividido com as leituras |
| B4 | baixa | "Colar link" deixa o link `otpauth://` (segredo TOTP) na área de transferência do sistema e lê o clip com `coerceToText` |
| B5 | baixa | Notas usam `KeyboardType.Text` sem `TYPE_TEXT_FLAG_NO_SUGGESTIONS`. O teclado pode sugerir e, se ignorar `IME_FLAG_NO_PERSONALIZED_LEARNING`, aprender o texto |
| B6 | baixa | Sair do formulário durante o envio não apaga senha, notas e TOTP. Se a escrita falha, o texto fica no ViewModel do store e reaparece ao reabrir o mesmo formulário |
| B7 | baixa | A trava da própria conta (decisão 7) só cobre a permissão direta. Remover ou rebaixar um grupo pelo qual a conta tem acesso passa sem aviso |
| B8 | baixa | Um pânico recuperado **depois** do envio vira `INVALID_INPUT`, e a atividade marca "Falha" para uma escrita que pode ter acontecido. As chamadas novas de leitura não têm `recover`: um pânico derruba o app |

## Escopo revisado

- **Núcleo Go:**
  - `core/phase5.go`, inteiro (1778 linhas).
  - Diffs de `core/phase4.go` (`permission`, `favoriteId`, `permissionsView`, `contain[permission]` nas pastas), `core/core.go` (códigos novos e `trustedMetaFP`, limpo em `Close`/`Logout`) e `core/go.mod`.
  - Trechos de `core/calllog.go` (`maskPath`, gravação de chamadas) e `core/fase5_e2e_test.go` (a trava de loopback em `PB_URL`).
- **go-passbolt v0.8.5, lida no cache de módulos:**
  - `api/errors.go:36-44`: `APIError.Error()` usa só `Message`, nunca `Body`.
  - `api/encryption.go:11-155,266-279`: `EncryptMessage*`, `DecryptMessage` e `GetUserPrivateKeyCopy`.
  - `api/metadata.go:132-145`: `EncryptMetadataWithKeyType` (a chave compartilhada também assina).
  - `api/metadata_sessionkey.go:252-267`: `GetPendingSessionKeys` esvazia a fila.
- **`data/`:** `ResourceWrite.kt` (novo) e diffs de `GoPassboltGateway.kt`, `PassboltGateway.kt` e `CoreError.kt`; `ui/UiError.kt`.
- **`security/`:**
  - Inteiros: `MetadataKeyTrust.kt`, `PasswordGenerator.kt`, `SecretTextField.kt` e `ResourceActivity.kt`.
  - Trechos: `OtpAuthLink.kt` (parser e `toString`) e `KeystoreKeys.get`.
  - Diffs: `Vault.kt`, `VaultFormat.kt`, `ActivityRules.kt` e `ActivityLog.kt`.
- **`ui/passwords/`:**
  - Inteiros: `PasswordFormViewModel.kt`, `PasswordWriteRules.kt` e `PasswordActionsViewModel.kt`.
  - Trechos: `PasswordFormScreen.kt` (1-260, 340-400, `FormLeaveEffect`) e `PasswordSheets.kt` (folha do gerador).
  - Busca com grep: `PasswordDetailWrites.kt` e `PasswordTexts.kt`.
- **`ui/share/`:** `ShareViewModel.kt`, `ShareRules.kt` e `ShareApi.kt`, inteiros. `ShareScreen.kt` por grep.
- **`ui/totp/`:** `QrScanner.kt` e `TotpEditor.kt`, inteiros. `TotpEditorScreen.kt`: linhas 70-260 e 320-395.
- **`ui/main/`:**
  - `MetadataKeyGate.kt`, inteiro.
  - `MetadataKeyScreens.kt` (diálogo e Ajustes) e `MainNavigator.kt` (`isWrite`).
  - Diff de `MainShell.kt`.
- **Manifesto e Gradle:** `AndroidManifest.xml`, `app/build.gradle.kts` e `gradle/libs.versions.toml`, além dos metadados `.module`/`.pom` das dependências novas no cache do Gradle.
- **Comandos (só leitura):**
  - `go vet ./...`: sem avisos.
  - `go mod verify`: "all modules verified".
  - `go list -m all`: 79 módulos, os mesmos da Fase 4. `go.sum` sem mudança.
  - `git diff cb5be15`, `git status` e buscas com grep (logs, rede, estado salvo, URLs, e-mails, arquivos de chave).
  - Gradle e `go test` não foram executados, como pedido. Nenhum servidor foi acessado e nenhum arquivo de chave foi lido.

## Situação das pendências anteriores

| Item | Situação |
|---|---|
| Fase 3 B2 (modo de alterações conferido só na composição) | **Corrigido nas escritas de senha.** `runPasswordWrite` confere `env.enabled()` logo antes do gateway (`PasswordWriteRules.kt:158`), e `enabled` lê o estado vivo (`MainShell.kt:339`). Compartilhar confere de novo (`ShareViewModel.kt:180`). O núcleo também recusa com `READ_ONLY` (`begin(true)`) |
| Fase 3 B3 ("Sem resposta" em todo cancelamento) | **Parcial**, ver B3 |
| Fase 3 B5 e B8 | Abertos, sem relação com a Fase 5 |
| Fase 4 B3 (chave de metadados sem conferência) | **Corrigido para a escrita** (F5-17, item 1). Continua aceito para a leitura |
| Fase 4 B4 (TOTP em cache, senha decifrada junto) | Inalterado. `totpInfo` segue a mesma regra de `totpCode` (decifra o segredo inteiro no núcleo) |

## Respostas aos itens obrigatórios (F5-10)

### 1. Confiança na chave de metadados (F5-17, decisão 11, C25)
- **O núcleo recusa sem chave confiada:**
  - `metaKeyForWrite` (`core/phase5.go:481-497`) devolve `METADATA_KEY_UNTRUSTED` com `trustedMetaFP` vazio ou diferente da impressão da chave que de fato cifraria. Isso acontece antes de qualquer `POST`/`PUT`.
  - A função é usada em criar (`:926-937`), em editar v5 (`:1160-1179`) e em `toSharedKey` (`:1692`).
  - A ordem bate com o contrato 10: conflito e permissão primeiro, depois a chave e só então a escrita.
- **Escolha da chave** (`activeMetaKey`, `:411-477`):
  - descarta as chaves com `expired`/`deleted`;
  - usa só a cópia da própria conta, com `object_type` = `PASSBOLT_METADATA_PRIVATE_KEY`;
  - exige que a pública anunciada seja a da privada decifrada;
  - recusa chave expirada ou que não cifra.

  Qualquer falha vira `METADATA_KEY_UNAVAILABLE`. A impressão comparada é a da chave privada decifrada, não a que o servidor anuncia. **OK.**
- **Nenhum callback permissivo:** o núcleo não usa `GetMetadataKey`, `MetadataKeyUpdatedCallback` nem os helpers de escrita da biblioteca (grep). O único callback é o `MFACallback` do login. `SetTrustedMetadatakeyFingerprint` só é chamado depois de a impressão bater (`:495`). **OK.**
- **Exceção legítima:** item com metadados na chave pessoal e `allow_usage_of_personal_keys` ligado. A cifragem usa a chave da própria conta (`:1164-1169`), sem chave de terceiros.
- **Primeiro uso (app):** `MetadataKeyController.check` (`MetadataKeyGate.kt:177-225`) segue estes passos:
  1. Lê o cofre. `Error` não vale como "não confirmada": a escrita para.
  2. Busca `metadataKeyInfo`.
  3. Sem impressão guardada, mostra o diálogo com a impressão que o núcleo devolveu.
  4. Grava no cofre a **mesma** string mostrada e só então a entrega ao núcleo.

  Ponto importante: mesmo que o servidor troque a chave entre o diálogo e o `POST`, o núcleo confere de novo e recusa. Cancelar não grava nem gera atividade. Desligar o modo cancela o diálogo (`MainShell.kt:259`), e o diálogo só aparece com o modo ligado (`:321`). **OK.**
- **Troca só em Ajustes, com a digital:**
  - `replaceTrustedMetadataKey` passa por `confirmLocked` com a chave `pg.confirm` antes de gravar e confere a conta de novo depois do prompt (`Vault.kt`, diff).
  - A tela de ação nunca troca: `Changed` só mostra o aviso.
  - `trustMetadataKeyFirstUse` recusa sobrescrever outra impressão (`DIFFERENT_ALREADY_TRUSTED`).

  **OK.**
- **Guarda no cofre:**
  - `metadata-key.bin` em `noBackupFilesDir`, cifrado com AES-256/GCM e a chave `pg.key` do Keystore. O IV é gerado pelo provedor.
  - O AAD junta a finalidade `metadata-key`, a URL e a impressão do servidor da conta (`MetadataKeyTrust.kt:87-131`, `Vault.kt` `metadataAad`).
  - `wipe()` e `save()` apagam o arquivo (`wipeLocked`, `Vault.kt:441`).
  - No núcleo, `trustedMetaFP` é zerado em `Close`/`Logout`.

  **OK.** Observação 1 trata do arquivo adulterado.
- **Entrega por sessão:** `deliverSaved` roda uma vez por store (`MainShell.kt:252`). Se essa entrega falhar, `check` entrega de novo quando `trusted=false` (`MetadataKeyGate.kt:205`). Todas as chamadas, inclusive `trustMetadataKey`, passam pelo `Mutex` do gateway, então não há corrida em `trustedMetaFP`.

### 2. Recifragem do segredo
- **Editar:**
  - O segredo só vai ao servidor se senha, notas ou TOTP vierem (`core/phase5.go:1022,1117`).
  - `secretsForAll` (`:793-815`) cifra para todos de `GET /users.json?filter[has-access][]={id}`, que inclui os membros dos grupos, e exige que a própria conta esteja na lista.
  - A chave pública de cada pessoa tem de bater com a impressão anunciada (`encryptFor`, `:769-789`).
  - O servidor confere que há um segredo para cada pessoa com acesso. O ponta a ponta valida a leitura pelo membro do grupo (CONTRATO 10.8).

  **OK.**
- **Compartilhar:**
  - `ShareResource` (`:1614-1682`) simula de novo, recifra só para os `added` (membros de grupo já expandidos) e grava num único `PUT /share`.
  - Item pessoal (`user_key`) com pessoa nova: os metadados passam antes para a chave compartilhada confiada (`toSharedKey`).
  - Ressalvas em B1 e B2.
- **Criar:** cifra só para a conta. **OK.**

### 3. Nada de segredo em log, `toString`, estado salvo, atividade, CSV, registro ou erro
- **Logs:** nenhum `Log.*`, `println`, `printStackTrace` ou `System.out`/`System.err` no app, nem `fmt.Print`/`log.` no núcleo fora dos testes (grep).
- **`toString` mascarado:**
  - no Kotlin: `TotpInput`, `TotpChange.Replace`, `ResourceInput`, `TotpEditorState`, `TotpLinkResult.Applied`, `OtpAuthLink`, `OtpAuthResult.Ok` e `PasswordFormState`, que omite nome e URLs;
  - no Go: `resourceInput`, `totpInput` e `totpPreviewView`.
- **Estado salvo:**
  - Senha, notas e segredo TOTP ficam em `TextFieldState` criado no ViewModel (`PasswordFormViewModel.kt:154,157`, `TotpEditor.kt:103`).
  - Não há `rememberTextFieldState`, que salvaria o texto, nem `rememberSaveable`/`SavedStateHandle` novos. O único `rememberSaveable` continua sendo o booleano de Ajustes.
  - A senha gerada fica num `CharArray` do ViewModel, zerado ao usar, gerar outra ou fechar.
- **Atividade e CSV:**
  - `ResourceActivity` só aceita tipo, nomes de campos, pastas, pessoas e grupos.
  - `ActivityRules.clean` descarta qualquer campo com `otpauth:`.
  - O e-mail do alvo item é sempre vazio.
  - O código de erro grava só o nome do `ErrorKind`.
- **Registro de chamadas:** guarda método, caminho com UUID trocado por `{id}` (inclusive as rotas novas), status e duração. Nunca guarda query nem corpo (`core/calllog.go:42,83`).
- **Mensagens de erro do núcleo:**
  - A falha do `jsonschema` vira texto fixo (`validateDoc`, `:356-361`).
  - O 400/409/422 do servidor só repassa **nomes de chaves** do corpo, filtrados por `^[A-Za-z][A-Za-z0-9_.\-]{0,63}$` e no máximo 6 (`errorNames`/`writeErr`, `:555-631`). Valores e mensagens não passam.
  - Os erros de TOTP são fixos.
  - `APIError.Error()` não inclui `Body`.
  - A interface mostra textos fixos para os códigos novos. Sem resposta, o texto também é fixo.

  **OK.**

### 4. Gerador (F5-04)
- **Sorteio:** usa `SecureRandom.nextInt(bound)`, que faz rejeição e não tem viés de módulo. Sorteia um caractere de cada classe ligada, completa com a união das classes e embaralha no fim com Fisher-Yates e o mesmo gerador (`PasswordGenerator.kt:113-133`).
- **Memória e rede:** devolve `CharArray`, zerado pelo ViewModel. Sem rede.
- **Preferências:** guardam só as opções (`pg.generator`, fora do backup).
- **Observação:** garantir uma de cada classe reduz um pouco a entropia em relação a `tamanho × log2(alfabeto)`. A diferença é desprezível a partir de 12 caracteres. Não é achado.
- **Limite aceito:** a folha mostra a senha com `String(it)` a cada recomposição, e essas strings não podem ser zeradas, o mesmo limite das Fases 1 a 4. **OK.**

### 5. Campo secreto (C24)
- **Teclado:**
  - `KeyboardType.Password` por padrão, com `autoCorrectEnabled = false`.
  - `IME_FLAG_NO_PERSONALIZED_LEARNING` entra pelo `InterceptPlatformTextInput`, em todo o formulário, na busca do compartilhamento, no período TOTP e na confirmação de exclusão.
- **Autofill:** a janela do campo recebe `importantForAutofill = NO_EXCLUDE_DESCENDANTS`, e a folha do gerador também (`SecretTextField.kt:225-235`, `PasswordSheets.kt:84`). A `MainActivity` já fazia isso na janela principal.
- **Copiar:**
  - Linha única: `OutlinedSecureTextField` bloqueia copiar e recortar sempre.
  - Notas mascaradas: o campo editável sai da tela e fica só "••••••••".
- **Descarte:** `wipe()` limpa o texto **e o histórico de desfazer**.
- Ressalvas em B5 (notas) e B6 (saída durante o envio).

### 6. Câmera e QR (T1)
- **Permissão:** pedida só no toque em "Ler QR" (`TotpEditorScreen.kt:200-208`). O botão some sem câmera. "Abrir configurações" usa a tolerância curta do `AutoLock` (`LocalTotpExpectExternal`).
- **Quadros:**
  - O plano Y é copiado para um buffer próprio, zerado no `finally`, e o `ImageProxy` é fechado.
  - Só QR, por `QRCodeReader`. Nada é gravado (`QrScanner.kt:174-210`).
- **Fechamento:** a câmera fecha em `ON_STOP` e ao sair da composição (bloqueio e sessão encerrada), com `unbind` e `worker.shutdown`.
- **Conteúdo do QR:** se não for TOTP, a mensagem é fixa e não mostra o conteúdo.
- **`FLAG_SECURE`:** o diálogo usa `DialogProperties` com o `securePolicy` padrão (`Inherit`) e herda a flag da janela de `SecureWindow`. A prévia do CameraX usa `SurfaceView` por padrão, e é preciso confirmar no aparelho que a captura sai preta (pendência 1).
- **Dependências:** ver o item 13. Nenhuma fala com a rede, e não há Google Play Services, ML Kit, Firebase nem telemetria. **OK.**

### 7. C28 (modo e trava global)
- **Modo conferido na hora:**
  - `runPasswordWrite` confere o modo imediatamente antes do gateway.
  - Compartilhar confere antes de pegar a trava.
  - Desligar o modo tira as telas de escrita (`dropWriteScreens`, rotas `isWrite`).
- **Trava global:** uma escrita de senha por vez (`PasswordWriteLock.Global`, `compareAndSet`). Formulário, Detalhe e Compartilhar desabilitam os botões com `busy`. A trava é solta no `finally`.
- Ressalva sobre a atividade em B3.

### 8. Conflito de edição (F5-13)
- **Base:** o app manda o `modified` da carga em que o formulário abriu (`PasswordFormViewModel.kt:568`).
- **Conferência:** o núcleo compara com o item atual antes de decifrar e de usar a chave (`core/phase5.go:1030`) e devolve `CONFLICT` sem gravar. Vazio dá `INVALID_INPUT`.
- **Interface:** não existe "Salvar mesmo assim", e "Recarregar" apaga o que foi digitado.
- **Janela aceita:** a resolução do `modified` é de segundos (F5-13 item 5). **OK.**

### 9. Permissões
- **Núcleo (P7):**
  - lê o item com `contain[permission]` antes de cada escrita: editar e excluir exigem `update`, compartilhar exige `owner` (`needLevel`);
  - mover exige `update` no item e na pasta de destino, e recusa se a origem for só leitura;
  - criar em pasta exige `update`;
  - favoritar vale com qualquer acesso.

  O núcleo é mais restritivo que o servidor em mover (CONTRATO 10.8). O app nunca amplia o que o servidor permite: o servidor confere de novo (403 vira `PERMISSION_DENIED`). **OK.**
- **Sempre um dono:**
  - na interface, `hasOwner` trava "Continuar";
  - no núcleo, `sharePlan` calcula o resultado final e devolve `NO_OWNER`;
  - no servidor, o 400 `at_least_one_owner` também vira `NO_OWNER`.

  **OK.**
- **A própria linha:** não muda nem sai na interface (`ShareRules.kt`), e o núcleo devolve `SELF_ACTION` (`core/phase5.go:1476-1481`). Ressalva sobre o acesso por grupo em B7.

### 10. "Colar link" e área de transferência
- O texto é lido só no toque e não é guardado. Um link válido preenche os campos, e o segredo vai para o `TextFieldState` sem passar por `String` intermediária (o `secret` do link já é `String`, limite aceito).
- Link inválido: mensagem fixa.
- Link colado no próprio campo Segredo: é lido e apagado (`onSecretEdited`).
- Ressalva em B4.

### 11. Chaves de sessão e pânicos
- **Chaves de sessão:**
  - Todas as escritas e `MetadataKeyInfo` têm `defer s.dropPendingKeys()`. `TotpInfo` só o tem depois de `fetchItem` (mesmo padrão da Fase 4; as chaves nunca são salvas).
  - `SavePendingSessionKeys` nunca é chamado (T2).
  - O ponta a ponta confere `GetPendingSessionKeysCount() == 0` nos dois admins (CONTRATO 10.8).

  **OK.**
- **Pânicos:**
  - As sete escritas têm `defer recoverWrite(&err)`. A ordem dos `defer` faz `dropPendingKeys` rodar antes e `cancel` depois.
  - Os pânicos conhecidos da biblioteca não podem acontecer: o núcleo não usa `GetMetadataKey` (lista vazia), usa `s.me` em vez de `UserID` nulo e trata usuário sem `gpgkey` em `encryptFor`.
  - Ressalva em B8.

### 12. Atividade das ações de senha (F5-15)
- **Quando grava:** uma entrada por ação que chegou ao gateway. A simulação, a confirmação da chave, a validação local e o "Cancelar" não gravam.
- **Resultado:** `NO_OWNER` vira "Bloqueada". O detalhe de editar só tem nomes de campos.
- **CSV (T3):** `data_hora;administrador;acao;tipo_alvo;alvo;alvo_email;detalhe;resultado`, com as mesmas defesas de F3-05 (fórmula, escape e BOM). **OK.**

### 13. Dependências
| Dependência | Versão | Licença | Rede |
|---|---|---|---|
| `androidx.camera:camera-camera2` | 1.7.0 (fixada) | Apache 2.0 | não |
| `androidx.camera:camera-lifecycle` | 1.7.0 | Apache 2.0 | não |
| `androidx.camera:camera-view` | 1.7.0 | Apache 2.0 | não |
| `com.google.zxing:core` | 3.6.0 (fixada) | Apache 2.0 (pom); sem dependências de execução | não |
| Go: `santhosh-tekuri/jsonschema/v6` | v6.0.3 (passou de indireta a direta; `go.sum` igual) | Apache 2.0 | não |

- **Transitivas do CameraX** (lidas nos `.module` do cache):
  - do próprio CameraX: `camera-core`, `camera-camera2-pipe`, `camera-common`, `camera-video`, `viewfinder-core` 1.5.1 e `featurecombinationquery`;
  - `media3-container`/`-muxer` 1.9.0, `dagger` 2.59, `guava` 32.0.1-android, `listenablefuture`, `atomicfu`, `concurrent-futures`, `exifinterface`, `tracing` e `appcompat`.

  Todas são Apache 2.0 e nenhuma fala com a rede.
- **Play Services:** `featurecombinationquery-play-services` aparece só como *constraint* (não é resolvida), e não existe nenhum `com.google.android.gms`, `mlkit` ou `firebase` no cache do Gradle.
- **Limite da conferência:** não há lockfile e o Gradle não foi rodado. Veja a observação 4.
- **Manifesto:** `CAMERA` com `uses-feature camera.any required=false`. Continuam `allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules`, `networkSecurityConfig` e `usesCleartextTraffic="false"`. **OK.**

### 14. Seção 8 da especificação
- **TLS:** nenhum `TrustManager`, `HostnameVerifier` ou `InsecureSkipVerify`.
- **Endpoints:** só rotas do Passbolt configurado (CONTRATO 10.8): `/resources`, `/move`, `/favorites`, `/share/simulate`, `/share`, `/secrets/resource`, `/permissions/resource`, `/folders/{id}`, `/users` e `/metadata/keys`.
- **Telemetria:** nenhuma.
- **`FLAG_SECURE`:** continua, e diálogos e folhas a herdam.
- **Confirmações:** excluir exige confirmação, e digitar o nome se o item for compartilhado (decisão 2). **OK.**

### 15. Seção 15 (dado da empresa)
- **Hosts:** grep em todos os arquivos rastreados e não rastreados (293). Só aparecem `example.com`/`.test`/`exemplo.test`, `localhost`/`127.0.0.1`/`10.0.0.5`/`192.168.0.10` (testes), o placeholder `pass.empresa.com`/`nome@empresa.com`, `github.com/gradle` (`gradlew`), `apache.org`, `scripts.sil.org` (licença da fonte) e `fonts.googleapis.com` (mockup).
- **E-mails:** só fictícios. O único fora de `example` é `no-reply@passbolt.com`, UID da chave gerada no teste.
- **Arquivos de chave:** nenhum `.asc`, `.jks`, `.keystore`, `.pem`, `.key`, `.env` ou `local.properties` versionado ou pendente, e o `.gitignore` cobre todos.
- **Testes:** o ponta a ponta da Fase 5 recusa `PB_URL` fora de loopback (`core/fase5_e2e_test.go:124`). **OK.**

## Achados

### B1 · baixa · Compartilhar recifra para a lista de uma segunda simulação
`core/phase5.go:1628-1667`: `ShareResource` chama `simulate` de novo e cifra o segredo para cada id em `added`. Essa lista não é comparada com a do resumo que o usuário confirmou (`SimulateShare`, mostrada em `ShareViewModel.review`). A recifragem da edição também segue a lista do servidor (`secretsForAll`, `:793-815`), e as chaves públicas vêm de `/users.json` e só são conferidas contra a impressão que o próprio servidor anuncia (`encryptFor`, `:781`).

Consequência: um servidor comprometido pode incluir um usuário a mais na segunda simulação, ou trocar a chave pública de alguém, e receber a senha cifrada para uma chave que ele controla. F5-05 promete mostrar "exatamente quem ganha acesso", e essa promessa não vale contra esse servidor.

A extensão oficial confia no servidor do mesmo jeito (helper `ShareResource`). Por isso o achado é baixa: é o mesmo risco de modelo do B3 da Fase 4, agora do lado da confidencialidade.

**Recomendação:**
- **dev-core:**
  - `ShareResource` recebe os ids confirmados (por exemplo, `shareResource(id, changes, confirmedAdded)`), ou recalcula e compara. Se a segunda simulação trouxer alguém fora do conjunto confirmado, devolve um erro como "o acesso mudou desde a simulação; revise", sem gravar.
  - Custo baixo, e fecha também a corrida com mudança de membros de um grupo.
- **Orquestrador:** registrar no CONTRATO 8.5 e no `SECURITY.md` futuro que "o servidor distribui as chaves públicas; o app não fixa as chaves dos outros usuários".
- **Opcional (sem fase):** guardar no cofre as impressões das chaves dos usuários já vistos (TOFU) e avisar quando uma mudar.

### B2 · baixa · Segredo decifrado na escrita sem amarrar ao item e à conta
- `mySecret` (`core/phase5.go:680-688`) aceita segredo com `resource_id` ou `user_id` vazio.
- `ShareResource` busca `/secrets/resource/{id}.json` e decifra sem conferir `sec.ResourceID == id` nem `sec.UserID == me` (`:1641-1648`).

O segredo OpenPGP não leva o id do item (B3 da Fase 4). Um servidor comprometido pode, então, entregar o segredo do item X ao editar só as notas do item Y. O núcleo recifra a senha de X, com as notas novas, para todos os que têm acesso a Y. No compartilhar, ela vai para as pessoas novas.

A conferência dos campos não impede um servidor mentiroso, mas barra respostas inconsistentes e alinha o código com `fetchItem` da Fase 4.

**Recomendação (dev-core):**
- Exigir `ResourceID` e `UserID` não vazios e iguais ao item e à conta, nos dois lugares.
- Registrar o resto junto com B1.

### B3 · baixa · "Sem resposta" gravado sem a chamada ter chegado ao núcleo
`PasswordWriteRules.kt:162-169`: qualquer `CancellationException` dentro de `block()` grava "Sem resposta". Isso inclui a espera pelo `Mutex` do `GoPassboltGateway`, que é dividido com as leituras: `totpCodes` da aba Códigos a cada período, `listResources`, `resourcePermissions` e a prévia TOTP.

A trava global só serializa as escritas de senha entre si. Se o app bloquear enquanto a escrita espera uma leitura (até 30 s), a atividade mostra "Sem resposta" para algo que nunca foi enviado. C28 e o B3 da Fase 3 pedem o contrário. Não há impacto de confidencialidade, só de prestação de contas.

**Recomendação (orquestrador / dev-android A):**
- O gateway sinaliza quando a chamada entrou no núcleo, por exemplo com um `onStarted` chamado dentro do `withLock`, ou com um `CompletableDeferred` no `call`.
- `runPasswordWrite` só grava "Sem resposta" se esse sinal veio. Sem o sinal, não grava nada.
- Teste na JVM com gateway falso que segura o mutex.

### B4 · baixa · "Colar link" deixa o segredo TOTP na área de transferência
`TotpEditorScreen.kt:210,380-386`: o link é lido e aplicado, mas o clip continua no sistema. O segredo TOTP fica disponível para qualquer app com foco e para o histórico do teclado (Gboard e Samsung) ou a área de transferência na nuvem.

`coerceToText` também abre o URI de um clip de conteúdo (`ContentResolver`), o que é desnecessário para um link.

**Recomendação (dev-android B):**
- Ler só `item.text`.
- Depois de um link `otpauth://totp` válido, limpar a área de transferência (`clearPrimaryClip`, API 28+) se o clip ainda for o mesmo (o app está em foco e pode ler), com o aviso "Link lido. A área de transferência foi limpa."
- No roteiro de aceite (passo 12), lembrar o usuário de que o histórico do teclado pode ter guardado o link copiado.

### B5 · baixa · Notas com teclado de texto sem "sem sugestões"
`PasswordFormScreen.kt:383` passa `KeyboardType.Text` para as notas. Em `SecretTextField.kt:120-124`, `autoCorrectEnabled = false` só tira `TYPE_TEXT_FLAG_AUTO_CORRECT` e não acrescenta `TYPE_TEXT_FLAG_NO_SUGGESTIONS`. Assim, o teclado mostra sugestões enquanto as notas são digitadas, com o campo visível.

Teclados que ignoram `IME_FLAG_NO_PERSONALIZED_LEARNING` (há relatos com versões do Samsung Keyboard) podem aprender palavras das notas. C24 pede "sem sugestões nem aprendizado".

**Recomendação (dev-seguranca-app):**
- No interceptor do `SecretTextField` (não no `NoPersonalizedLearning` geral), acrescentar `outAttributes.inputType |= InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS` quando a classe for texto.
- Conferir no aparelho (passo 5, incluindo as notas).

### B6 · baixa · Segredo do formulário sobrevive à saída da tela durante o envio
`PasswordFormViewModel.kt:645-649`: `discard()` não faz nada com `submitting`, e `FormLeaveEffect` (`PasswordFormScreen.kt:557-562`) só chama `discard()`.

Se a tela sair durante o envio e a escrita falhar, `password`, `notes` e o TOTP ficam no ViewModel do store até o bloqueio ou o logoff. A tela sai assim quando:
- o usuário troca de aba;
- o modo é desligado em outra tela, e `dropWriteScreens` tira a rota.

Reabrir o mesmo formulário mostra os valores antigos: `startNew` volta cedo com `s.mode == mode && s.ready` (`:176`), e `bindEdit` também (`:194`). C24 diz que o valor é descartado "ao sair da tela". O bloqueio continua limpando tudo, porque o store é destruído.

**Recomendação (dev-android A):**
- `discard()` durante o envio marca `discardWhenDone`.
- Ao fim de `send()`, com qualquer resultado, se a marca estiver ligada, `discardAll()`.
- Teste na JVM: sair durante o envio com falha não deixa texto nos `TextFieldState`.

### B7 · baixa · Trava da própria conta não cobre o acesso por grupo
- **Núcleo:** `sharePlan` (`core/phase5.go:1476-1481`) só barra mudança na permissão **direta** da conta.
- **Interface:** `shareRowsOf` só marca `self` em linha de usuário.

Se a conta tem acesso, ou é dona, só pelo grupo G e o usuário remove ou rebaixa G, ele perde o acesso ou o nível sem a trava da decisão 7. Se ainda houver outro dono, `NO_OWNER` não dispara. O resumo mostra o próprio usuário em "Perdem acesso", mas nada impede confirmar. A seção 8 pede "bloquear ação sobre a própria conta".

**Recomendação:**
- **dev-core:** em `SimulateShare` e `ShareResource`, se `removed` contiver `s.me`, devolver `SELF_ACTION` sem gravar.
- **Rebaixamento pelo grupo:** reler o item e conferir que `permission` não cai. Ou aceitar o rebaixamento e registrar a decisão.
- **dev-android B:** quando a conta estiver em `removed`, mostrar o aviso no resumo.

### B8 · baixa · Pânico depois do envio e leituras sem `recover`
1. **Pânico depois do envio:** `recoverWrite` (`core/phase5.go:634-638`) troca qualquer pânico por `INVALID_INPUT` "operação interrompida". Se o pânico acontece depois de `send` (por exemplo, em `itemView`/`viewResource` ao processar a releitura), a escrita aconteceu, mas o app diz "Falha" e a atividade grava `FAILED`. Isso contraria C12, que pede "pode ou não ter sido feita".
2. **Leituras sem `recover`:** `TotpInfo`, `MetadataKeyInfo`, `TotpPreview` e `TrustMetadataKey` não têm `recover`. O gomobile não converte pânico em exceção, então dados malformados do servidor derrubam o app (negação de serviço local).

**Recomendação (dev-core):**
- Marcar `sent := true` depois de cada `send` bem-sucedido. Se o pânico vier depois disso, devolver um erro que o `CoreError.kt` classifique como `UNREACHABLE` (ou um código próprio com o texto "pode ou não ter sido feita").
- Pôr `defer recoverWrite(&err)` (ou um `recoverRead`) nas quatro funções.

## Observações (não são achados)

1. **Arquivo da impressão adulterado ou corrompido:**
   - O que acontece: `MetadataKeyStore.read` apaga o arquivo e devolve "não confirmada" (`MetadataKeyTrust.kt:91-112`). A próxima escrita mostra o diálogo de primeiro uso, que confia **sem** a digital.
   - Avaliação: aceitável, porque alterar o arquivo exige escrever no armazenamento privado do app (root). Transitório do Keystore vira `Failed`, que bloqueia.
   - Sugestão: avisar "A confirmação anterior da chave de metadados foi perdida" quando o arquivo existia e foi descartado.
2. **Servidor sem chave de metadados (só v4):**
   - O que acontece: `ensureTrusted` devolve `Unavailable` e bloqueia criar e editar, embora o núcleo grave v4 sem chave de metadados. Também bloqueia editar item pessoal com chave pessoal.
   - Avaliação: é falha fechada (segura), mas contraria P6 ("v4 só se o servidor não permitir v5").
   - Decisão do orquestrador: chamar o gate só quando a escrita cifra com a chave compartilhada (o núcleo já recusa sozinho).
3. **Item pessoal (`user_key`) com chave pessoal proibida:** editar passa os metadados para a chave compartilhada (`core/phase5.go:1164-1172`), que o servidor também guarda (`zero_knowledge_key_share=false`). É regra do servidor e vale registrar no CONTRATO 10.8.
4. **Árvore de dependências:** a conferência foi feita pelos metadados do cache. Sugestão: ligar o *dependency locking* do Gradle, ou rodar uma vez `:app:dependencies --configuration releaseRuntimeClasspath` e confirmar que não há `com.google.android.gms`. O `camera-view` puxa `camera-video` e `media3-muxer` (código de gravação de vídeo que o app não usa). Isso não é risco de rede, mas aumenta o código embarcado.
5. **Sugestões do link e do QR:** `issuer` e conta preenchem Nome e Usuário sem filtrar caracteres de formatação. A leitura já limpa esses caracteres na exibição (correção do B5 da Fase 4), mas o servidor recebe o texto como veio. Sugestão: aplicar a mesma limpeza de `data/Resource.kt` às sugestões.

## Pendências no aparelho (aceite da Fase 5)

1. Com a câmera aberta, uma captura ou gravação de tela sai preta (prévia em `SurfaceView` dentro da janela com `FLAG_SECURE`). Se não sair, usar `PreviewView.ImplementationMode.COMPATIBLE`.
2. O diálogo de permissão da câmera não dispara o bloqueio, e "Abrir configurações do app" volta sem pedir a digital dentro da tolerância.
3. Home com a câmera aberta: a câmera fecha (o indicador verde some) e o formulário some no bloqueio (passo 16).
4. Teclado (passo 5): senha, notas e segredo TOTP sem sugestões nem aprendizado, no Gboard e no Samsung Keyboard (B5).
5. Depois de "Colar link": o que fica na área de transferência e no histórico do teclado (B4).
6. Registro de chamadas (passo 20): só `{id}` nas rotas novas.

## Herdado
B5 e B8 da Fase 3, B4 da Fase 4 e a revisão por outra pessoa antes do primeiro release (seção 15).

## Correções (orquestrador, 27/12/2026)
- **B1 corrigido (dev-core):** a sessão guarda o último `simulateShare` (item, mudanças, quem ganha e quem perde acesso); `shareResource` só grava se a simulação final for igual, senão `INVALID_INPUT` "o compartilhamento mudou; revise de novo".
- **B2 corrigido (dev-core):** segredo usado na escrita exige `resource_id` e `user_id` iguais ao item e à conta; senão `DECRYPT_FAILED`.
- **B4 corrigido (dev-android B):** "Colar link" lê só `item.text` e limpa a área de transferência depois de um link TOTP válido, se o clip ainda for o lido.
- **B5 corrigido (dev-seguranca-app):** `TYPE_TEXT_FLAG_NO_SUGGESTIONS` e sem autocorreção em todos os modos do campo secreto.
- **B6 corrigido (dev-android A):** sair durante o envio marca o descarte; ao fim do envio, qualquer resultado, senha, notas e TOTP são apagados.
- **B7 corrigido (dev-core):** `SELF_ACTION` quando a própria conta aparece em `removed` (inclusive acesso só por grupo).
- **B8 corrigido (dev-core + orquestrador):** `recover` também nas leituras novas; pânico depois do envio devolve `UNREACHABLE:` explícito ("pode ou não ter sido feita").
- **B3 aceito por ora:** mesmo caso do B3 da Fase 3 (fila do gateway compartilhada com leituras); a trava global de escrita reduz o caso. Fica para corrigir com um sinal do gateway de "entrou no núcleo".
- **Observação 2 (servidor só v4):** mantido o bloqueio de criar e editar sem chave de metadados; o servidor do usuário é 5.10 com metadados.
- Verificação final: `go test` OK, 833 testes JVM sem falhas, lint sem erros, `.aar` regerado.

## Complemento: pastas (F5-18)

Revisão de 27/12/2026, contra a seção 8 da especificação, o CONTRATO 10.9 e 11.8 e o BACKLOG F5-18. Só leitura de código e testes locais. Nenhum acesso a servidor real, e o Docker não foi usado nesta revisão.

### Resultado
**Nenhum achado grave. A entrega não fica bloqueada.** Há dois achados de gravidade baixa, os dois sobre a mesma coisa: depois de uma resposta incerta, tocar em "Criar" de novo pode criar uma pasta duplicada. Não há risco de vazamento nem de escrita fora das regras.

### Escopo revisado
- **Núcleo:** `core/phase5_folders.go`, `core/phase5_folders_test.go` e o subteste `pastas` de `core/fase5_e2e_test.go` (`f5Folders`, linhas 595 em diante). Também as funções de `core/phase5.go` que eles usam: `send`, `errorNames`, `folderLevel`, `withWriteTrack`/`recoverWrite`.
- **App:**
  - `ui/passwords/FolderActionsViewModel.kt`, `FolderWriteUi.kt`, `PasswordWriteRules.kt` (`runLoggedWrite`, `runFolderWrite`, `folderListActions`, `validateFolderName`), `PasswordsScreen.kt` (ligação), `PasswordFormScreen.kt`/`PasswordSheets.kt` ("Raiz (só você)"), `PasswordTexts.kt`, `strings_passwords.xml`.
  - `data/PassboltGateway.kt`, `GoPassboltGateway.kt`, `Resource.kt` (`parseFolder`).
  - `security/FolderActivity.kt`, `ActivityLog.kt` (`ActivityTarget.FOLDER`), `ActivityRules.kt` (`sanitize`, `targetType`), `ui/main/ActivityRules.kt`.
- **Verificações rodadas:**
  - `go vet ./...` sem avisos.
  - `go test -run Folder ./...` OK: 10 testes `TestPhase5Folders*` e `TestPhase4ListFolders`.
  - `FolderActionsViewModelTest` (24 testes), `PasswordWriteRulesTest` e `security.*` (inclui `FolderActivityTest`) passam. Ver a observação 4 sobre um teste estatístico de outra área.
  - A busca no Git pelo nome da empresa sai vazia. `local.properties` e `test/e2e/.env` estão ignorados e não versionados.
  - O complemento não traz dependência nova: o núcleo usa só a biblioteca padrão e o `go-passbolt` que já estava, e o Gradle não mudou por causa dele.

### Conferência dos pontos pedidos
1. **Só escreve com "Permitir alterações" ligado, com C28 logo antes:**
   - Sem o modo, `deps.writes == null`. Nesse caso `folderUi` fica nulo e não aparecem "Nova pasta", "Renomear" nem o diálogo (`PasswordsScreen.kt:146-160`, `PasswordsScreen.kt:281-293`). Desligar o modo com o diálogo aberto o descarta (`PasswordsScreen.kt:129`).
   - `runLoggedWrite` lê `env.enabled()` imediatamente antes do gateway e devolve `Refused` sem chamada nem atividade (`PasswordWriteRules.kt:173`). Essa leitura é ao vivo, de `writesVm.enabled.value` (`MainShell.kt:339`).
   - No núcleo, `begin(true)` devolve `READ_ONLY` (`phase5_folders.go:127`, `phase5_folders.go:183`).
2. **Trava global de escrita:**
   - O ViewModel pega `PasswordWriteLock.Global` antes de lançar a escrita (`FolderActionsViewModel.kt:116`) e a solta no `finally` (`FolderActionsViewModel.kt:147-149`).
   - Os botões ficam desabilitados enquanto houver qualquer escrita de senha ou pasta (`FolderWriteUi.kt:223`, `FolderWriteUi.kt:256`).
   - `writeEnv()` usa a trava global (`PasswordWriteRules.kt:75`). O teste é `umaEscritaPorVezNoApp`.
3. **Nome digitado fora de erro, log, registro de chamadas e SavedState:**
   - **Erros do núcleo:** os textos são fixos (`phase5_folders.go:31-39`, `phase5_folders.go:97-117`). Num 400, só entram chaves no formato de nome de campo (`fieldNameRe`, que não aceita espaço). Qualquer chave igual ao nome digitado sai da lista (`phase5_folders.go:107`).
   - **Registro de chamadas:** guarda só método, caminho com `{id}` e status. É conferido no `httptest` (`TestPhase5FoldersRegistroDeChamadas`) e no Docker (`fase5_e2e_test.go:734`, que procura UUID, query ou "PG5").
   - **Memória:** o nome fica no `StateFlow` do ViewModel, no store da área logada, sem `SavedStateHandle` nem `rememberSaveable`. Os `toString` mostram só o tamanho do nome (`FolderActionsViewModel.kt:42`, `FolderActionsViewModel.kt:59`).
   - **Log e teclado:** nenhum `Log`/`println` nos arquivos novos. O campo tem `NoPersonalizedLearning` e autocorreção desligada (`FolderWriteUi.kt:242-255`).
4. **Atividade:**
   - `FolderActivity.entry` só aceita ações de alvo `FOLDER` e grava `targetEmail = ""` (`FolderActivity.kt:24`, `FolderActivity.kt:32`). O saneamento zera o e-mail de todo alvo que não é usuário (`security/ActivityRules.kt`, `sanitize`).
   - O resultado guarda só o nome do `ErrorKind` (`PasswordWriteRules.kt:410-411`), nunca texto do servidor.
   - O nome da pasta entra como alvo e no detalhe ("em <mãe>", "<antigo> → <novo>"). Isso é o previsto em 11.8: o registro fica cifrado no Keystore (`ActivityLog.kt:76-91`). Um campo com `otpauth:` é descartado.
   - No CSV, a coluna `tipo_alvo` vale `pasta`.
5. **Permissões:**
   - **Criar:** na raiz, sempre. Dentro de pasta, só com "pode editar" ou "dono"; nível desconhecido não libera (`PasswordWriteRules.kt:347`, `PasswordWriteRules.kt:362-368`). O núcleo confere de novo com `folderLevel` antes do POST (`phase5_folders.go:150-160`): mãe que a conta não vê dá `RESOURCE_GONE`, e menos que "pode editar" dá `PERMISSION_DENIED`.
   - **Renomear:** exige "pode editar" ou "dono" e pasta legível, no app (`PasswordWriteRules.kt:367`, `FolderActionsViewModel.kt:78`) e no núcleo, que relê a pasta antes do PUT (`phase5_folders.go:199-205`).
   - **Servidor:** pelo e2e no Docker, ele também recusa nos dois casos: 400 `has_folder_access` ao criar e 403 ao renomear. Os dois viram `PERMISSION_DENIED`.
6. **A pasta nova fica só da conta:**
   - O POST manda só `name` e `folder_parent_id`, sem permissões (`phase5_folders.go:164`).
   - O e2e confere um único dono na raiz e dentro de uma pasta compartilhada com grupo, e que o membro do grupo não vê a pasta nova (`fase5_e2e_test.go:622-652`). O resultado do Docker está registrado no CONTRATO 10.9 e **não foi reexecutado nesta revisão**.
   - O diálogo avisa "A pasta nova fica só sua" (`FolderWriteUi.kt:264-270`). Nova senha mostra "Raiz (só você)" (`PasswordFormScreen.kt:238`, `PasswordFormScreen.kt:489`), e Mover continua com "Raiz (sem pasta)" (`PasswordSheets.kt:203-204`).
7. **Sem caminho para pasta v5 com dado errado:**
   - O núcleo só cria pasta v4: manda o nome em claro, nunca `metadata`. Se o servidor proíbe v4, recusa antes do POST (`phase5_folders.go:146-148`).
   - Renomear recusa pasta com `metadata` (`phase5_folders.go:206-208`), mesmo que o app a mostrasse legível. Pasta v5 relida sai sem nome e como `unreadable` (`phase5_folders.go:77-79`).
   - Criar pasta v4 dentro de uma pasta v5 é permitido pelo servidor e não grava dado cifrado incorreto.
8. **UNREACHABLE sem repetir a escrita:**
   - Nada é repetido sozinho. Sem resposta, o núcleo devolve o erro como veio. Um pânico depois do envio vira `UNREACHABLE:` (`recoverWrite`). O app grava "Sem resposta", recarrega a lista e mantém o diálogo com o texto "pode ou não ter sido feita" (`PasswordWriteRules.kt:189-191`, `PasswordTexts.kt:72`).
   - Bloqueio durante o envio grava `UNREACHABLE` e solta a trava (`PasswordWriteRules.kt:180-184`).
   - Ressalva: o usuário pode repetir à mão. Ver os achados P1 e P2.
9. **Dado da empresa:** nenhum. Os testes usam "PG5…", `example.com` e UUIDs fictícios. O e2e só aceita `PB_URL` em loopback (`fase5_e2e_test.go:119-125`).
10. **Seção 8 da especificação:** o complemento não mexe em manifesto, rede, backup, `FLAG_SECURE` nem bloqueio. Não abre endpoint novo além de `/folders.json` e `/folders/{id}.json`, no mesmo servidor configurado. Não traz `TrustManager` nem telemetria.

### Achados

#### P1 · baixa · Resposta ilegível depois de um POST aceito aparece como erro comum
- **Onde:**
  - `core/phase5_folders.go:164-169`, com `core/phase5.go:563-564`.
  - No app: `PasswordWriteRules.kt:189-194` e `FolderActionsViewModel.kt:143`.
- **O que acontece:** se o servidor aceita o `POST /folders.json` e devolve um corpo que não decodifica, ou sem `id` válido, o núcleo devolve `errFormat`, que não tem código. O app classifica como `UNKNOWN`, sem dizer "pode ou não ter sido feita", e não recarrega a lista. O diálogo continua aberto com "Criar" habilitado.
- **Risco:** um novo toque pode criar uma segunda pasta com o mesmo nome. A lista não foi recarregada, então a checagem local de nome repetido não percebe. É o mesmo padrão de `CreateResource` (`core/phase5.go:987-992`), herdado das escritas de senha. Não vaza nada.
- **Recomendação:** quando o `send` já foi feito, trocar `errFormat` por `errMaybeDone` (`UNREACHABLE:`), em `CreateFolder` e também em `CreateResource`/`UpdateResource`, para o app recarregar e mostrar "pode ou não ter sido feita".

#### P2 · baixa · "Criar" de novo antes da recarga terminar, depois de UNREACHABLE
- **Onde:** `FolderActionsViewModel.kt:136-144` e `FolderWriteUi.kt:223`.
- **O que acontece:** depois de `UNREACHABLE`, o diálogo fica aberto com `running = false` e o botão habilitado. A recarga pedida por `runLoggedWrite` corre em paralelo.
- **Risco:** se a primeira criação chegou ao servidor e o usuário toca "Criar" antes de a lista voltar, a checagem de nome repetido usa a árvore antiga e uma segunda pasta é criada. O Passbolt aceita nomes repetidos. O efeito é só a duplicata, que se limpa pela web.
- **Recomendação:** para `CREATE` com `UNREACHABLE`, fechar o diálogo e avisar, ou manter "Criar" desabilitado até a recarga terminar. Assim a checagem de nome repetido roda com a lista nova. Renomear repetido não tem esse risco, porque grava o mesmo nome.

### Observações (não são achados)
1. **Comentário de `discard()` diferente da ligação:** o comentário diz "Modo desligado ou saiu da aba" (`FolderActionsViewModel.kt:161`), mas a função só é chamada quando o modo desliga (`PasswordsScreen.kt:129`). Ao voltar para a aba, o diálogo reaparece com o nome digitado. O nome de pasta não é segredo, e o store some no bloqueio e no logoff. Basta corrigir o comentário ou ligar `discard()` na saída da aba.
2. **Fallback que não acontece hoje:** `folderListActions` libera criar quando a pasta aberta não está na árvore (`PasswordWriteRules.kt:365`). Hoje isso não ocorre, porque `buildListView` já troca uma pasta inexistente pela raiz (`PasswordRules.kt:251`). Mesmo que ocorresse, o núcleo responderia `RESOURCE_GONE`. Sugestão: devolver `NONE` nesse ramo, para falhar fechado.
3. **`folderLevel` não confere o id devolvido:** diferente de `folder()` (`phase5_folders.go:57`), `folderLevel` não compara o id que voltou com o pedido (`core/phase5.go:729-741`). O servidor busca pelo id do caminho, então o impacto prático é nulo. Vale alinhar.
4. **Fora do escopo, teste instável:** `PasswordGeneratorTest.distribuicaoProximaDaUniforme` (`PasswordGeneratorTest.kt:117`) falhou em 2 de 3 execuções do Gradle nesta revisão, com um dígito acima de +15% da média.
   - Medi o gerador compilado direto na JVM: 10 rodadas de 3.125 senhas de 64 caracteres, nenhuma fora da faixa. O maior dígito ficou entre 2.338 e 2.409, para um esperado de cerca de 2.307. Não há sinal de viés no gerador.
   - A tolerância de 15% sobre a média global deixa só cerca de 3σ de folga para os dígitos, que o sorteio garantido de um por classe já põe 8% acima da média. A falha intermitente em 2 de 3 rodadas não foi explicada e merece olhar do agente de testes.
   - Sugestão: comparar cada classe com o seu próprio esperado, `n·(1/|classe| + (L−k)/|alfabeto|)`, em vez da média global.

### Correções do complemento (orquestrador, 27/12/2026)
- **P1:** escrita aceita pelo servidor com resposta ilegível (corpo fora do formato ou sem `id`) agora devolve `UNREACHABLE:` ("pode ou não ter sido feita"), em `send` (`core/phase5.go`) para todas as escritas e no `CreateResource`/`CreateFolder`. Teste `TestPhase5FoldersRespostaIlegivelDepoisDoEnvio`.
- **P2:** `UNREACHABLE` ao criar ou renomear pasta fecha o diálogo e descarta o nome; a tela avisa "Sem resposta do servidor. A alteração pode ou não ter sido feita. Confira na lista." (`FolderWriteState.uncertain`). Não há mais "Criar" à mão para repetir.
- **Observação 1:** comentário de `discard()` corrigido.
- **Observação 2:** pasta aberta fora da árvore não mostra ações (falha fechada).
- **Atividade:** motivos de falha de pasta dizem "sem permissão na pasta" e "pasta excluída ou sem acesso".
- **Observação 4:** `PasswordGeneratorTest.distribuicaoProximaDaUniforme` estabilizado pelo agente de testes (esperado por classe).
- Verificação: `go test` ok; app com 880 testes, 0 falhas; lint 0 erros; busca no Git pelo nome da empresa vazia.
