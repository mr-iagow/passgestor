# Revisão de segurança · Fase 7 (APK de release assinado e guia de instalação)

Data: 28/12/2026 · Base: árvore de trabalho sem commit sobre `660860e` (branch `main`). APK revisado: `app/build/outputs/apk/release/app-release.apk` (28/12/2026 14:49). Nenhum acesso a servidor Passbolt nesta revisão. A keystore e o `keystore.properties` não foram abertos, listados nem copiados: a análise da assinatura usa só o `app/build.gradle.kts` e o certificado público embutido no APK.

## Resultado

**Nenhum achado grave. Nenhum de gravidade média. A Fase 7 não está bloqueada pela segurança.**
Há 4 achados de gravidade baixa e 7 observações informativas. Nenhum deles impede a distribuição.

| # | Gravidade | Resumo |
|---|---|---|
| B1 | baixa | A conferência da assinatura é só "recomendada", e a alternativa sem `apksigner` (hash do arquivo) usa um valor "informado por quem distribuiu", provavelmente pelo mesmo canal do APK |
| B2 | baixa | O guia manda apagar o `.asc` do celular, mas não do computador onde ele foi baixado |
| B3 | baixa | A impressão digital da chave do servidor "vai junto com o APK": mesmo canal, sem proteção própria. É a base da confiança no primeiro acesso |
| B4 | baixa | `storeFile` relativo é resolvido a partir de `app/`, dentro do repositório. Campo ausente gera erro pouco claro (falha fechada) |
| I1 | info | A regra de consumidor do `core.aar` (`-keep class app.passgestor.** { *; }`) mantém todo o app sem ofuscação. `proguard-rules.pro:3` fica redundante. Sem impacto na remoção de logs |
| I2 | info | No `classes.dex` sobram `Log.w`/`Log.e` de bibliotecas e 2 `Log.d` do CameraX, todos com texto fixo. O pacote `app.passgestor` não tem nenhuma chamada a `Log` |
| I3 | info | O núcleo Go continua aceitando `http://` em loopback (`core/core.go:75`). No release, só o app recusa (`BuildConfig.DEBUG` falso). É o resíduo já aceito do M2 da Fase 1 |
| I4 | info | Certificado: RSA 4096, SHA384withRSA, válido até 2056, só esquema v2. O campo `O=` traz o nome pessoal do desenvolvedor, nenhum dado da empresa |
| I5 | info | O APK leva o hash do commit (`META-INF/version-control-info.textproto`) e o caminho do projeto no `libgojni.so` (`C:\laragon\www\passgestor\core`, diretiva `replace` no buildinfo do Go). Não há nome de usuário do Windows |
| I6 | info | Com `org.gradle.configuration-cache=true`, as senhas de assinatura entram no cache de configuração do Gradle em `.gradle/`, que é ignorado pelo Git e cifrado pelo Gradle. Nenhum arquivo em texto claro com os campos de senha foi achado em `app/build`, `.gradle` ou `build` |
| I7 | info | Ajustes no `BACKLOG.md`: `.jks` x PKCS12, marcador do servidor que não existe mais no guia, `versionCode` e uma escrita no servidor real no roteiro |

## Escopo revisado

- **Diff:** `app/build.gradle.kts` (bloco `signingConfigs` e `buildTypes.release`), `docs/BACKLOG.md` (Fase 6 marcada como feita e seção da Fase 7) e `docs/INSTALACAO.md` (novo, inteiro).
- **Sem mudança, conferidos:** `app/proguard-rules.pro`, `.gitignore`, `gradle.properties`, `app/src/main/res/xml/network_security_config.xml`, `data_extraction_rules.xml`, `scripts/build-core.ps1` (`-trimpath -ldflags=-s -w`), `security/SecureWindow.kt` e `MainActivity.kt:34`, `LoginViewModel.kt:51`, `UnlockViewModel.kt:43`, `security/Vault.kt` (o que fica guardado), `AutoLock.kt` e `SecureClipboard.kt` (prazos citados no guia), e os textos do guia em `res/values/strings*.xml`.
- **APK de release, com as ferramentas do SDK (build-tools 37.0.0):**
  - `aapt2 dump badging` e `aapt2 dump xmltree` (manifesto, `network_security_config` e regras de extração compilados);
  - `apksigner verify -v --print-certs`, mais o certificado público passado ao `keytool -printcert`;
  - `dexdump -d` no `classes.dex` (classes mantidas e chamadas a `android.util.Log`);
  - busca de caminhos no `lib/arm64-v8a/libgojni.so`;
  - listagem das entradas do APK.
