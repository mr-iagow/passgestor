# Revisão de segurança · Fase 1 (F1-08)

Data: 27/12/2026 · Revisor: agente `seguranca` · Base: árvore de trabalho não versionada (`git status`), commit base `6b5589f`.

## Resultado

**Nenhum achado grave. A Fase 1 não está bloqueada pela segurança.**
Há 3 achados de gravidade média (corrigir antes da Fase 2, quando a chave e a impressão digital passam a ser gravadas) e 8 de gravidade baixa.

| # | Gravidade | Resumo |
|---|---|---|
| M1 | média | A impressão digital conferida não é a da chave usada na verificação do servidor (o núcleo busca a chave duas vezes) |
| M2 | média | `http://localhost`/loopback aceito no app de produção; a `network_security_config` não vale para o Go |
| M3 | média | Dado da empresa (URL do Passbolt) em `docs/ESPECIFICACAO.md`, que vai entrar no histórico do Git |
| B1 | baixa | Corridas curtas no `GoPassboltGateway` (gen lida tarde; check-then-set não atômico) |
| B2 | baixa | Chave privada aberta no Go não é apagada em sessões que não fizeram logout com sucesso |
| B3 | baixa | Go lê a loja de CAs própria (`/system/etc/security/cacerts`): ignora APEX do Android 14+ e CAs desativadas |
| B4 | baixa | Possível oferta de autofill para salvar a passphrase no gerenciador de senhas (conferir no aparelho) |
| B5 | baixa | Logout só no `onDestroy` com `isFinishing` |
| B6 | baixa | `.gitignore` incompleto (`settings.local.json`, `*.gpg`, `*.p12`, `.env`) |
| B7 | baixa | `go.mod` desarrumado (`go mod tidy -diff` acusa diferença) |
| B8 | baixa | Wrapper do Gradle: conferir o hash do `gradle-wrapper.jar` com o oficial; sem verificação de dependências do Gradle |

## Escopo revisado

