# PassGestor

**Gestão de usuários para Passbolt, pelo celular.**

🇧🇷 Português · [🇺🇸 English](README.en.md)

PassGestor é um app Android para administradores do [Passbolt](https://www.passbolt.com/) (edição CE) gerenciarem usuários, grupos, senhas e códigos TOTP direto do celular. O app conversa diretamente com o seu servidor Passbolt: não há servidor intermediário, nuvem nem telemetria.

> Projeto independente, sem vínculo com a Passbolt SA. "Passbolt" é marca de seus respectivos donos.

![Protótipo das telas do PassGestor](mockup/telas/telas-1.png)

<sub>Protótipo de referência (`mockup/`), com dados fictícios.</sub>

---

## Sumário

- [O que o app faz](#o-que-o-app-faz)
- [Como funciona](#como-funciona)
- [Segurança](#segurança)
- [Primeiro acesso](#primeiro-acesso)
- [Compilar](#compilar)
- [Testes](#testes)
- [Estrutura do repositório](#estrutura-do-repositório)
- [Situação e próximos passos](#situação-e-próximos-passos)
- [Licença](#licença)

---

## O que o app faz

### Usuários
- Lista com busca e filtros (ativos, pendentes, suspensos, admins, MFA, grupos).
- Detalhe do usuário: papel, grupos, MFA, último acesso.
- **Convidar**, **editar** nome e papel, **suspender** e **reativar**.
- **Redefinir MFA** e **reenviar convite** de ativação.
- **Excluir usuário**: antes, uma simulação no servidor (dry-run) mostra se ele é dono único de senhas ou grupos; para confirmar, é preciso digitar o e-mail.
- **Desligar colaborador**: suspende, tira dos grupos, redefine o MFA e simula a exclusão. Mostra o resultado de cada etapa e recomenda trocar as senhas que a pessoa conhecia.

### Grupos
- Criar e renomear grupos.
- Adicionar e remover membros; promover e rebaixar gerentes. O app impede deixar um grupo sem gerente.
- Excluir grupo só quando ele não dá acesso a nenhuma senha ou pasta, para nada se perder por engano.

### Senhas e TOTP
- Ver as senhas que **a sua conta** já vê no Passbolt web: pessoais, compartilhadas e de grupos.
- Códigos TOTP guardados nas senhas, atualizados em tempo real.
- Criar, editar e compartilhar senhas; adicionar TOTP lendo um QR code.
- Pastas: criar, renomear e excluir pasta vazia.
- O segredo só aparece com um toque. A área de transferência é marcada como sensível e limpa sozinha em 30 segundos. Nenhuma senha fica gravada no aparelho.

> Ser admin do Passbolt **não** dá acesso às senhas dos outros: cada segredo é cifrado só para quem tem permissão. O app segue a mesma regra.

### Auditoria e servidor
- **Saúde do servidor** (`/healthcheck.json`).
- **Atividade neste aparelho**: registro local do que foi feito pelo app, exportável em CSV.
- **Registro de chamadas à API**: método, rota e status, sem conteúdo sensível.
- Tema claro e escuro, seguindo o sistema ou escolhido nos Ajustes.

---

## Como funciona

```
┌──────────────────────── Celular Android ────────────────────────┐
│                                                                 │
│  Interface (Kotlin + Jetpack Compose)                           │
│        │  chamadas simples (strings/JSON)                       │
│        ▼                                                        │
│  Núcleo Go (core/) ── go-passbolt + gopenpgp                    │
│        │  empacotado como core.aar via gomobile bind            │
│        │                                                        │
│  Android Keystore + biometria ── protege chave e passphrase     │
└────────┼────────────────────────────────────────────────────────┘
         │  HTTPS (validação normal de certificado)
         ▼
   Seu servidor Passbolt (via VPN, se for o caso)
```

- **Interface em Kotlin + Jetpack Compose**, com ViewModels testáveis e navegação própria.
- **Núcleo em Go** (`core/`), sobre a biblioteca oficial [`go-passbolt`](https://github.com/passbolt/go-passbolt) e a [`gopenpgp`](https://github.com/ProtonMail/gopenpgp). Ele cuida de:
  - login com chave PGP, incluindo MFA TOTP;
  - verificação do servidor;
  - criptografia e decriptografia dos segredos;
  - recriptografia ao compartilhar senhas ou mudar membros de grupo;
  - todas as chamadas à API.
- **Ponte com o `gomobile bind`**: o núcleo vira `app/libs/core.aar`. A fachada Go expõe só tipos simples (strings e JSON), por causa das limitações do gomobile. Do lado Kotlin, um `PassboltGateway` traduz isso em tipos do app, e os erros vêm com código (`"CÓDIGO: texto"`).
- **Sem servidor próprio**: cada administrador entra com a própria conta admin do Passbolt. Não existe chave compartilhada.
- **Escritas seguras**:
  - uma trava global impede duas gravações ao mesmo tempo;
  - nada é repetido automaticamente;
  - se a rede cai depois do envio, o app avisa que a ação "pode ou não ter sido feita", em vez de supor.

---

## Segurança

| Regra | Como é feita |
|---|---|
| Chave e passphrase protegidas | Cifradas com uma chave do **Android Keystore**, liberada só por **biometria** |
| Bloqueio automático | Ao sair do app e após inatividade |
| Sem vazamento | `allowBackup=false` (sem backup em nuvem) e `FLAG_SECURE` (sem captura de tela) |
| Transporte | Só **HTTPS** com validação normal de certificado. HTTP aceito apenas para `localhost` em build de depuração |
| Privacidade | **Sem telemetria**, sem analytics, sem serviços de terceiros |
| Logs | Nunca registra chave, passphrase, TOTP, senha ou cookie |
| Ações destrutivas | Confirmação para suspender. Para excluir, digitar o e-mail |
| Proteções de admin | Bloqueia ação sobre a **própria conta** e sobre o **último admin** |

Cada fase passou por uma revisão de segurança registrada em [`docs/security/`](docs/security/). Para relatar uma vulnerabilidade, veja [SECURITY.md](SECURITY.md).

---

## Primeiro acesso

Passo a passo completo, com a conferência da assinatura do APK: [docs/INSTALACAO.md](docs/INSTALACAO.md).

1. Instale o APK.
2. Informe a URL do seu Passbolt. O app vem **sem servidor padrão**.
3. Importe o arquivo da **sua** chave privada do Passbolt e digite a passphrase.
4. O app verifica o servidor, testa o login e confirma que a conta é **admin**.
5. Ative a biometria. A chave fica cifrada só neste aparelho.
6. Apague o arquivo da chave da pasta de downloads. O app lembra você disso.

Se o celular for perdido, suspenda ou revogue o acesso daquela conta no próprio Passbolt.

---

## Compilar

### Requisitos
- **Go 1.26.12**, a versão fixada no `core/go.mod`.
- **JDK 21**.
- **Android SDK** com **NDK 29.0.14206865**.
- PowerShell 7 (`pwsh`) para os scripts. No Windows, já vem pronto; em Linux e macOS, instale o `pwsh` ou rode os comandos equivalentes.

### Passos

```powershell
# 1. Gera app/libs/core.aar (roda go test antes)
pwsh scripts/build-core.ps1

# 2. Compila o app, roda testes e lint
./gradlew assembleDebug testDebugUnitTest lintDebug

# 3. Instala no aparelho conectado
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

O `.aar` gerado não é versionado. Gere-o sempre a partir do `core/`.

| Item | Valor |
|---|---|
| Pacote | `app.passgestor` |
| minSdk / targetSdk | 26 (Android 8.0) / 37 |
| Servidor testado | Passbolt CE 5.10 com plugin `jwtAuthentication` |

---

## Testes

- **Núcleo Go**: testes unitários com cliente falso (`go test ./...` em `core/`).
- **App**: mais de 1.000 testes de ViewModel, regras de segurança, formatação e telas (`./gradlew testDebugUnitTest`).
- **Ponta a ponta**: um Passbolt CE 5.10 descartável no Docker, só em `127.0.0.1` e só com dados fictícios. Ele exercita login, MFA, usuários, grupos, senhas, TOTP, pastas e exclusões contra um servidor real:

```powershell
pwsh scripts/e2e.ps1        # sobe limpo e roda tudo
pwsh scripts/e2e.ps1 -Down  # apaga containers e volumes
```

Detalhes em [`test/e2e/README.md`](test/e2e/README.md).

---

## Estrutura do repositório

```
app/            App Android (Kotlin + Compose)
  src/main/java/app/passgestor/
    data/       Gateway para o núcleo, modelos e classificação de erros
    security/   Keystore, biometria, cofre, bloqueio, atividade local
    ui/         Telas e ViewModels (login, usuários, grupos, senhas, ajustes)
core/           Núcleo Go (go-passbolt), vira core.aar com gomobile
scripts/        build-core.ps1 (gera o .aar) e e2e.ps1 (Passbolt no Docker)
test/e2e/       Docker Compose e utilitários do ponta a ponta
docs/           Especificação, backlog, contrato núcleo↔app e revisões de segurança
mockup/         Protótipo visual de referência (não é o código do app)
```

---

## Situação e próximos passos

Versão **0.1.0**, em desenvolvimento ativo.

| Fase | Entrega | Situação |
|---|---|---|
| 1 | Núcleo Go no Android: login e lista de usuários | ✅ |
| 2 | Importação segura da chave, biometria, usuários e grupos, saúde do servidor | ✅ |
| 3 | Convidar, editar, suspender, reativar, redefinir MFA, atividade local | ✅ |
| 4 | Senhas e TOTP (leitura) | ✅ |
| 5 | Senhas (escrita), compartilhamento, TOTP por QR, pastas | ✅ |
| 6 | Excluir usuário, grupos e membros, desligar colaborador, excluir pasta | ✅ |
| 7 | APK assinado e guia de instalação | ✅ |
| 8 | Versão para a comunidade: pt-BR e inglês no app, CI, releases | ⏳ |
| 9 | Preenchimento automático (Android Autofill) | ⏳ |

Fora do escopo:
- recuperação de conta;
- configurações globais do Passbolt;
- iOS;
- cache offline de senhas.

Contribuições são bem-vindas: abra uma issue antes de mudanças grandes.

---

## Licença

[MIT](LICENSE) © 2026 Iago Oliveira.

O núcleo usa a [`go-passbolt`](https://github.com/passbolt/go-passbolt) (MIT). A fonte IBM Plex Sans segue a [SIL Open Font License](licenses/IBM-Plex-OFL.txt). Nenhum código do servidor Passbolt (AGPL) foi copiado.

Desenvolvido por **Iago Oliveira**.