- **Repositório:**
  - histórico inteiro (`git log --all --name-only`) e `git ls-files` à procura de arquivos de chave e `local.properties`;
  - `git grep` por campos de senha;
  - `git check-ignore` para `keystore.properties`, `*.jks`, `*.p12` e `local.properties`.
- **Dependências:** `go list -m all` (79 módulos) e `go mod verify` ("all modules verified"). `core/`, `gradle/libs.versions.toml` e os `build.gradle.kts` de raiz e `settings` não mudaram. **Nenhuma dependência nova, Go ou Gradle.**
- **Não executado:** o build sem o `keystore.properties` (exigiria mexer no arquivo) e o roteiro no celular. A conclusão sobre "sem arquivo não assina" é por leitura do código.

## Conferência por ponto crítico

### (a) Chave, senha e caminho pessoal fora do Git
- **Histórico e árvore:** nenhum `.jks`, `.keystore`, `.p12`, `.pfx`, `.pem`, `.key`, `.asc`, `.gpg`, `keystore.properties`, `local.properties` ou `.env*` no histórico (`--all`) nem em `git ls-files`. Os únicos nomes com "keystore" são o código `KeystoreKeys.kt` e um teste.
- **`.gitignore`:** cobre `*.jks`, `*.keystore`, `keystore.properties`, `*.p12`, `*.pfx`, `*.pem`, `*.key`, `*.asc`, `*.gpg`, `.env*` e `local.properties`, confirmado com `git check-ignore`.
- **`git grep storePassword|keyPassword`:** só o comentário e as atribuições em `app/build.gradle.kts:26,38,40` e o texto do `BACKLOG.md:1241-1242`. Nenhum valor.
- **Caminho pessoal:** o `build.gradle.kts` usa `System.getProperty("user.home")` (`:30`), e o `BACKLOG.md` usa `%USERPROFILE%`. Nenhum nome de usuário ou caminho absoluto pessoal nos arquivos alterados.

### (b) Build sem o arquivo
- `signingProps` é `null` quando o arquivo não existe (`takeIf { it.isFile }`, `:31`). Nesse caso nenhum `signingConfig` "release" é criado (`:35`) e `findByName("release")` devolve `null` (`:48`). O tipo `release` fica sem `signingConfig`, que é o padrão do AGP: sai `app-release-unsigned.apk`, nunca assinado com a chave de depuração. O tipo `debug` não foi tocado.
- Com o arquivo presente mas sem algum campo, o build falha (ver B4). Falha fechada, sem assinatura errada.
- As senhas vêm só do arquivo: não vão para a linha de comando, para variável de ambiente nem para o log.

### (c) Release endurecido (conferido no APK)
- **Manifesto:**
  - sem `android:debuggable` (logo falso) e sem `testOnly`;
  - `allowBackup=false`, `fullBackupContent=false`, `usesCleartextTraffic=false`;
  - `networkSecurityConfig` e `dataExtractionRules` presentes.
- **Componentes exportados:** só a `MainActivity` (lançador) e o `ProfileInstallReceiver` do AndroidX, protegido por `android.permission.DUMP`. O `ClipboardClearReceiver`, o serviço do CameraX e o `InitializationProvider` não são exportados.
- **Permissões:** `INTERNET`, `CAMERA`, `USE_BIOMETRIC`, `USE_FINGERPRINT`, `ACCESS_NETWORK_STATE` e a permissão interna `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. Nada novo.
- **`network_security_config` compilado:** só `base-config` com `cleartextTrafficPermitted=false` e âncoras `system`. Sem `domain-config`, sem `debug-overrides` e sem exceção para release. O `src/` tem só `main` e `test`: não existe recurso específico de `debug` que possa vazar.
- **Regras de extração compiladas:** `cloud-backup` e `device-transfer` excluem `root`, `file`, `database`, `sharedpref` e `external`.
- **`FLAG_SECURE`:** `SecureWindow.apply(this)` em `MainActivity.kt:34`, código do app que o R8 não remove.
- **Loopback:** `allowLoopbackHttp = BuildConfig.DEBUG` em `LoginViewModel.kt:51` e `UnlockViewModel.kt:43`. No release, `BuildConfig.DEBUG` é falso e `isAllowedServerUrl` recusa todo `http://`. Ver I3.
- **Logs:**
  - `-assumenosideeffects` (`proguard-rules.pro:6-10`) tira `v`, `d` e `i`, e mantém `w` e `e`.
  - No dex: 0 chamadas a `Log` em classes `app.passgestor.*`, 2 `Log.d` do CameraX com texto fixo, e `w`/`e` de bibliotecas (I2).
  - O código-fonte do app não tem `Log.*`, `println` nem `printStackTrace`. O núcleo Go não escreve em stdout/stderr fora dos testes, e o gomobile mandaria isso para o logcat.
  - Nada importante se perde com a remoção.