- Núcleo Go: `core/core.go`, `core/users.go`, `core/unit_test.go`, `core/e2e_test.go`, `core/mfa_e2e_test.go`, `core/go.mod`, `core/go.sum`; código da `go-passbolt` v0.8.5 em uso (`api/client.go`, `api/auth.go`, `api/verify.go`) e o redirecionamento de stdout/stderr do `x/mobile`.
- `scripts/build-core.ps1`, `app/libs/core.aar` (conteúdo e manifesto).
- `app/build.gradle.kts`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties`, `app/proguard-rules.pro`.
- `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/data_extraction_rules.xml`, `app/src/main/res/xml/network_security_config.xml`, `res/values/strings.xml`, `res/values/themes.xml`.
- `app/src/main/java/app/passgestor/**`: `MainActivity`, `PassGestorApp`, `data/*`, `security/*`, `ui/**`.
- `.gitignore`, `local.properties`, `licenses/`, `app/src/main/res/font/`.
- Comandos (somente leitura): `go list -m all`, `go list -deps` (GOOS=android), `go mod verify` (todos verificados), `go mod tidy -diff`, `go vet ./...` (sem avisos), `git check-ignore`, buscas com grep. Gradle não foi executado.

## Respostas aos 8 pontos

### 1. Segredos em log, `toString`, exceção, Bundle, Intent, arquivo ou backup
**Nenhum caminho encontrado.**
- Nenhum `Log.*`, `println`, `printStackTrace`, `rememberSaveable`, `SavedStateHandle`, `Intent`/`putExtra`, `SharedPreferences`, `DataStore`, arquivo ou área de transferência em `app/src/main/java`.
- `LoginUiState.toString` mascara passphrase e código MFA (`ui/login/LoginState.kt:59-62`); `KeyFileResult.Ok.toString` não mostra a chave (`security/KeyFileReader.kt:13-15`); a chave fica fora do estado observável (`LoginViewModel.kt:40`).
- Campo da passphrase usa `remember { TextFieldState(...) }`, não `rememberSaveable` (`LoginScreens.kt:84`), e `OutlinedSecureTextField` (sem copiar/revelar).
- `KeyFileReader` zera buffers e não propaga mensagem de exceção (`KeyFileReader.kt:50-62`, `106-108`); não toma permissão persistente do URI.
- `CoreException` carrega só o texto do núcleo/servidor; mensagens da `go-passbolt` no login não incluem token, cookie, chave ou passphrase (`api/auth.go`, `api/verify.go`). Cookie de sessão e cookie MFA ficam só dentro do cliente Go, nunca chegam ao Kotlin.
- Go: `api.Client.Debug` (que imprimiria corpo de requisição, token decifrado e cookies) fica desligado; o núcleo nunca o liga. Atenção: no Android o `x/mobile` redireciona stdout/stderr do Go para o logcat (tag `GoLog`), então **nunca ligar `Debug`** nem usar `fmt.Print` no núcleo. `gopenpgp` `PrintFingerprints` não é chamado.
- Backup: `allowBackup=false`, `fullBackupContent=false` e regras de extração excluindo tudo (ver ponto 5). Nada é gravado no aparelho na Fase 1.
- Ressalva: B4 (autofill).

### 2. Vida útil dos segredos em memória
- **Após login:** gateway zera referência a chave e passphrase (`GoPassboltGateway.kt:68-70`); ViewModel zera `armoredKey` e recria o estado sem passphrase/MFA (`LoginViewModel.kt:179-185`); o `TextFieldState` sai da composição. OK.
- **`clear()` / `onBackToSetup` / falha:** gateway descarta tudo e incrementa a geração (`GoPassboltGateway.kt:97-107`). O ViewModel mantém chave e passphrase do formulário para o usuário tentar de novo (`LoginViewModel.kt:130-134`, `202-213`). Aceitável na Fase 1 (só memória).
- **Sessão expirada / sair:** `onSessionEnded` apaga `armoredKey`, reinicia o estado mantendo só a URL e chama `gateway.clear()` (`LoginViewModel.kt:137-146`); `UsersViewModel` chama `clear()` no 401/403 (`UsersViewModel.kt:110-112`) e `logout()` no Sair. OK.
- **Tentativa cancelada:** se o usuário volta durante o login, a sessão nova é encerrada e descartada pelo controle de geração (`GoPassboltGateway.kt:62-66`). Há janelas curtas de corrida (B1), sem persistência nem vazamento para fora do processo.
- Limitações (B2): strings Kotlin/Go são imutáveis e não podem ser zeradas; a chave aberta no Go só é zerada pela `go-passbolt` quando o `Logout` HTTP dá certo; sessões de sonda (`prepare`) e tentativas com MFA pendente dependem do GC.

### 3. TLS
- O cliente Go usa `&http.Client{Timeout: 30s}` sem `Transport` próprio (`core/core.go:61`): `http.DefaultTransport`, validação padrão de cadeia e nome, TLS ≥ 1.2. Nenhum `InsecureSkipVerify`/`TLSClientConfig` no núcleo nem na `go-passbolt`. A `go-passbolt` recusa redirecionamento para outro host/esquema (`api/client.go`, `CheckRedirect`). O app trata erro de certificado sem opção de ignorar (`CoreError.kt:60`, `strings.xml:82`). **Atende à seção 8.4.**
- A `network_security_config` **não se aplica** ao tráfego (todo ele sai do Go). O Go no Android lê `/system/etc/security/cacerts` (e um diretório legado de CAs do usuário, `/data/misc/keychain/certs-added`, que não existe nos Android atuais). Consequências em B3.
- `http://localhost`: ver M2. Abuso possível exige que o usuário digite um endereço loopback e que haja um app malicioso escutando a porta no celular; o servidor falso passaria pela conferência de impressão digital (TOFU, o usuário confirma a do impostor) e receberia o código MFA. A chave e a passphrase **não** são enviadas ao servidor no protocolo GPGAuth.

### 4. Impressão digital do servidor (TOFU)
- Fluxo da Fase 1 correto em linhas gerais: `prepare` busca a impressão digital sem autenticar, a tela mostra os 40 hex agrupados, o usuário confirma, e o `login` exige igualdade com a confirmada (`core/core.go:96-98`) antes de `SetupServerVerification` e do login. MFA e nova tentativa reaproveitam a mesma impressão digital confirmada (`LoginViewModel.kt:109`, `121-122`).
- Problema M1: a chave comparada e a chave usada no desafio são buscadas em requisições diferentes.
- Risco da Fase 1: a cada entrada o usuário confirma de novo (nada é guardado), o que acostuma a apertar "Confere" sem comparar. A tela não diz onde achar a impressão digital no Passbolt.
- Recomendações para a Fase 2 em "Pendências".

### 5. Manifesto
- `allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules` excluindo `root`, `file`, `database`, `sharedpref`, `external` em `cloud-backup` e `device-transfer`. OK.
- `usesCleartextTraffic="false"` e NSC com `cleartextTrafficPermitted="false"` e só CAs do sistema. OK para Java, sem efeito no Go (M2, B3).
- Única permissão: `INTERNET`. Única atividade exportada é a de entrada (`exported="true"` obrigatório para LAUNCHER) e não lê extras do `Intent`. O `core.aar` não adiciona permissões nem componentes.
- `FLAG_SECURE` aplicado em `onCreate` depois de `super.onCreate` e **antes** de `setContent` (`MainActivity.kt:19`); `setRecentsScreenshotEnabled(false)` no API 33+ (`SecureWindow.kt:25-27`). A janela inicial só mostra a cor de fundo do tema.
- Diálogos: o `AlertDialog` de Sair usa `DialogProperties` padrão (`SecureFlagPolicy.Inherit`) e nenhum código usa `SecureOff` ou `DialogProperties` próprios, então herdam o `FLAG_SECURE`. O seletor de documentos é outro app (mostra só arquivos) e o teclado é janela do IME, fora do alcance do `FLAG_SECURE`, o que é esperado.

### 6. Dependências
**Go** (`go list -m all` lista 78 módulos, a maioria do grafo de teste da `go-passbolt`, como testcontainers, otel, docker e testify, que não entram no binário). Módulos realmente ligados ao `core.aar` (`GOOS=android go list -deps`):

| Módulo | Versão | Licença | Rede |
|---|---|---|---|
| github.com/passbolt/go-passbolt | v0.8.5 (tag = commit `ba4566e`, confere com a seção 4) | MIT | só o servidor configurado |
| github.com/ProtonMail/gopenpgp/v3 | v3.5.2 | MIT | não |
| github.com/ProtonMail/go-crypto | v1.5.2 | BSD-3 | não |
| github.com/cloudflare/circl | v1.6.5 | BSD-3 | não |
| github.com/google/go-querystring | v1.2.0 | BSD-3 | não |
| github.com/google/uuid | v1.6.0 | BSD-3 | não |
| golang.org/x/crypto | v0.62.0 | BSD-3 | não |
| golang.org/x/sys | v0.51.0 | BSD-3 | não |
| golang.org/x/mobile (bind/seq, ferramenta `gomobile`/`gobind`) | v0.0.0-20261210021432-8278c22f72ca | BSD-3 | não |

- Ferramentas (`tool` no `go.mod`, não entram no app): `golang.org/x/mobile`, `x/mod` v0.44.0, `x/sync` v0.25.0, `x/tools` v0.54.0. O `gobind.exe` instalado é do mesmo pseudo-versão fixado (conferido com `go version -m`). `golang.org/x/telemetry` aparece no grafo via `x/tools`; não vai para o app.
- `go.sum` presente (40 linhas), `go mod verify`: "all modules verified"; `GOPROXY`/`GOSUMDB` padrão, sem `replace`, sem `GONOSUMDB`/`GOINSECURE`. Ressalva B7.
- `scripts/build-core.ps1`: `-trimpath`, `-ldflags=-s -w`, NDK fixado (29.0.14206865), roda `go test` antes. OK.

**Gradle** (`gradle/libs.versions.toml`, todas fixas, sem `+` nem faixas):

| Dependência | Versão | Licença | Rede em execução |
|---|---|---|---|
| AGP `com.android.application` | 9.5.3 | Apache-2.0 | não (build) |
| Kotlin Compose plugin | 2.4.21 | Apache-2.0 | não (build) |
| androidx.core:core-ktx | 1.20.0 | Apache-2.0 | não |
| androidx.activity:activity-compose | 1.13.1 | Apache-2.0 | não |
| androidx.lifecycle (viewmodel-compose, runtime-compose) | 2.11.1 | Apache-2.0 | não |
| androidx.compose:compose-bom (ui, ui-tooling-preview, material3) | 2026.12.00 | Apache-2.0 | não |
| androidx.compose.material:material-icons-core | 1.7.8 | Apache-2.0 | não |
| kotlinx-coroutines-android | 1.11.0 | Apache-2.0 | não |
| ui-tooling (só debug) | BOM | Apache-2.0 | não |
| junit (teste) | 4.13.2 | EPL-1.0 | não |
| kotlinx-coroutines-test (teste) | 1.11.0 | Apache-2.0 | não |
| org.json (teste) | 20261213 | domínio público | não |

- Nenhum Firebase, Play Services, analytics, crash reporter ou fonte baixável (fontes IBM Plex embutidas, OFL em `licenses/IBM-Plex-OFL.txt`). Sem telemetria (seção 8.5). Repositórios: `google()`, `mavenCentral()`, `gradlePluginPortal()` com `FAIL_ON_PROJECT_REPOS`.
- Wrapper: `distributionSha256Sum` presente (`gradle-wrapper.properties:3`) e `validateDistributionUrl=true`. Ver B8.

### 7. Repositório pronto para publicação
- o nome e a URL da empresa fora de `docs/` e `mockup/`: **nenhuma ocorrência** no código, testes, scripts, recursos ou agentes. Só em `local.properties` (caminho do SDK com o nome do usuário do Windows), que está ignorado.
- Dentro de `docs/`: `docs/ESPECIFICACAO.md:19` tem a URL da empresa (M3).
- Nenhum `.asc`, `.jks`, `.keystore`, `.p12`, `.pem`, `.key`, `.gpg` ou `.env` na árvore. Os testes geram chaves em tempo de execução; os blocos PGP no código são fictícios/truncados. E-mails só `@example.com`.
- `local.properties`, `app/libs/core.aar` e `app/libs/core-sources.jar` ignorados (`git check-ignore` confirmou). Ver B6.
- Imagens de `mockup/telas/` não foram inspecionadas visualmente (dados declarados fictícios): conferir antes de publicar.

### 8. Somente leitura
- `fresh.setReadOnly(true)` em toda sessão (`GoPassboltGateway.kt:60`), e o núcleo já começa em somente leitura (`core/core.go:65`).
- `PassboltGateway` só expõe `prepare`, `login`, `listUsers`, `logout`, `clear`; nenhuma chamada de escrita do núcleo é usada no app. A tela de usuários não tem ação de escrita (sem clique em linha, menu ou FAB; só busca, filtros, atualizar, tentar de novo e sair com confirmação).

## Achados

### M1 · média · Conferência da impressão digital não está ligada à chave usada na verificação
`core/core.go:92-100`. O `Login` busca a chave pública (`GetPublicKey`) e compara a impressão digital; depois `SetupServerVerification` faz **outro** `GET /auth/verify.json` e cifra o desafio com a chave dessa segunda resposta (`go-passbolt api/verify.go:24-35`). Um servidor impostor que já tenha passado pelo TLS (CA comprometida, CA instalada indevidamente, DNS e certificado válidos para outro domínio digitado) pode devolver a chave verdadeira na primeira resposta e a própria na segunda, passando pela fixação. Na Fase 1 o efeito é pequeno (a impressão digital confirmada também veio do mesmo canal), mas na Fase 2, quando ela for gravada, essa é a principal defesa contra servidor falso.
**Recomendação (dev-core):** buscar a chave uma vez, comparar e usar essa mesma chave no desafio: `key, fp, err := s.client.GetPublicKey(ctx)`; comparar `fp`; `enc, _ := s.client.EncryptMessageWithPublicKey(key, token)`; `s.client.VerifyServer(ctx, token, enc)` (ambas públicas). Adicionar teste unitário com servidor `httptest` que alterna a chave entre as duas chamadas.

### M2 · média · Loopback em HTTP aceito no APK; NSC não protege o tráfego do Go
`core/core.go:55` aceita `http://` para `localhost`, `127.0.0.0/8` e `::1`, e o app não faz validação própria. `usesCleartextTraffic="false"` (`AndroidManifest.xml:13`) e a NSC só valem para a pilha Java, não para o Go. Isso contraria a seção 8.4 ("Só HTTPS") no APK. Exploração: app malicioso escutando uma porta local e o usuário induzido a digitar `http://localhost:PORTA`; o impostor passa pelo TOFU e recebe o código MFA. A exceção é necessária só para os testes do núcleo (`core/unit_test.go:457`, e2e com Docker).
**Recomendação:** no app, recusar qualquer URL que não seja `https://` antes de chamar `prepare` (por exemplo, no `LoginViewModel.onVerify` ou no `GoPassboltGateway.prepare`), permitindo loopback só com `BuildConfig.DEBUG`, com teste unitário. Alternativa no núcleo: liberar loopback só para testes (função interna ou build tag), sem alterar a API exposta. Corrigir o comentário da NSC (`network_security_config.xml:2`), que hoje sugere proteger o tráfego do app.

### M3 · média · Dado da empresa na especificação que vai ser versionada
`docs/ESPECIFICACAO.md:19` (URL real do servidor; generalizada em 27/12/2026 antes do primeiro commit). A seção 15 exige "sem nenhum dado da empresa no código, histórico do Git". Depois do primeiro commit, só reescrevendo o histórico.
**Recomendação (orquestrador, antes do primeiro commit):** decidir se `docs/ESPECIFICACAO.md` vai para o Git; se for, trocar por um valor genérico (`https://pass.empresa.com`) ou mover os dados de ambiente para um arquivo local ignorado (ex.: `docs/AMBIENTE.local.md`). O mesmo cuidado vale para `docs/BACKLOG.md`, `LEIA-ME.md` e imagens de `mockup/telas/`.

### B1 · baixa · Corridas curtas no gateway
- `GoPassboltGateway.kt:37-38`: a geração é lida depois de `dropAll()`, já dentro do lock. Um `clear()` entre a entrada no lock e essa leitura (janela de microssegundos, por exemplo ao fechar o app durante "Verificar") deixa chave e passphrase guardadas no singleton do app.
- `GoPassboltGateway.kt:62-67`: a comparação da geração e a atribuição `session = fresh` não são atômicas em relação a `clear()`. Um `clear()` entre as duas deixa uma sessão autenticada no singleton depois de o usuário ter saído/voltado.
**Recomendação:** ler a geração na entrada de `prepare`/`login` (antes do `mutex`) e fazer "conferir geração + gravar campos" e `clear()` sob o mesmo `synchronized` (ou `AtomicReference` com o estado inteiro). Se a geração mudou, encerrar a sessão nova e descartar.

### B2 · baixa · Chave aberta no Go sem apagamento determinístico
- `core/core.go:145-154`: o comentário diz que `Logout` "apaga a chave da memória", mas a `go-passbolt` só zera a chave (`ClearPrivateParams`) quando a requisição de logout dá certo; sessões que nunca entraram (sonda de `prepare` em `GoPassboltGateway.kt:40`, tentativa com `MFA_REQUIRED`, erro) nunca chamam `Logout`. A chave aberta fica no heap do Go até o GC liberar o proxy Java.
- `MainActivity.kt:32-35`: o logout ao fechar não espera; se o processo morrer antes, a sessão expira no servidor (aceitável).
**Recomendação (Fase 2, dev-core):** acrescentar `Session.Close()` que apaga a chave mesmo sem rede (precisa de PR na `go-passbolt` para um método público de limpeza, ou o núcleo abrir a chave e guardar a referência para chamar `ClearPrivateParams`), e chamar em toda sessão descartada. Corrigir o comentário.

### B3 · baixa · Loja de certificados do Go diferente da do Android
O Go lê só `/system/etc/security/cacerts`. No Android 14+ (o Galaxy S25 Ultra) as CAs do sistema são atualizadas pelo módulo Conscrypt (`/apex/com.android.conscrypt/cacerts`) e a pasta `/system` pode ficar desatualizada: o Go pode continuar confiando em CA removida pelo Google e não reconhecer CA nova. CAs do sistema desativadas pelo usuário em Ajustes continuam valendo para o Go. A validação continua normal e sem desvio (8.4 atendido).
**Recomendação (Fase 2):** fazer o Go usar a mesma confiança do Android: no Kotlin, obter as CAs do `TrustManagerFactory`/`AndroidCAStore` e entregá-las ao núcleo, ou passar ao Go um verificador (`VerifyPeerCertificate` chamando de volta o `X509TrustManager` do Android, que respeita a NSC). Testar com o certificado real do servidor.

### B4 · baixa · Autofill pode oferecer salvar a passphrase
`LoginScreens.kt:224-237`: campo de senha do Compose com semântica de senha; serviços de autofill (Samsung Pass, Google) podem oferecer salvar a passphrase em cofre sincronizado na nuvem, contrariando a seção 18 ("só no celular").
**Recomendação:** conferir no aparelho. Se aparecer a oferta, excluir a janela do autofill (`window.decorView.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS` em `SecureWindow.apply`) ou marcar o campo como não autopreenchível.

### B5 · baixa · Encerramento da sessão só com `isFinishing`
`MainActivity.kt:32`. Se o sistema destruir a atividade sem estar finalizando nem trocando configuração, os ViewModels são descartados, mas a sessão continua no gateway (singleton) até o processo morrer. No Android 12+ o "Voltar" na tela inicial não finaliza a atividade: a sessão fica viva em segundo plano sem bloqueio (esperado na Fase 1).
**Recomendação:** usar `!isChangingConfigurations`. O bloqueio automático (F2-03) resolve o resto.

### B6 · baixa · `.gitignore` incompleto
`.gitignore:16-22` cobre `*.asc`, `*.jks`, `*.keystore`, `keystore.properties`, `*.pem`, `*.key`, mas não `*.gpg`, `*.pgp`, `*.p12`, `*.pfx`, `.env*`, nem `*.apk`/`*.aab` fora de `build/`.
**Recomendação:** acrescentar essas entradas.

### B7 · baixa · `go.mod` não arrumado
`core/go.mod:7`: `go mod tidy -diff` indica que `gopenpgp/v3` é dependência direta (usada nos testes), não `// indirect`. Sem efeito na segurança; deixa o CI de "tidy" falhar.
**Recomendação (dev-core):** `go mod tidy`.

### B8 · baixa · Integridade do build Gradle
O `distributionSha256Sum` está presente. O `gradle-wrapper.jar` versionado tem SHA-256 `621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8`: conferir com a lista oficial (gradle.org/release-checksums) ou usar a ação `gradle/actions/wrapper-validation` no CI. Não há `gradle/verification-metadata.xml`.
**Recomendação:** antes de publicar (Fase 5/6), ativar a verificação de dependências do Gradle. `proguard-rules.pro:6-10` remove só `Log.v/d/i`; hoje não há logs, mas incluir `w`/`e` evita surpresas de bibliotecas.

## Pendências para a Fase 2 (não cobradas como achado)

1. **Keystore + biometria (F2-01/F2-02):** chave e passphrase cifradas com chave AES/GCM do Android Keystore (`setUserAuthenticationRequired(true)`, `BIOMETRIC_STRONG`, `setInvalidatedByBiometricEnrollment(true)`, StrongBox quando houver); arquivo em `noBackupFilesDir`; nada em `SharedPreferences` em claro; lembrete de apagar o `.asc`.
2. **Bloqueio automático (F2-03):** ao ir para segundo plano e após inatividade, encerrar a sessão (`logout`), apagar a lista da memória e exigir biometria.
3. **Fixar a impressão digital do servidor:** só depois de corrigir M1. Gravar junto da URL (por servidor), cifrada/autenticada pelo Keystore para não ser trocada por quem tiver acesso aos arquivos do app; nas entradas seguintes **não** mostrar a tela de confirmação, e sim comparar em silêncio; em divergência, `SERVER_MISMATCH` sem opção de continuar e só aceitar nova chave pelo fluxo de reimportação, mostrando a antiga e a nova. Mostrar a impressão digital em Ajustes. Na primeira confirmação, dizer onde conferir (por exemplo, valor divulgado pelo administrador do Passbolt) e considerar pedir a digitação dos últimos 8 caracteres em vez de um botão.
4. **Logoff (F2-09):** chamar o novo `Close()` do núcleo (B2) e apagar o arquivo cifrado e a chave do Keystore.
5. **TLS (B3) e HTTPS (M2)** resolvidos antes do uso diário.
6. **Somente leitura** continua ligado até a Fase 3; ao desligar, manter as confirmações da seção 8.7 e as travas de própria conta e último admin (já no núcleo).
7. **Distribuição (Fase 5):** o APK de teste da Fase 1 é `debuggable` (permite `run-as`/heap dump por ADB); a equipe deve receber só o release assinado, com keystore fora do Git.
8. Antes de publicar: revisão de segurança por outra pessoa (seção 15), SECURITY.md e conferência das imagens de `mockup/telas/`.
