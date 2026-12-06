# Client-only MLS foundation

Status on 2026-12-05: **local text/file-chat preview; production E2EE remains disabled**.
Android and web composers now have a protected-chat path and fail closed for a
locally or remotely marked protected conversation. This does not migrate ordinary
production conversations. See [preview and Galaxy verification](../../docs/reports/e2ee-chat-preview-2026-12-04.md)
and the [Galaxy relay report](../../docs/reports/e2ee-galaxy-relay-2026-12-05.md),
[self-contained recovery update](../../docs/reports/e2ee-recovery-v2-2026-12-05.md).
The [current transition report](../../docs/reports/e2ee-transition-2026-12-05.md)
separates the latest local checks from earlier Galaxy checks and lists release blockers.

`transition(JSON)` returns `{ok,state,output}` or `{ok:false,error}`. State contains
private keys: never upload, log, export to analytics or put it in a history backup.
The host must atomically persist private state, exact outgoing wire, received
history and cursor before releasing output to its transport. Failed transitions
never return partially advanced state. An acknowledged operation ID must not
consume a second sending generation.

OpenMLS 0.9.2 implements `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`.
Dependencies and Rust 1.91.0 are pinned. Public credentials bind account/device IDs
to an Ed25519 key. The directory on the server is **not** a trust authority:
`trust_device` requires an independently confirmed fingerprint. Automatically
confirming the fingerprint received from the same server defeats this protection.

| Commands | Purpose |
| --- | --- |
| `new_device`, `identity`, `trust_device`, `key_package` | Local identity and verified device keys |
| `session_proof` | Sign a single-use server challenge with the existing device key; bind the authenticated login session |
| `create`, `add`, `join`, `remove`, `commit_accepted`, `group_info` | MLS membership and epochs; pending commits block sending |
| `send`, `receive` | Authenticated application payloads |
| `attachment_encrypt`, `attachment_decrypt` | Random AES-256-GCM key per file, bound to group and attachment IDs |
| `recovery_key`, `history_encrypt`, `history_decrypt` | Random 256-bit recovery code; read-only history, never live MLS ratchets |

The attachment descriptor (key, nonce, original filename/type) belongs **inside**
the MLS message. Only ciphertext is uploaded. Current bounds: 8 MiB per attachment,
16 MiB per archive including Base64 data and metadata. Android and web chat UIs
send encrypted files/voice messages and export/import read-only history. Version 2
archives include validated ciphertext files and can restore them without a server.
Android reads queued upload plans in bounded SQL BLOB slices, avoiding CursorWindow
limits for the supported 8 MiB files; a Galaxy SQLCipher reopen test covers this.
Larger streaming archives, archive rollback detection and a complete trusted
replacement-device workflow have not been implemented.
Imported history is now projected into the ordinary chat on Android and web;
archived files remain readable offline. It is labeled as transferred history,
not presented as new live MLS messages. A live authenticated message takes priority
over an archived record with the same ID. This import does not delete the original
plaintext messages or backups on the server.

The device screen exports/imports a small **public** JSON key card, shows a readable
fingerprint and lets users select a device without copying its ID. Importing a file
alone never establishes trust. The fingerprint must still be checked on the other
device or through an independent channel; private keys are not in this file.

Web persistence: `web/durable-store.mjs`, IndexedDB transactions, revision CAS,
non-extractable WebCrypto key, encrypted history/state and ciphertext outbox.
Android persistence: `E2eeDatabase` / `MlsLocalStore`, a separate SQLCipher vault
whose keys survive clearing the login cache. Preview chat adapters are
`web/chat-client.mjs` and Android `EncryptedChatRepository`. Both stores commit
incoming cursor/history/ratchet atomically; Android schema migrations 1 → 2 → 3
preserve the vault and outgoing queue. Schema 3 adds durable enrollment settings;
schema 4 adds pending encrypted uploads.

