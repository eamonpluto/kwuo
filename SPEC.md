# Kwuo Spec — First-Class SFTP Client

> Supersedes the previous v3.0 draft. Kwuo's core terminal-as-chat architecture (`SessionService`, persistent Apache 2.0 `TerminalSession`, `MarkSplitter`/`BlockAssembler`, Room/FTS4, multi-tab Chat + `FullScreenTerminal`) is shipped and stable. This spec defines Kwuo's **free, native, no-compromise SFTP client** designed around Kwuo's SSH-first workflow.

---

## 1. Goals & Product Positioning

1. **Free & complete — no paywalls.** Browsing, uploading, downloading, editing, permissions, and server-to-server transfers ship free under Apache-2.0.
2. **Built for Kwuo's SSH workflow.** One tap from an active `ssh user@host` session (e.g. `Shell 1`) opens SFTP straight into that server—reusing `~/.ssh/config`, `~/.ssh/known_hosts`, and the user's keys.
3. **Better than a bolted-on file manager.** Pair Kwuo's Chat + Term experience with a fast, multi-tab SFTP browser, reliable background transfer queue, inline file editor, and direct server-to-server streaming.
4. **Hard rules (`AGENTS.md`).**
   - Nothing runs or transfers without explicit user action.
   - Never store, log, cache, or export hidden/secret input (passwords, key passphrases, 2FA/OTP codes).
   - Shell-quote every remote path inserted into Chat or Term (POSIX single-quote escaping).
   - Strict host-key verification by default—never auto-accept unknown or changed keys.
   - Permissive licenses only (Apache-2.0 / MIT / BSD); document all new libraries in `NOTICE`.

---

## 2. Architecture

### 2.1 New Module: `:core-sftp` (pure Kotlin/JVM)
Keep SFTP protocol, connection pooling, SSH config parsing, and transfer queue logic out of `:app` so it can be unit-tested fast in CI without an emulator.

```
:core-sftp
  ├── model/       RemoteEntry, ConnectionProfile, HostKeyPrompt, TransferTask, TransferState
  ├── config/      SshConfigParser (~/.ssh/config), KnownHostsStore (~/.ssh/known_hosts),
  │                SshCommandParser (extracts user/host/port/-i/-J from active `ssh ...`)
  ├── client/      SftpClient interface + SftpClientFactory
  │                (list, stat, lstat, readStream, writeStream, resume, mkdir, rename,
  │                 copy, delete, chmod, symlink, readlink, realpath)
  ├── transfer/    TransferQueue (concurrency cap, chunked streaming, pause/resume/cancel,
  │                retry with backoff, server-to-server relay pipe, conflict policy)
  └── util/        ShellQuote (POSIX-safe quoting), PathUtils, HumanSize
```

### 2.2 Transport Engine Choice
- **Primary engine (in-process):** **Apache MINA SSHD (`sshd-sftp`)** or **SSHJ (`com.hierynomus:sshj`)** — both Apache-2.0.
  - Gives structured `readdir`/`stat`/byte-range streaming, real progress callbacks, mid-file resume, direct SAF `InputStream`/`OutputStream` piping (no temp file duplication), and server-to-server streaming.
  - **Spike gate (before full UI work):** Verify `minSdk = 24` compatibility, APK size impact, R8/ProGuard rules, Ed25519 + ECDSA + RSA + `curve25519-sha256` support, and keyboard-interactive / passphrase auth on a real Android device.
- **Why not scrape bootstrap `sftp`?** Subprocess scraping breaks on banners, locales, special filenames, lacks reliable byte progress/resume, and forces temp copies for Android `content://` URIs.
- **Future optional bridge:** Reuse bootstrap `ssh` for exotic `ProxyCommand` directives that an in-process JVM client cannot execute directly.

### 2.3 Integration with Existing Kwuo Modules
- **`SessionService` (foreground service):** Owns active `SftpConnectionPool` and `TransferQueue` alongside `SessionRuntime`. Uses the existing foreground notification + wake lock so large transfers survive screen-off and app switching.
- **Room (`KwuoDatabase`):** Persist **non-secret** metadata only:
  - `sftp_connections` (id, label, host, port, username, authType, keyPath, initialPath, lastUsedAtMs) — **never** passwords, passphrases, or OTPs.
  - `sftp_transfers` (id, direction, sourceLabel, sourcePath, destLabel, destPath, totalBytes, transferredBytes, state, error, updatedAtMs) — powers queue recovery/history.
  - Add proper Room `Migration` from v1 → v2 (do not wipe user chat history).
- **Android Keystore (`EncryptedSharedPreferences` or direct Keystore AEAD):** Optional, user-controlled vault **only** if a user explicitly opts to remember a connection credential. Off by default; never backed up (`allowBackup="false"`).
- **SAF (`ActivityResultContracts.OpenMultipleDocuments` / `OpenDocumentTree`):** Stream uploads directly from `ContentResolver.openInputStream(uri)` and downloads directly into the chosen folder via `DocumentFile` / `openOutputStream(uri)`.

---

