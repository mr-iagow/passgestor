# PassGestor

**User management for Passbolt, from your phone.**

[🇧🇷 Português](README.md) · 🇺🇸 English

PassGestor is an Android app for [Passbolt](https://www.passbolt.com/) administrators (Community Edition) to manage users, groups, passwords and TOTP codes from their phone. The app talks directly to your Passbolt server. There is no intermediate server, no cloud and no telemetry.

> Independent project, not affiliated with Passbolt SA. "Passbolt" is a trademark of its respective owners.

![PassGestor screen prototype](mockup/telas/telas-1.png)

<sub>Reference prototype (`mockup/`), with fictitious data. The app UI is currently in Brazilian Portuguese; English is planned.</sub>

---

## Contents

- [What it does](#what-it-does)
- [How it works](#how-it-works)
- [Security](#security)
- [First run](#first-run)
- [Building](#building)
- [Tests](#tests)
- [Repository layout](#repository-layout)
- [Status and roadmap](#status-and-roadmap)
- [License](#license)

---

## What it does

### Users
- List with search and filters: active, pending, suspended, admins, MFA, groups.
- User details: role, groups, MFA, last login.
- **Invite**, **edit** name and role, **suspend** and **reactivate**.
- **Reset MFA** and **resend** the activation invite.
- **Delete user**: a server-side dry run first shows whether the user is the sole owner of passwords or groups. Confirming requires typing the user's email.
- **Offboard an employee**: suspends the user, removes them from groups, resets MFA and simulates deletion. It reports the result of each step and recommends rotating the passwords the person knew.

### Groups
- Create and rename groups.
- Add and remove members, and promote or demote managers. The app never leaves a group without a manager.
- Delete a group only when it grants access to no password or folder, so nothing is lost by mistake.

### Passwords and TOTP
- See the passwords **your account** already sees in Passbolt web: personal, shared and group passwords.
- TOTP codes stored in passwords, updated live.
- Create, edit and share passwords. Add TOTP by scanning a QR code.
- Folders: create, rename and delete empty folders.
- Secrets are revealed only on tap. The clipboard is flagged as sensitive and cleared after 30 seconds. No password is ever stored on the device.

> Being a Passbolt admin does **not** grant access to other people's passwords: each secret is encrypted only for those who have permission. The app follows the same rule.

### Audit and server
- **Server health** (`/healthcheck.json`).
- **Activity on this device**: a local log of what was done through the app, exportable as CSV.
- **API call log**: method, route and status, with no sensitive content.
- Light and dark theme, following the system or set in Settings.

---

## How it works

```
┌──────────────────────── Android phone ──────────────────────────┐
│                                                                 │
│  UI (Kotlin + Jetpack Compose)                                  │
│        │  simple calls (strings/JSON)                           │
│        ▼                                                        │
│  Go core (core/) ── go-passbolt + gopenpgp                      │
│        │  packaged as core.aar via gomobile bind                │
│        │                                                        │
│  Android Keystore + biometrics ── protect key and passphrase    │
└────────┼────────────────────────────────────────────────────────┘
         │  HTTPS (standard certificate validation)
         ▼
   Your Passbolt server (through a VPN, if needed)
```

- **UI in Kotlin + Jetpack Compose**, with testable ViewModels and in-app navigation.
- **Go core** (`core/`), built on the official [`go-passbolt`](https://github.com/passbolt/go-passbolt) library and [`gopenpgp`](https://github.com/ProtonMail/gopenpgp). It handles:
  - login with a PGP key, including TOTP MFA;
  - server verification;
  - encrypting and decrypting secrets;
  - re-encryption when sharing passwords or changing group members;
  - every API call.
- **`gomobile bind` bridge**: the core becomes `app/libs/core.aar`. The Go facade exposes only simple types (strings and JSON) because of gomobile's limits. On the Kotlin side, a `PassboltGateway` turns them into app types. Errors come with a code (`"CODE: message"`).
- **No server of its own**: each administrator signs in with their own Passbolt admin account. There is no shared key.
- **Safe writes**:
  - a global lock prevents two writes at the same time;
  - nothing is retried automatically;
  - if the network drops after a request was sent, the app says the action "may or may not have been applied" instead of guessing.

---

## Security

| Rule | How |
|---|---|
| Key and passphrase protected | Encrypted with an **Android Keystore** key, unlocked only by **biometrics** |
| Auto-lock | When leaving the app and after inactivity |
| No leaks | `allowBackup=false` (no cloud backup) and `FLAG_SECURE` (no screenshots) |
| Transport | **HTTPS only**, with standard certificate validation. HTTP is accepted only for `localhost` in debug builds |
| Privacy | **No telemetry**, no analytics, no third-party services |
| Logs | Never logs keys, passphrases, TOTP, passwords or cookies |
| Destructive actions | Confirmation to suspend. Typing the email to delete |
| Admin safeguards | Blocks actions on **your own account** and on the **last admin** |

Each phase went through a security review, recorded in [`docs/security/`](docs/security/) (in Portuguese). To report a vulnerability, see [SECURITY.md](SECURITY.md).

---

## First run

Full step-by-step guide, including how to verify the APK signature: [docs/INSTALACAO.md](docs/INSTALACAO.md) (in Portuguese). Release certificate SHA-256: `21cbdca91fb904edc79cb1b110159a645dad8a7b1e1792486aae10da1f602cf6`.

1. Install the APK.
2. Enter your Passbolt URL. The app ships with **no default server**.
3. Import **your own** Passbolt private key file and type your passphrase.
4. The app verifies the server, tests the login and checks that the account is an **admin**.
5. Enable biometrics. The key stays encrypted on this device only.
6. Delete the key file from your downloads folder. The app reminds you.

If a phone is lost, suspend or revoke that account's access in Passbolt itself.

---

## Building

### Requirements
- **Go 1.26.12**, the version pinned in `core/go.mod`.
- **JDK 21**.
- **Android SDK** with **NDK 29.0.14206865**.
- PowerShell 7 (`pwsh`) for the scripts. On Windows they work out of the box. On Linux or macOS, install `pwsh` or run the equivalent commands.

### Steps

```powershell
# 1. Build app/libs/core.aar (runs go test first)
pwsh scripts/build-core.ps1

# 2. Build the app, run tests and lint
./gradlew assembleDebug testDebugUnitTest lintDebug

# 3. Install on a connected device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The generated `.aar` is not committed. Always build it from `core/`.

| Item | Value |
|---|---|
| Package | `app.passgestor` |
| minSdk / targetSdk | 26 (Android 8.0) / 37 |
| Tested server | Passbolt CE 5.10 with the `jwtAuthentication` plugin |

---

## Tests

- **Go core**: unit tests with a fake client (`go test ./...` in `core/`).
- **App**: more than 1,000 tests covering ViewModels, security rules, formatting and screens (`./gradlew testDebugUnitTest`).
- **End to end**: a disposable Passbolt CE 5.10 in Docker, bound to `127.0.0.1` and loaded only with fictitious data. It covers login, MFA, users, groups, passwords, TOTP, folders and deletions against a real server:

```powershell
pwsh scripts/e2e.ps1        # start clean and run everything
pwsh scripts/e2e.ps1 -Down  # remove containers and volumes
```

Details in [`test/e2e/README.md`](test/e2e/README.md) (in Portuguese).

---

## Repository layout

```
app/            Android app (Kotlin + Compose)
  src/main/java/app/passgestor/
    data/       Gateway to the core, models and error classification
    security/   Keystore, biometrics, vault, lock, local activity
    ui/         Screens and ViewModels (login, users, groups, passwords, settings)
core/           Go core (go-passbolt), built into core.aar with gomobile
scripts/        build-core.ps1 (builds the .aar) and e2e.ps1 (Passbolt in Docker)
test/e2e/       Docker Compose and end-to-end helpers
docs/           Spec, backlog, core↔app contract and security reviews
mockup/         Visual reference prototype (not the app code)
```

---

## Status and roadmap

Version **0.1.0**, under active development.

| Phase | Delivery | Status |
|---|---|---|
| 1 | Go core on Android: login and user list | ✅ |
| 2 | Secure key import, biometrics, users and groups, server health | ✅ |
| 3 | Invite, edit, suspend, reactivate, reset MFA, local activity | ✅ |
| 4 | Passwords and TOTP (read-only) | ✅ |
| 5 | Passwords (write), sharing, TOTP by QR, folders | ✅ |
| 6 | Delete users, groups and members, offboarding, delete folders | ✅ |
| 7 | Signed APK and installation guide | ✅ |
| 8 | Community release: pt-BR and English UI, CI, releases | ⏳ |
| 9 | Android Autofill | ⏳ |

Out of scope:
- account recovery;
- global Passbolt settings;
- iOS;
- offline password cache.

Contributions are welcome. Please open an issue before large changes.

---

## License

[MIT](LICENSE) © 2026 Iago Oliveira.

The core uses [`go-passbolt`](https://github.com/passbolt/go-passbolt) (MIT). The IBM Plex Sans font is under the [SIL Open Font License](licenses/IBM-Plex-OFL.txt). No Passbolt server code (AGPL) was copied.

Developed by **Iago Oliveira**.