- **Keep do gomobile:** o `core.aar` traz só `go.*` e `app.passgestor.core.{Core,Session}`. Todas essas classes estão no dex do release com o nome original, e também `go.core.gojni.R`. A regra local (`proguard-rules.pro:2-3`) mais a do próprio AAR bastam. Ver I1.
- **Native:** `libgojni.so` sem símbolos (`-s -w`) e com `-trimpath`. Ver I5.

### (d) Assinatura
- **`apksigner`:** "Verifies", 1 signatário, esquema v2. v1 não é necessário com `minSdk` 26.
- **Certificado:** SHA-256 `21cbdca91fb904edc79cb1b110159a645dad8a7b1e1792486aae10da1f602cf6`, igual ao de `INSTALACAO.md:27`. RSA 4096, SHA384withRSA, válido de 28/12/2026 a 20/12/2056. Ver I4.
- `storeType = "PKCS12"` fixo (`:41`) é coerente com a keystore descrita.

### (e) Guia `docs/INSTALACAO.md`
- **Fontes desconhecidas:** permissão "só para esse app" (`:31`) e desligada depois (`:33`), APK apagado dos Downloads (`:34`), canal interno único (`:20`, `:63`). Adequado.
- **Play Protect:** "siga só se a assinatura conferiu" (`:32`). Adequado, mas a conferência é opcional (B1).
- **Atualização:** instalar por cima e, em conflito, **não desinstalar** e avisar quem distribuiu (`:62-64`). Adequado: protege contra trocar o app oficial por um de outra assinatura.
- **Arquivo da chave:**
  - transferência por USB, sem e-mail, WhatsApp ou nuvem (`:15`);
  - apagado do celular após importar (`:48`);
  - pode ser baixado de novo pelo Passbolt (`:16`);
  - falta apagar do computador (B2).
- **Primeiro acesso:** pede comparar a impressão digital do servidor e cancelar se for diferente (`:44`). Ver B3.
- **Celular perdido** (`:80-84`):
  - suspender a conta pelo computador;
  - combinar a troca da chave;
  - não confiar só na biometria.
  - Coerente com a seção 9. O ponto **[validar]** do `BACKLOG.md` continua aberto.
- **Trocar de celular e deixar de usar:** "Sair e apagar chave" antes. Adequado.
- **Afirmações de segurança (seção 7) conferidas no código:**
  - chave e passphrase cifradas no Keystore, com a passphrase atrás de biometria (`Vault.kt`, `noBackupFilesDir`);
  - bloqueio ao sair e por inatividade de 2 minutos (`AutoLock.kt:147`);
  - área de transferência limpa em 30 s (`SecureClipboard.kt:27`);
  - `FLAG_SECURE`;
  - sem backup.
- **Textos de tela:** todos os citados existem em `res/values/strings*.xml`.
- **Segredos:** o guia não pede nem registra senha, passphrase, chave ou código MFA.

### (f) Dado da empresa
- **`INSTALACAO.md`:**
  - único endereço: `https://pass.empresa.com` (`:40`, exemplo genérico);
  - nenhum e-mail;
  - os nomes próprios presentes são só de produtos (Passbolt, PassGestor, Android, Play Store, Play Protect, WhatsApp, PowerShell);
  - "VPN da empresa" é genérico.
- **Diff do `BACKLOG.md`:** só "PG teste" e termos genéricos.
- **APK:** `version-control-info.textproto` usa `$PROJECT_DIR`, sem caminho real. O certificado não tem dado da empresa (I4).
- **Pendência:** a busca pelo nome real da empresa deve ser feita pelo responsável, em arquivos rastreados e não rastreados, antes do commit. Este parecer não reproduz o nome.

