# Open Code (Android) — v2.1.0

An Android Jetpack Compose port of [Open Code](https://github.com/Rohan-wq-rgb/Open-code), adapted so you can paste your own API keys directly in the app instead of using a server proxy.

## Features

- **Multi-Provider AI Support (`/key`, `/ollama`, `/freemodel`, `/provider`)**:
  - **OpenRouter (`/key`)**: Paste up to 15 API keys encrypted via `SecurePreferences` (Android Keystore AES-256-GCM) with round-robin rotation and cooldown handling on `429`, `402`, and `401`.
  - **Ollama Cloud & Custom Server (`/ollama`)**: Connect Ollama Cloud or a self-hosted Ollama server, or run `ollama` CLI commands in `/term`.
  - **FreeModel.in (`/freemodel` / `/fm`)**: OpenAI-compatible provider with encrypted `fm_` API key storage and live model discovery.
- **Google Sign-In Cloud Sync & Portable Backups (`/login`, `/backup`)**: Durable Credential Manager Google Sign-In synced with Firebase Firestore, plus `.json` export/import with optional secret inclusion.
- **Streaming Chat & Reasoning**: Direct SSE streaming with collapsible `Thinking…` blocks, `<think>…</think>` parsing, animated status spinner, and Markdown + copyable code blocks.
- **Project Workspace (`/folder`)**: Connect any device folder via Storage Access Framework or use the built-in workspace with `list_files`, `read_file`, `write_file`, `edit_file`, `move_file`, `delete_file`, `glob`, and `grep`.
- **On-Device Sandbox Terminal (`/term`) & Remote Agent (`/agent`)**: Built-in sandbox with `python3` (including `re` and `zipfile`), `zip`/`unzip`, `curl`, `node`, `sqlite3`, `jq`, `ollama`, and `java`/`android-sdk` helpers, plus remote `/agent` forwarding for full APK builds.
- **Read-Only GitHub Tools (`/github`)**, **Custom Brain & Offline Fallback (`/brain`)**, **Searchable Local History (`/history`)**, **Attachments (`/import`)**, and **Ghostshell (`/hack`)**.

## Changelog

### v2.1.0
- Added FreeModel.in provider integration (`/freemodel`, `/fm`, `/provider freemodel`) with encrypted key storage and live model listing.
- Hardened Google Sign-In & cloud sync: prevented cold-start auto-sign-in races with manual login, added Firebase Auth / token parsing / error 16 diagnostics, cleared stale errors on retry, and guarded sign-out double-taps.
- Responsive compact header layout so `login` and `tools` pills remain accessible on narrow phones.
- Added `move_file()` tool, Python `zipfile` module + `zip`/`unzip` CLI, Java & Android SDK sandbox packages, and provider-aware `/compact` + welcome status card.
- Fixed unsafe empty-clipboard reads and undersized icon touch targets.

## Building from GitHub

### Local Build (Android Studio / CLI)
1. Clone this repository with **JDK 17+** and **Android SDK 36**.
2. Generate a local `debug.keystore` (gitignored so keys are never committed):
   ```bash
   keytool -genkeypair -keystore debug.keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
   ```
3. Run tests and build the debug APK:
   ```bash
   ./gradlew :app:testDebugUnitTest :app:assembleDebug
   ```

### GitHub Actions CI & Releases
- **Debug CI** (`.github/workflows/android-ci.yml`): Runs automatically on pushes/PRs to `main`/`master`, generates an ephemeral `debug.keystore` if missing, runs all unit/Robolectric tests, and uploads `app-debug.apk` as an artifact.
- **Release APKs** (`.github/workflows/android-release.yml`): Push a tag like `v2.1.0` after adding these optional repository secrets:
  - `KEYSTORE_BASE64`: Base64-encoded upload keystore (`my-upload-key.jks`)
  - `STORE_PASSWORD`: Keystore password
  - `KEY_PASSWORD`: Key password (alias: `upload`)
  - `GOOGLE_SERVICES_JSON_BASE64` *(optional)*: Base64-encoded `app/google-services.json` for Firebase Cloud Sync & Google Sign-In.