## 3. Seamless Kwuo UX & Design

Match Kwuo's existing **Chat (light/themed cards)** and **Term (full-screen dark)** design language:

### 3.1 Entry Points
1. **Active SSH session shortcut (hero flow):** When `SessionRuntime.runningCommand` matches `ssh ...`, `SshCommandParser` extracts `user`, `host`, `-p port`, `-i key`, and `-J jump` (without running anything). A **`Files`** button appears in the running-command banner / tab bar—one tap opens SFTP directly to that host.
2. **Header action:** Add **`Files`** entry alongside `Term`, `Search`, `Bin`, `Settings` (or inside a compact overflow menu on narrow screens so header touch targets stay ≥ `48dp`).
3. **Saved / Recent connections & `$HOME`:** Connection drawer listing `~/.ssh/config` hosts, recent SSH hosts from session history, saved profiles, and a **Local (`$HOME` / SAF)** tab.

### 3.2 Multi-Tab SFTP Browser
- **Tab strip** matching Kwuo's `Shell 1` tabs (`prod-api`, `staging`, `Local`, `+`). Each tab keeps its own path, scroll position, selection, and connection state.
- **Top bar:** Back/Up, tappable breadcrumb path segments, refresh, view/sort menu (Name, Size, Modified, Type; Folders first; Show dotfiles), inline filter/search box.
- **Row layout:** File/folder/symlink icon (with target indicator for symlinks), filename, POSIX mode (`-rw-r--r--` / `drwxr-xr-x`), human-readable size, modified timestamp, and selection checkbox/ripple.
- **Multi-select contextual bar (no clutter):**
  - **Download** (to picked SAF folder or `Downloads/Kwuo`)
  - **Upload** (multi-file SAF picker, folder upload, or pick from `$HOME`)
  - **Transfer to…** (send directly to another open SFTP tab — server-to-server)
  - **Copy / Move** (within the same host or across tabs)
  - **Rename** / **Duplicate**
  - **Copy path** (raw path) & **Insert in Chat** (shell-quoted into active session composer)
  - **Permissions (`chmod`)** (owner/group/other checkboxes + octal input, optional recursive for folders)
  - **New folder / New file**
  - **Delete** (guarded by a warm-beige confirmation card matching Kwuo's prompt cards)

### 3.3 Kwuo-Native Host Key & Auth Cards
Reuse Kwuo's existing visual pattern for interactive SSH prompts:
- **Unknown host key:** Warm confirmation card showing host, algorithm (`ED25519`/`ECDSA`/`RSA`), SHA256 fingerprint, and clear **`Trust & Connect`** / **`Cancel`** buttons. Writes to `~/.ssh/known_hosts` only on explicit trust.
- **Changed host key:** High-visibility red warning card showing expected vs. received fingerprint. Connection blocked by default; never silently overwritten.
- **Password / Key passphrase / 2FA prompt:** Masked input field (`PasswordVisualTransformation` + `KeyboardType.Password` + disabled IME suggestions/personalized learning). Cleared from memory immediately after auth attempt. Never persisted or logged.

### 3.4 Built-In File Viewer & Quick Editor
- Tap any reasonably sized text file (e.g. `nginx.conf`, `.env`, `docker-compose.yml`, logs) to open it in-app.
- Features: monospace font (reusing Kwuo's bundled font), line numbers, word-wrap toggle, find-in-file, dirty-state indicator, **Save** with `mtime` conflict check (warns if the file changed on the server while editing), and **`Open larger file externally`** fallback.
- For logs, a one-tap **`Tail in Term`** action sends `tail -f 'quoted-path'` into the linked SSH session (user-triggered).
- Binary/image files show metadata preview (size, MIME guess, permissions) with **Download** / **Share via temp cache** (auto-cleaned).
- Respects `FLAG_SECURE` when enabled.

### 3.5 Resilient Transfer Queue Sheet
Accessible from a floating/toolbar progress pill whenever transfers are active or recent:
- Shows direction icon (`↑` upload, `↓` download, `⇄` server-to-server), filename, progress bar, speed (`MB/s`), ETA, and transferred/total bytes.
- Controls: **Pause**, **Resume** (using byte-offset resume where supported), **Cancel**, **Retry**, **Clear finished**.
- **Conflict resolution:** Prompt once with `Overwrite`, `Skip`, `Keep both (rename)`, plus optional `Apply to remaining`.
- **Optional Chat receipt:** When a transfer initiated from an SSH tab finishes, show a subtle status note in the session (e.g., `Uploaded app.jar → /var/www/app.jar (12.4 MB)`) with `Copy path` / `Open in Term` actions.

### 3.6 Terminal & Chat Synergy
- **`Open Term here`:** From any remote directory, sends `cd 'quoted-path'` into the linked SSH session tab (only when user taps).
- **`Insert path`:** Multi-select files → insert shell-quoted paths directly into the Chat composer.
- **Drag-free simplicity:** From any `Local` or SAF file, `Upload to <active-ssh-host>` in two taps.
- **Zero interference with live TUIs:** SFTP runs on its own SSH transport channel/connection so browsing files never corrupts an active `vim`, `tmux`, or OpenCode session in `FullScreenTerminal`.

---

## 4. Security & Reliability Requirements

| Area | Requirement |
|---|---|
| Host keys | Enforce `~/.ssh/known_hosts`; SHA256 fingerprint confirmation card on first connect; hard block on key mismatch. |
| Secrets | Passwords, passphrases, and OTPs live only in transient char arrays/buffers, cleared after auth; never written to Room, FTS4, logs, or exports. |
| Path handling | Strict POSIX single-quote escaping (`ShellQuote`) for every path passed to Chat/Term; reject/sanitize path traversal on local download destinations. |
| Permissions | No `MANAGE_EXTERNAL_STORAGE` required; use SAF (`OpenDocumentTree` / `OpenMultipleDocuments`) + app-private `$HOME`. |
| Backgrounding | Run transfers inside `SessionService` foreground service with clear notification progress and cancel action. |
| Concurrency | Default 2 concurrent file transfers per host (configurable 1–4); keep directory listing snappy on a dedicated control/SFTP channel. |
| Symlinks | Use `lstat` vs. `stat` so broken symlinks never crash listings; clearly distinguish symlink delete (unlinks link, not target). |
| Error UX | Actionable messages for `EACCES` (permission denied), `ENOSPC` (disk full), auth failure, host-key mismatch, timeout, and dropped connection (with one-tap **Reconnect**). |
| Accessibility | Minimum `48dp` touch targets, TalkBack `contentDescription` on all icon buttons/row states, WCAG-safe contrast across Light/Dark/Midnight/AMOLED themes. |

---

## 5. Phased Implementation Plan

### Phase 1 — Transport Spike & `:core-sftp` Foundation
- [ ] Add `:core-sftp` module to `settings.gradle.kts`.
- [ ] Evaluate and select Apache-2.0 SSH/SFTP library (`sshd-sftp` vs. `sshj`) on `minSdk = 24`, Ed25519/RSA/ECDSA, R8, and APK size; update `NOTICE`.
- [ ] Implement `SshCommandParser`, `SshConfigParser`, `KnownHostsStore`, and `ShellQuote` with JVM unit tests.
- [ ] Implement `SftpClient` interface + real-server integration test (list, stat, upload, download, resume, rename, chmod, delete, symlink).

### Phase 2 — MVP Browser + Upload/Download (Free & Usable)
- [ ] Add `Files` entry point in Kwuo header + one-tap **`Files`** shortcut on active `ssh ...` sessions.
- [ ] Implement `SftpConnectionPool` inside `SessionService`.
- [ ] Build Compose multi-tab SFTP browser: breadcrumb nav, sort/filter/dotfiles, pull-to-refresh, symlink badges, POSIX permissions.
- [ ] Wire Kwuo-native host-key confirmation card and secret-safe auth dialog.
- [ ] Implement single & multi-file **Download** and **Upload** via SAF + `$HOME` picker, with `SessionService` notification progress.

### Phase 3 — Power Features & Polish
- [ ] Multi-select action bar: Copy, Move, Rename, Duplicate, Delete confirmation, `chmod` editor, New folder/file, Copy path, Insert path in Chat, Open Term here.
- [ ] Resilient `TransferQueue` sheet with pause/resume (byte offset), retry, conflict dialog, speed/ETA.
- [ ] Direct **server-to-server streaming** between two open SFTP tabs.
- [ ] Built-in text viewer/editor with line numbers, find, save with `mtime` conflict check, and `Tail in Term`.
- [ ] Room v1 → v2 migration for `sftp_connections` and `sftp_transfers` (non-secret metadata only).

### Phase 4 — Hardening & Ship
- [ ] Device testing across Android 8–16: OpenSSH servers, Daytona/cloud SSH hosts, large files (>1 GB), flaky mobile networks, screen-off transfers, weird filenames (spaces, Unicode, quotes, newlines).
- [ ] Secret-leak audit (unit test asserting auth inputs never hit Room, logs, or exports).
- [ ] TalkBack & contrast pass across all 4 Kwuo themes.
- [ ] Update `README.md`, screenshots, and release notes highlighting **free built-in SFTP**.

---

## 6. Acceptance Criteria (Done When)

- [ ] One tap from an active `ssh user@host` session opens SFTP on that host without re-entering host/user/port/key.
- [ ] Unknown and changed host keys show clear SHA256 fingerprint cards and never silently connect.
- [ ] Multi-file upload/download via SAF works cleanly on large files with screen off and live notification progress, with pause/resume/cancel.
- [ ] Server-to-server transfer streams directly between two open SFTP tabs without duplicating the full file on phone storage.
- [ ] Editing and saving a remote text file warns if modified concurrently on the server.
- [ ] `Insert path in Chat` and `Open Term here` properly shell-quote filenames containing spaces, quotes, `$`, or Unicode.
- [ ] Automated tests confirm zero secrets are persisted or logged.
- [ ] All SFTP features ship free under Apache-2.0 with updated `NOTICE`.