Delivery coordinators: `web/relay-session.mjs` and Android `MlsRelaySession`.
They validate receipt epoch/order, retry exact ciphertext, and drain earlier peer
messages before merging their own acknowledged commit. The browser uses Web Locks
across tabs. Android uses a singleton coordinator and the existing verified-account
lease around HTTP/refresh. Browser's injected request callback must also bind the
account for the whole call. Preview screens and Android background scheduling
call these coordinators for protected conversations. Message retries first retry
the original wire, then re-encrypt only after authenticated epoch advancement.
Competing membership commits retain the queue until the authenticated current
state is received, then replace the superseded operation atomically. A repeated
removal of an already absent device does not generate another membership commit.

Authenticated sessions are bound to an existing device with a short-lived,
single-use signed challenge. After a new login, clients retry only the explicit
`E2EE_SESSION_BINDING_REQUIRED` response, using the same identity. Revoking a
device invalidates its bound login-session families, including rotated refresh
sessions; an already open WebSocket is also closed. A fresh password login cannot
revive the revoked cryptographic identity. Removal from each MLS group still
requires an available controller device before sending can resume. There is no
server-authorized replacement for a lost controller's keys.

Malicious code from the web origin can use a non-extractable key and read displayed
plaintext. This does not solve compromised client delivery, compromised endpoints
or manual rollback of a complete device snapshot.

## Build and verify

```sh
cargo test --locked
cargo fmt --all -- --check
cargo install wasm-bindgen-cli --version 0.2.130 --locked
bash scripts/build.sh web
export ANDROID_NDK_HOME=/path/to/android-ndk/28.2.13676358
# Linux clang/lld and llvm-ar required. With a Windows NDK sysroot in WSL:
# export NDK_HOST_TAG=windows-x86_64
bash scripts/build.sh android
python3 scripts/provenance.py verify web
python3 scripts/provenance.py verify android
python3 scripts/test-provenance.py
```

Android currently produces only `build/android/arm64-v8a/libmango_e2ee.so`, with
16 KiB ELF alignment. Other ABIs are not supplied. Gradle's security module packages
this generated directory and preserves JNI names with consumer ProGuard rules.
Missing native code must fail; it must never trigger plaintext sending.
Each build emits a source/artifact SHA-256 manifest. Android `preReleaseBuild`
and the PowerShell release entry point reject missing/modified/stale native assets.
`scripts/verify-e2ee-assets.ps1 -Target all` verifies both targets on Windows.
This catches packaging mistakes; it is not a signature authority, an independent
security review, or proof of bit-for-bit reproducibility on another machine.

Browser tests require Playwright/Chromium. Optional environment variables:
`PLAYWRIGHT_MODULE`, `CHROME_PATH`.

```sh
node scripts/test-browser.cjs
node scripts/test-chat-ui.cjs
cargo build --locked --release --example transition_cli
NATIVE_MLS_CLI=target/release/examples/transition_cli node scripts/test-native-interop.cjs
```

On Windows with a WSL native harness, additionally set `NATIVE_MLS_WSL=Ubuntu` and
use its Linux executable path. This verifies native/WASM interoperability, not
Android JNI execution on a phone.

The relay uses additive migrations V027, V028 (idempotent package claims) and
V029 (signed session binding). Tests explicitly call
`mangoModule(e2eeStaging = true)`; local staging can enable the routes with
`MANGO_E2EE_STAGING=true` in a non-production environment. The production entry
point deliberately refuses to enable them. The backend serves the public browser
bundle; it does not execute MLS transitions or hold private MLS state. Relay
activation alone is not a migration of existing history.

Build the generated WASM and ARM64 files before packaging the preview. They are
not tracked source files. `backend/Dockerfile` now builds WASM inside a Rust stage
and verifies it during JVM packaging. Its build context must be the repository root:
`docker build -f backend/Dockerfile .`. The local Compose definition uses that
context; deployment scripts which still copy only `backend/` must be updated
before deployment. A production CI/release pipeline has not been validated.
Do not distribute this preview as a stable all-chat encryption release.
