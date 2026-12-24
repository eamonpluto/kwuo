# Kwuo Implementation Handover

**Repo:** `https://github.com/eamonpluto/kwuo` (branch `main`, latest before handover: `5c10e65`)
**Application ID:** `dev.kwuo.app` · **Target SDK:** `28` (SPEC §4.2 Route A) · **Compile SDK:** `35` · **Min SDK:** `24`
**Licence:** Apache 2.0 (`LICENSE`, `NOTICE`)
**Built APK:** `app/build/outputs/apk/release/app-release.apk` (signed with local dev keystore `/home/antigravity/.kwuo-release.jks` via gitignored `keystore.properties` — **replace before public release**)

---

## 1. Current State (Done & Verified)

| Module / Area | Status | Notes |
|---|---|---|
| `core-exec` | Done | `ExecutionProvider`, `SessionSpec`, `PtySession` interfaces (SPEC §7.2) |
| `core-session` | Done & tested | `MarkSplitter`, `BlockAssembler`, `RiskChecker` (`MarkSplitterTest` passes on `tests/fixtures/session.bin`, `RiskCheckerTest` passes all 22 cases in `data/risk_cases.json`) |
| `core-catalog` | Done & tested | `ShellQuoter`, `KeywordSearch`, `DefaultCatalog` (`CatalogTest` passes) |
| `core-terminal/terminal-emulator` | Vendored & tested | Apache 2.0 from `termux/termux-app`. Unit tests pass. `ndkBuild` enabled conditionally when `ANDROID_NDK_HOME` or `/opt/android-sdk/ndk` exists |
| `core-terminal/terminal-view` | Vendored & compiled | Apache 2.0 from `termux/termux-app` |
| `app` (`MainActivity.kt`, `KwuoTheme.kt`, `SessionService.kt`, `SessionStore.kt`) | Built & phone-tested | Flat, borderless, no-gradient Compose UI; 4 themes (Dark, Light, Midnight, AMOLED); foreground service + ongoing notification; atomic JSON session persistence; streaming output; interactive stdin + manual Hidden (echo-off) toggle; `[y/N]` prompt detection; Wake lock toggle; signal 9 (exit 137) & exit 127 guidance cards; Copy/Run again/Edit/Share/Pin/Collapse; auto-collapse > 40 lines; inline search; `~/.kwuo/bin` restore dialog; Clear history; opt-in Smart Match toggle (defaults OFF) |
| Shell integration (`shell/kwuo.bash`) | Desktop-tested | `python3 tests/test_shell.py` → `PASS` |
| Secrets | Clean | `JEV_API_KEY-vvnniz.txt` never read/committed; `*API_KEY*`, `*.env`, `*.jks`, `*.keystore`, `keystore.properties` are in `.gitignore` |

---

## 2. Hard Rules (from `AGENTS.md`)

1. Real PTY, real shell, no loss of function. Nothing runs without the user's action.
2. Guesses never change what a command does. Smart match only chooses catalog IDs.
3. Never store or send hidden (echo-off) input. No secrets in the repo.
4. Shell-quote every value put into a catalog blank (`ShellQuoter.quote`).
5. Do not copy GPL code from `termux-app`. `terminal-emulator` and `terminal-view` are Apache 2.0.

---

## 3. Remaining Features & Implementation Plan

### A. Android NDK & Native PTY (`libtermux.so`) — *Highest priority for real terminal*
- **Current gap:** `SessionService` executes one-shot `ProcessBuilder("/system/bin/sh", "-c", cmd)` because `/opt/android-sdk/ndk` was not installed in the build VM.
- **What breaks without it:** `isatty() == false` (no default ANSI colors, block-buffered stdout), no persistent shell state (`export`, aliases, functions, `&` background jobs), no proper `SIGINT`/`SIGTSTP` foreground process-group signaling, no `termios` echo-off auto-detection, no `TIOCSWINSZ` window sizing, garbled `\r` progress bars, and no live OSC `133`/`7777` mark stream.
- **Steps to implement:**
  1. Install Android NDK (via `sdkmanager "ndk;<version>"` or Android Studio SDK Manager) and set `ANDROID_NDK_HOME`. `core-terminal/terminal-emulator/build.gradle` already checks for it and will compile `src/main/jni/termux.c` into `libtermux.so`.
  2. Implement `SystemShellProvider : ExecutionProvider` in `:core-exec` (or `:app`) wrapping `JNI.createSubprocess(...)` / `TerminalSession` with `FileInputStream` / `FileOutputStream` over the PTY master fd.
  3. Wire `PtySession.output` → `MarkSplitter(nonce)` → `BlockAssembler` inside `SessionService`.
  4. Replace manual `cd` handling and `ProcessBuilder` with the persistent PTY shell.
  5. Use `termios` echo state (`isEchoEnabled()`) to auto-toggle the Hidden password input mode.
  6. Forward `Ctrl-C` (`\u0003` / `SIGINT`), `Ctrl-D` (`\u0004`), `Tab` (`\t`), `Esc` (`\u001b`), and arrow keys directly to the PTY stdin.