### Seção 8 da especificação
- **Keystore com biometria:** sem mudança (`Vault.kt`).
- **Bloqueio automático:** sem mudança.
- **`allowBackup=false` e regras de extração:** conferidos no APK.
- **`FLAG_SECURE`:** conferido.
- **Só HTTPS com validação normal:** release sem loopback no app, NSC sem exceção e núcleo com as CAs do sistema (I3).
- **Sem telemetria:** nenhum SDK novo. As permissões são as mesmas da Fase 6.
- **Nada sensível em log:** conferido no dex.
- **Confirmações e travas** (própria conta, último admin, somente leitura até liberar): sem mudança de código nesta fase.

## Achados

### B1 (baixa): conferência da assinatura opcional e hash pelo mesmo canal
- **Onde:** `docs/INSTALACAO.md:21` ("recomendado") e `:29` ("confira o hash do próprio arquivo [...] informado por quem distribuiu").
- **Efeito:** na primeira instalação, a única garantia de que o APK é o oficial é essa conferência. Depois dela, o Android impõe a mesma assinatura nas atualizações. Um administrador de TI raramente tem o `apksigner` e vai para o hash. Se o hash chega pelo mesmo canal do APK, quem adulterar um troca o outro.
- **Recomendação:**
  - tornar a conferência obrigatória na primeira instalação;
  - dizer que o hash do arquivo deve vir por **outro canal** que o do APK (por exemplo, confirmado de viva voz ou lido no próprio `INSTALACAO.md` do repositório, se ele for a fonte oficial);
  - opcional: indicar que o SHA-256 do certificado (`:27`) não muda entre versões, ao contrário do hash do arquivo.

### B2 (baixa): `.asc` fica no computador
- **Onde:** `docs/INSTALACAO.md:14-16` (baixar no computador e passar por USB) e `:48` (apagar só do celular).
- **Efeito:** a chave privada, protegida só pela passphrase, fica esquecida na pasta Downloads do computador. A linha `:71` ("tenha o arquivo [...] guardado com segurança") pode ser lida como "deixe onde está", e contradiz a `:16` (baixar de novo quando precisar).
- **Recomendação:** acrescentar em `:15` ou `:48`: "apague o `.asc` também do computador (e da lixeira) depois de passar para o celular". Em `:71`, trocar por "baixe de novo pelo Passbolt no computador, ou use o kit de recuperação".

### B3 (baixa): impressão digital do servidor enviada junto com o APK
- **Onde:** `docs/INSTALACAO.md:44` ("que o responsável pelo Passbolt envia junto com o APK").
- **Efeito:** a tela "Conferir o servidor" é a âncora de confiança (TOFU) contra servidor falso. O APK tem assinatura conferível, mas a impressão digital enviada na mesma mensagem não tem proteção própria. A alternativa (conferência por um administrador no computador) já existe no texto, mas aparece como secundária.
- **Recomendação:** inverter a preferência: primeiro a conferência independente (no Passbolt pelo computador, ou por outro canal), e o valor enviado junto com o APK só como apoio. Fechar o **[validar]** do `BACKLOG.md:1266` com o local exato onde a equipe lê esse valor.

### B4 (baixa): `storeFile` relativo e campos ausentes
- **Onde:** `app/build.gradle.kts:37` (`file(signingProps.getProperty("storeFile"))`) e `:29` (`file(it)` para a variável de ambiente).
- **Efeito:**
  - o `file()` do Gradle resolve caminho relativo a partir de `app/`, dentro do repositório. Quem escrever `storeFile=passgestor.p12` vai procurar (e talvez colocar) a keystore na árvore do projeto. O `.gitignore` cobre `*.p12`, `*.jks`, `*.keystore` e `*.pfx`, mas não uma extensão diferente, como `.pkcs12`, ou um arquivo sem extensão;
  - campo ausente vira `file(null)` ou senha `null`, com erro pouco claro. A falha é fechada, sem risco de assinar errado.
- **Recomendação:** resolver `storeFile` relativo à pasta do próprio `keystore.properties` (`f.parentFile.resolve(...)`), ou exigir caminho absoluto. Falhar com mensagem clara que cite só o nome do campo ausente, nunca o valor.

## Observações informativas