### B. Custom-Prefix `aarch64` Bootstrap Repo (SPEC §9, Task 5)
- **Current gap:** Running `pkg update && pkg upgrade -y` on a phone fails with `/system/bin/sh: pkg: inaccessible or not found` (exit 127). Android's `/system/bin/sh` has no `pkg`, `apt`, `git`, `tmux`, `openssh`, or `nodejs-lts`.
- **Steps to implement (separate pipeline/repo):**
  1. Pin a `termux-packages` commit.
  2. Set `TERMUX_APP__PACKAGE_NAME=dev.kwuo.app` (prefix `/data/data/dev.kwuo.app/files/usr`).
  3. Build `aarch64` first in the official `termux-packages` Docker builder container.
  4. Verify 16 KB ELF alignment.
  5. Generate and GPG-sign the apt repository index.
  6. Host the static apt repo (e.g. GitHub Releases / Pages / Cloudflare R2).
  7. Generate the bootstrap `.zip` archive from that repo.
  8. Add first-launch bootstrap extraction in Kwuo (`LocalUserlandProvider.prepare(progress)`) into `filesDir/usr`, set `PREFIX`, `PATH`, `LD_LIBRARY_PATH`, and source `shell/kwuo.bash` on interactive bash startup.

### C. Full-Screen Terminal Mode (SPEC §6.4, Task 10) — *Previously deferred*
- Auto-switch to `com.termux.view.TerminalView` when a program enters the alternate screen (`\u001b[?1049h` / `TerminalEmulator.isAlternateBufferActive()`), e.g., `vim`, `htop`, `less`, `tmux`.
- Add a manual toggle in the top bar for programs that don't use alt-screen.
- On exit, append a one-line summary block to the chat thread.

### D. Smart Match Proxy (SPEC §10.7, Task 12)
- **Current state:** Opt-in toggle exists in Settings (defaults OFF), backed by `KwuoPrefs.isSmartMatchEnabled()`.
- **Steps to implement:**
  1. Add a small proxy server (`match-proxy/`) keeping the API key server-side (never ship API keys in the APK).
  2. Send only the user's Ask query + catalog IDs/labels; return **only** a catalog ID (never raw shell commands).
  3. Benchmark against offline `KeywordSearch` on 100 test requests; keep only if it beats keyword search.

### E. Production Release & Hardening (SPEC §4.3, Task 13)
- Replace `/home/antigravity/.kwuo-release.jks` (password `kwuo-dev-change-me`) with a permanent production keystore stored securely outside git.
- Complete Android developer verification & package name (`dev.kwuo.app`) registration before public distribution.
- Add `Room` (`core-data/`) if history grows beyond the 200-block atomic JSON cap in `SessionStore.kt`.
- Verify all items in SPEC §8.5 on physical devices: `\r` progress bars, cursor movement, 100k lines, binary output, wide Unicode, heredocs, background `&` jobs, `exec bash`, nested `ssh`, Ctrl-C during output, and screen rotation while running.

### F. Multiple Session Windows / Tabs (SPEC §6.3)
- Refactor `SessionService` to hold `sessions: Map<String, SessionState>` + `activeSessionId` so each window has its own `cwd`, `blocks`, running process/stdin, and scroll state.
- Add a minimal tab/window switcher in the top bar with `+` (new window) and close actions.
- Persist each session's history in `SessionStore` keyed by `sessionId`.
- Connect to long-running commands: keep a running command alive in one window while opening a fresh shell in another.

---

## 4. Build & Test Commands

```bash
# Shell integration test
python3 tests/test_shell.py

# Pure-Kotlin unit tests (MarkSplitter, RiskChecker, ShellQuoter, KeywordSearch)
gradle :core-session:test :core-catalog:test --no-daemon

# Vendored Apache-2.0 terminal-emulator unit tests
gradle :core-terminal:terminal-emulator:testDebugUnitTest --no-daemon

# Signed release APK (uses local gitignored keystore.properties or KWUO_KEYSTORE_* env vars)
gradle :app:assembleRelease --no-daemon
# Output: app/build/outputs/apk/release/app-release.apk
```