- **I1:**
  - **Situação:** o `proguard.txt` do `core.aar` traz `-keep class app.passgestor.** { *; }`, porque o gomobile usa o `-javapkg app.passgestor`. O R8 então não ofusca nem encolhe nenhuma classe do app (1011 classes `app.passgestor.ui.*` com nome original no dex), e `proguard-rules.pro:3` fica redundante.
  - **Impacto:** ofuscação não é controle de segurança aqui, e o `-assumenosideeffects` continua valendo (0 chamadas a `Log` no pacote).
  - **Recomendação:** opcional. Um `-javapkg` mais estreito (por exemplo, `app.passgestor.gocore`) limitaria o keep ao código gerado, mas muda o pacote das classes do núcleo e todos os imports.
- **I2:** os `Log.d` que sobram estão em código do CameraX (`PipePresenceSrc`, textos "Ignoring camera update/error because monitoring is stopped."). O retorno é usado, então o R8 não pode removê-los. Não há dado do app neles.
- **I3:** `core/core.go:75` aceita `http` com host loopback em qualquer build. O release depende do app (`BuildConfig.DEBUG` falso) para recusar. Como os dois pontos de entrada (`LoginViewModel` e `UnlockViewModel`) conferem a URL, o risco residual é o já registrado no M2 da Fase 1.
- **I4:**
  - **Campo `O=`:** o certificado traz o nome pessoal do desenvolvedor, visível para quem tiver o APK. O mesmo nome já aparece na licença do projeto. Não muda sem trocar a chave.
  - **Esquema:** só v2. Rotação de chave no futuro (linhagem v3) vale do Android 9 em diante, e aparelhos com Android 8 recusariam o APK rotacionado.
  - **Recomendação:** guardar a keystore com o backup do item 5 do F7-01. É o único caminho de atualização.
- **I5:** o hash do commit no APK e o caminho do projeto no `.so` não revelam dado da empresa nem o usuário do Windows. Aceitável, e esperado se o repositório for público.
- **I6:** o cache de configuração do Gradle guarda os valores de `signingConfig`, cifrados pelo Gradle, em `.gradle/configuration-cache` (ignorado pelo Git). Para não deixar resto, apague `.gradle/configuration-cache` ao trocar a senha da keystore.
- **I7:** ajustes no `BACKLOG.md`:
  - `:1245` fala em cópia do `.jks`, mas o formato é PKCS12. Melhor "arquivo da keystore";
  - `:1249` e `:1266`: o `<SHA256_DO_CERTIFICADO>` já foi preenchido em `INSTALACAO.md:27`, e o guia não usa mais `<IMPRESSAO_DIGITAL_DA_CHAVE_DO_SERVIDOR>`. Atualize o texto;
  - `defaultConfig.versionCode = 1` (`app/build.gradle.kts:18`): a primeira entrega está ok, mas cada nova versão distribuída precisa aumentar esse número (item 7);
  - `:1255`: o roteiro cria e exclui uma senha "PG teste" no servidor real. Só com autorização expressa do usuário, conforme a regra do projeto.

## Veredito

**Aprovada pela segurança, sem bloqueio.** Nenhum achado grave nem médio. A assinatura fica fora do Git, o build sem o arquivo não assina com chave de depuração, e o APK de release tem `debuggable` falso, nenhum backup, NSC sem exceção, `FLAG_SECURE` e nenhum log do app.
- **Antes de distribuir:** recomendo ajustar os textos de B1, B2 e B3 no guia. B4 pode ficar para depois.
- **Pendências do responsável:**
  - rodar o roteiro de aceite do release no celular (o R8 foi conferido só estaticamente);
  - fazer a busca pelo nome da empresa antes do commit;
  - confirmar o backup da keystore fora do computador.

## Correções aplicadas (28/12/2026)

- **B1:** a conferência da assinatura passou a ser obrigatória no guia. O SHA-256 do certificado é fixo e está publicado no repositório. O hash do arquivo, quando usado, chega por um canal diferente do APK.
- **B2:** o guia manda apagar o `.asc` do celular e do computador, e a linha da biometria alterada agora manda baixar a chave de novo pelo Passbolt, sem contradição.
- **B3:** a conferência independente da impressão digital do servidor (com um administrador, no Passbolt pelo computador) virou a primeira opção.
- **B4:** um `storeFile` relativo é resolvido a partir da pasta do `keystore.properties`, e um campo ausente gera um erro claro (`GradleException`).
