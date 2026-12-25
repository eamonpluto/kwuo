# Kwuo v2.0: State-of-the-Art Polish & Architecture Specification

**Version:** 2.0 (SOTA Refinement & Parity) · **Date:** 25 December 2026 · **Platform:** Android  
**Application ID:** `dev.kwuo.app` · **Target SDK:** `28` (Route A) · **Compile SDK:** `35` · **Min SDK:** `24`  
**Previous spec:** v1.0 (functional build complete; superseded by this document)

> Kwuo v1 proved the product works on real phones: real PTY, custom-prefix `aarch64` bootstrap, chat-threaded commands, full-screen toggle, multi-tab UI, and `ssh` + OpenCode running end-to-end.  
> **Kwuo v2 is about reaching Termux-grade functional parity and state-of-the-art interaction polish—zero rough edges, zero silent dead ends, zero broken TUIs.**

---

## 1. Non-Negotiable Principles (Unchanged)

1. Real PTY, real persistent shell, zero loss of function.
2. Nothing executes without explicit user action.
3. Smart Match only chooses vetted catalog IDs; never generates or mutates shell commands.
4. Hidden (echo-off) input is never persisted, logged, copied, or sent anywhere except the PTY stdin.
5. Every value substituted into a catalog template is shell-quoted (`ShellQuoter.quote`).
6. No GPL code copied from `termux-app`. Only Apache-2.0 `terminal-emulator` and `terminal-view` are vendored.

---

## 2. Executive Audit: Gaps Found in v1

Every item below was verified directly against the codebase and physical device screenshots (`opencode`, `ssh`, `apt`, `pkg`).

| # | Area | Severity | Root Cause in v1 |
|---|------|----------|------------------|
| 1 | **Blank Full-Screen Terminal (`opencode`)** | **P0 — Critical** | `FullScreenTerminal.kt` spawns a brand-new `TerminalSession(shell, ...)` instead of attaching `TerminalView` to the active PTY running the command. Worse, `TerminalSessionClient.onTextChanged()` is empty (never calls `terminalView.onScreenUpdated()`), so `TerminalView` never redraws. `onDispose` calls `session.finishIfRunning()`, killing the session with `SIGKILL` (`code -9`) when switching back to Chat. |
| 2 | **Alt-Screen Mode & TUI Leakage** | **P0 — Critical** | When `opencode` emits `ESC[?1049h`, Kwuo switches to the blank second `TerminalSession` while the real `opencode` TUI dumps raw frames into the chat card behind it. Detection also misses `ESC[?47h` and `ESC[?1047h` and chunk-split escape sequences. |
| 3 | **Hardcoded 80×24 PTY Geometry** | **P0 — Critical** | `TermuxPtyProcess` defaults to `cols = 80, rows = 24` and never calls `resize()` (`TIOCSWINSZ`). Progress bars, tables, and TUIs wrap/garble horizontally on phone screens. |
| 4 | **One-Shot `bash -c` Instead of Persistent Shell** | **P0 — Critical** | `SessionService` runs a fresh `bash -c cmd` per block instead of one persistent interactive `bash` per tab sourcing `shell/kwuo.bash`. `MarkSplitter` and `BlockAssembler` exist and are unit-tested in `:core-session`, but are not wired into `SessionService`. `export`, aliases, functions, `source ~/.bashrc`, `cd ~`, `cd -`, and background `&` jobs do not persist. |
| 5 | **Shared Process Pointer Across Tabs** | **P1 — High** | `SessionTab` is UI state only. `SessionService` holds a single `activePty` / `activeProcess` / `activeStdin` pointer, so running commands across tabs collides and switching tabs cannot isolate running processes or stdin. |
| 6 | **Missed Interactive Prompts (SSH `yes/no`, Passwords, Menus)** | **P1 — High** | Prompt detection in `MainActivity.kt` only checks `Regex("""\[[yY]/[nN]\]\s*$""")`. It misses SSH host-key prompts (`(yes/no/[fingerprint])?`), `(yes/no)?`, `[yes/no]`, `Password:`, `passphrase`, `Continue?`, `Press Enter`, and numbered menus. Even when matched, it renders subtle chips instead of a high-contrast, unmistakable inline prompt card. |
| 7 | **No Real ANSI Color / Cursor / Progress-Bar Rendering** | **P1 — High** | `AnsiCleaner` strips all ANSI/SGR/CSI codes and collapses `\r` naively. Users lose syntax/diff/error colors (`git diff`, `ls --color`, `pytest`, `apt`), and multi-line/wrapped progress bars (e.g. OpenCode installer) render as broken stacked blocks. |
| 8 | **Broken Extra Keys & Gestures in Full-Screen Terminal** | **P1 — High** | `FullScreenTerminal.kt` stubs out `onCopyTextToClipboard`, `onPasteTextFromClipboard`, `onBell`, `readControlKey`, `readAltKey`, `readShiftKey`, `readFnKey`, `onScale` (pinch-to-zoom), and `onKeyDown` hardware shortcuts. There is no touch extra-keys row (`Esc`, `Ctrl`, `Alt`, `Tab`, arrows, `PgUp`/`PgDn`). |
| 9 | **Hardcoded Terminal Palette & Font Sizing** | **P1 — High** | `FullScreenTerminal.kt` does not apply `KwuoPalette` colors (background, foreground, cursor, 16-color ANSI scheme) to `TerminalView`'s `TerminalColors`, uses hardcoded `setTextSize(32)` px (not density-scaled `sp`), and ignores pinch-to-zoom persistence. |
| 10 | **SSH `Hidden ON` False Positive** | **P2 — Medium** | Over SSH, the local PTY disables echo while the remote PTY handles line echo. `TermuxPtyProcess.isEchoEnabled()` reports `false`, locking the bottom bar into `Hidden ON` even at a normal `root@...:~#` prompt. |
| 11 | **Composer UX & Command Ergonomics** | **P2 — Medium** | Missing shell history navigation (up/down), multi-line editing, drag/paste handling, path/flag autocomplete chips, tab-completion trigger, and visible `cwd` badge inside the thread when directory changes. |
| 12 | **History Persistence & Performance at Scale** | **P2 — Medium** | `SessionStore` writes one monolithic JSON file capped at 200 blocks (re-serializing on every block update and dropping older history). No per-tab persistence, no per-block output size cap (large `cat` or build logs can cause OOM/jank), and no `LazyColumn` scroll-to-bottom pin/jump button during streaming. |
| 13 | **Accessibility, Error Recovery & Polish** | **P2 — Medium** | Missing haptic feedback, TalkBack/content descriptions on icon/action buttons, consistent theme-aware status/navigation bars, `onTrimMemory` handling, export-session-as-markdown/text, and structured error cards with actionable one-tap fixes. |
| 14 | **CI/Test & Release Hardening** | **P2 — Medium** | `release-apk.yml` does not run `:core-session:test` / `:core-catalog:test` before assembling, has no lint/R8 verification gate, and still needs production signing keystore + Play/developer verification metadata outside git. |

---

## 3. Architecture & Fix Specifications

### 3.1 Single Persistent Session Engine (Fixes #1, #2, #3, #4, #5)

**Core rule:** One tab = one `SessionRuntime` owning:
- One persistent `TerminalSession` (from vendored Apache-2.0 `terminal-emulator`) running interactive `bash -l` with `shell/kwuo.bash` sourced and a unique per-session crypto nonce.
- One `MarkSplitter(nonce)` sitting **before** `TerminalEmulator` (or feeding a dedicated chat-block assembler stream) so trusted OSC `133` / `7777` marks never leak into screen cells and untrusted output can never forge marks.
- One `BlockAssembler` producing `StateFlow<List<CommandBlock>>` and `StateFlow<CommandBlock?>` (active block).
- One `TerminalEmulator` screen buffer shared directly between Chat mode and Full-Screen mode.

**Why this eliminates the blank screen and `code -9`:**
- Switching between **Chat** and **Full Terminal** is a **pure UI view swap** over the *same* `TerminalSession` and `TerminalEmulator`—never spawning a second shell and never killing the session on `onDispose`.
- `TerminalSessionClient.onTextChanged()` calls `terminalView.onScreenUpdated()` on the main thread, guaranteeing instant rendering of `opencode`, `vim`, `htop`, `less`, `tmux`, and `ssh`.
- Closing the Full Terminal view returns to Chat while keeping the session alive; exiting the actual process (`exit`, `Ctrl-D`, `kill`) returns cleanly with its real exit code.
- Background tabs keep running independently with live status dots (running / finished / failed / prompt waiting) on each tab chip.

**Alt-screen detection:**
- Read `emulator.isAlternateBufferActive()` directly from `TerminalEmulator` (handles `ESC[?47h`, `ESC[?1047h`, `ESC[?1049h`, and split chunks automatically).
- Offer a configurable user preference in Settings: *Auto-switch to Full Terminal on full-screen apps* (default: **ON**).
- While in Full Terminal on exit from alt-screen (`!isAlternateBufferActive()`), optionally auto-return to Chat with a subtle toast ("Returned to Chat — tap Term to reopen").

### 3.2 Dynamic PTY Geometry (`TIOCSWINSZ`) (Fix #3)

- **In Full Terminal mode:** `TerminalView` computes exact `cols`/`rows` from font metrics and view pixel size (`updateSize()`), propagating `TIOCSWINSZ` immediately on layout, keyboard show/hide, rotation, and font pinch-zoom.
- **In Chat mode:** Compute `cols` from the measured card inner width divided by the monospace glyph advance width (clamped to `[40, 200]`), and call `pty.resize(cols, rows)`.
- Eliminate hardcoded `cols = 80, rows = 24`.

### 3.3 ANSI Color & Progress-Bar Rendering in Chat Cards (Fix #7)

Replace regex-based `AnsiCleaner` as the primary renderer with **two-tier rendering**:
1. **Rich `AnnotatedString` output renderer** driven by `TerminalEmulator`'s cell/row buffer (or a lightweight SGR state machine backed by `KwuoPalette`'s 16-color ANSI theme + 256-color + 24-bit RGB). Preserves bold, italic, underline, dim, inverse, and semantic colors (`git diff`, `ls`, `pytest`, `apt`, `npm`).
2. **In-place line updates for `\r` progress bars** (live rewriting of the active line in the block buffer) so `curl`, `apt`, `pip`, `npm`, and OpenCode installers update smoothly in place instead of stacking wrapped lines.
3. **Plain-text export path** (`Copy`, `Share`, `Search`) automatically uses the stripped text representation without escape sequences.
4. **Wide Unicode & box-drawing support** (Powerline, Braille spinners, OpenCode logo blocks) using a bundled monospace fallback font (e.g., JetBrains Mono / Fira Code or Noto Sans Mono with box-drawing coverage) and accurate grapheme width.

### 3.4 First-Class Interactive Prompt Detection & UI (Fix #6)

Create a dedicated, unit-tested `PromptDetector` in `:core-session`:

| Prompt Type | Patterns (case-insensitive, trailing line of stripped output) | UI Presentation |
|-------------|-------------------------------------------------------------|-----------------|
| **SSH Host Key / Explicit Yes-No** | `\(yes/no(/\[fingerprint\])?\)\??\s*$`, `\[yes/no\]\??\s*$`, `type ['"]?yes['"]?` | High-contrast highlighted prompt card pinned above composer with **`Yes`** (primary) and **`No`** (secondary) buttons; clearly displays the prompt question & fingerprint line. |
| **Short Y/N** | `\[[yY]/[nN]\]\s*$`, `\([yY]/[nN]\)\s*:?\s*$`, `do you want to continue\?` | Same highlighted card with **`Yes`** (`y`), **`No`** (`n`), and **`Enter`** (default option capitalized). |
| **Password / Passphrase / Secret** | `password[^:\n]*:\s*$`, `enter passphrase[^:\n]*:\s*$`, `verification code:\s*$`, `otp:\s*$`, `sudo.*password` | Highlighted **Secret input card** with lock icon, auto-enables Hidden (echo-off) input, masks typing, never logs/stores, and focuses keyboard. |
| **Continue / Press Enter** | `press (enter\|return\|any key)`, `continue\?\s*$` | Single prominent **`Continue (Enter)`** button. |
| **Local Echo Awareness (Fix #10)** | When `isEchoEnabled() == false` AND foreground process is `ssh` AND no password/secret pattern matches | Show `Hidden` as a subtle *non-blocking* indicator with a one-tap toggle ("Remote SSH handles echo") rather than locking the composer into confusing `Hidden ON` mode. Never weaken secret protection when a real password prompt is detected. |

Every prompt card:
- Uses `palette.warning` accent tint / left bar so it is visually unmistakable from normal stdout (never buried in plain text).
- Sends the exact expected token (`yes\n`, `no\n`, `y\n`, `n\n`, `\n`) directly to the active tab's PTY stdin on tap.
- Plays optional subtle haptic feedback (`HapticFeedbackType.TextHandleMove`) when appearing.
- Automatically dismisses once the PTY produces new output past the prompt.

### 3.5 Full-Screen Terminal Parity with Termux (Fixes #8, #9)

Bring `FullScreenTerminal` to full Termux quality:
- **Wire `TerminalSessionClient` completely:**
  - `onTextChanged` → `terminalView.onScreenUpdated()`
  - `onTitleChanged` → update header title with live process/window title (e.g. `opencode — ~`, `vim foo.kt`)
  - `onCopyTextToClipboard` → Android `ClipboardManager` + toast
  - `onPasteTextFromClipboard` → `terminalView.paste()`
  - `onBell` → optional vibration / visual flash (user setting)
  - `onColorsChanged` → reapply theme + terminal cursor state
  - `onSessionFinished` → exit summary block in Chat + clean transition
- **Theme-aware `TerminalColors`:**
  - Map all 4 `KwuoPalette` themes (`Dark`, `Light`, `Midnight`, `AMOLED`) to crisp, high-contrast 16-color ANSI palettes plus background, foreground, and cursor colors (with contrast ratio ≥ 4.5:1).
  - Support dynamic dark/light system bars (`WindowInsetsControllerCompat`).
- **Interactive Extra-Keys Bar:**
  - Configurable two-row or compact scrollable bar matching Termux ergonomics: `Esc`, `Ctrl` (latching), `Alt` (latching), `Tab`, `Home`, `End`, `PgUp`, `PgDn`, `↑`, `↓`, `←`, `→`, `/`, `-`, `|`, `~`, `Shift+Tab`.
  - Visual latch state for `Ctrl` / `Alt` / `Shift` wired through `readControlKey()`, `readAltKey()`, `readShiftKey()`.
- **Pinch-to-Zoom & Font Settings:**
  - Persist font size in `sp` (converted to px via `DisplayMetrics.scaledDensity`) in `KwuoPrefs`.
  - Support pinch-to-zoom via `onScale` (clamped 8–32sp) with a tiny transient size indicator.
- **Hardware Keyboard & Mouse Support:**
  - Proper `Ctrl+C`, `Ctrl+D`, `Ctrl+Z`, `Ctrl+L`, `Ctrl+Shift+C/V`, arrow keys, and volume-key-as-Ctrl/Alt option.
  - SGR mouse mode passthrough so `tmux`, `opencode`, `vim`, and `htop` clicks/scroll work cleanly.
- **Text Selection & Copy Mode:**
  - Long-press text selection handles powered by `TerminalView` + floating copy/paste/share bar.
- **Top Bar Polish:**
  - Show live session title + tab pill, quick Paste button, zoom reset / font menu, and `Chat` button (never destroys the session).

### 3.6 Chat Thread & Composer Polish (Fixes #11, #12, #13)

- **Smart Scroll & Follow-Tail:** Auto-scroll only when already near the bottom; show a floating **`↓ New output`** pill when the user has scrolled up while output streams.
- **Output Block Limits & Virtualization:** Keep a bounded ring buffer per block (e.g., 256 KB display cap with *"View full output in Terminal / Export"* button) so massive build logs never OOM or lag Compose recomposition.
- **Sticky CWD Separator:** Show a compact path divider line only when `cwd` changes between consecutive blocks (instead of repeating it or hiding it completely).
- **Rich Block Actions:** Copy command, copy output, run again, edit in composer, share, pin, collapse/expand, **Open in Full Terminal**, and **Explain exit code** (plain-English help for common codes: `127`, `126`, `130`, `137`, `139`, `255`).
- **Composer Upgrades:**
  - Shell history ↑/↓ buttons (or swipe/chip strip) filtering prior commands.
  - Autocorrect, auto-cap, smart quotes strictly disabled.
  - Tab-completion trigger button in ⌘ mode.
  - Multi-line input support with Shift+Enter (send button runs).
  - Clean empty-state onboarding card with 3 one-tap safe starter actions (`ls -la`, `python --version`, `pkg search`).
- **Persistent Storage (`core-data` / Room):**
  - Upgrade from single 200-block JSON file to Room (SQLite) keyed by `sessionId`, supporting 10,000+ blocks, fast full-text search (FTS4/5), pinned bookmarks, and per-tab `cwd` restoration.
  - Migrate existing `kwuo-session.json` automatically on first launch.
- **Accessibility & Micro-interactions:**
  - `contentDescription` on every icon/chip button, minimum 48dp touch targets for primary controls.
  - Subtle haptics on command start/fail/prompt detection.
  - Export current session thread as clean Markdown or plain text.
- **Error Diagnostics & Recovery Cards:**
  - Signal 9 (`exit 137` / Android Phantom Process Killer): plain explanation + step-by-step ADB / Developer Options fix per Android version.
  - `exit 255` from `ssh`: connection/auth hints.
  - Missing bootstrap / corrupted prefix: one-tap repair action that preserves `$HOME`.

### 3.7 Release & Quality Engineering (Fix #14)

- **CI Gate in `.github/workflows/release-apk.yml`:**
  - Run `:core-session:test`, `:core-catalog:test`, `:core-terminal:terminal-emulator:testDebugUnitTest`, and `:app:lintRelease` before `:app:assembleRelease`.
  - Verify `lib/arm64-v8a/libtermux.so` is present and 16 KB page-size aligned.
  - Keep unit test coverage on `MarkSplitter`, `BlockAssembler`, `PromptDetector`, `AnsiCleaner`, `RiskChecker`, `ShellQuoter`, and `KeywordSearch`.
- **On-Device SOTA Verification Checklist:**
  - [ ] `ssh` host-key prompt renders highlighted **`Yes` / `No`** card; tapping `Yes` connects.
  - [ ] `ssh` normal prompt does **not** lock composer into `Hidden ON`.
  - [ ] `sudo` / `ssh` password prompt triggers **Secret** input card and never stores input.
  - [ ] `opencode` launches directly into crisp, themed, full-screen `TerminalView` matching Termux.
  - [ ] Tapping `Chat` and back to `Term` preserves the running `opencode` session (no blank screen, no `code -9`).
  - [ ] `vim`, `htop`, `less`, and `tmux` all render, resize, accept `Ctrl`/`Esc`/arrows, and scroll cleanly.
  - [ ] `export FOO=bar` and `cd /tmp` persist across consecutive Chat blocks.
  - [ ] Running a long command in Shell 1 while working in Shell 2 has zero state/stdin collision.
  - [ ] `apt install` / `pkg install` progress bars update cleanly in place with colors and zero raw escapes.
  - [ ] `Ctrl-C` interrupts a flooding command (`yes`) within 200ms without freezing UI.
  - [ ] Screen rotation and soft-keyboard show/hide preserve scroll, input, and PTY `TIOCSWINSZ`.
  - [ ] 100k lines of output stays responsive (≥ 55 fps scroll, no OOM).

---

## 4. Phased Implementation Plan

| Phase | Scope | Status | Exit Criterion |
|-------|-------|--------|----------------|
| **Phase 1: Core Session Unification** | Per-tab `SessionRuntime` wrapping single persistent `TerminalSession` + `RawOutputFilter` + `MarkSplitter` + `BlockAssembler`; share `TerminalEmulator` with `FullScreenTerminal`; wire `onTextChanged` → `onScreenUpdated()`; stop killing session on `onDispose`. | **Implemented** (`52527a8`; on-device verification pending) | `opencode`, `vim`, `tmux`, and `ssh` render flawlessly in Full Terminal; switching Chat ↔ Term never kills or blanks the session. |
| **Phase 2: Interactive Prompts & Echo UX** | `PromptDetector` + unit tests; highlighted `Yes`/`No`, `Continue`, and `Secret` prompt cards; smart SSH echo-off UX. | **Implemented** (on-device verification pending) | SSH host-key `yes/no` prompt is unmistakable and one-tap; normal SSH prompts are never falsely locked into `Hidden ON`. |
| **Phase 3: Full-Screen Terminal Parity** | Complete `TerminalViewClient` (copy/paste, bell, latching `Ctrl`/`Alt`/`Shift`, extra-keys bar, pinch-to-zoom, hardware keys, mouse passthrough), palette-mapped 16-color `TerminalColors`, dynamic `TIOCSWINSZ` in both Chat & Full modes. | **Mostly implemented** (Chat-mode dynamic `TIOCSWINSZ` and `Ctrl+Shift+C/V` / volume-key bindings open) | Side-by-side parity with Termux on `opencode`, `vim`, `htop`, and `tmux`. |
| **Phase 4: Rich Chat Output & Composer** | `AnsiParser` → Compose `AnnotatedString` (`AnsiCompose`), 256 KB ring buffer, smart scroll pill (`↓ New output`), sticky `cwd` dividers, history ↑/↓, `TabCompleter` + chips, `ExitCodeExplainer`, `Term` quick action. | **Mostly implemented** (256/TrueColor/bg/inverse SGR, multi-line composer, and bundled box-drawing font open) | OpenCode installer and `git diff` / `apt` render crisp, colorful, and properly wrapped in Chat cards. |
| **Phase 5: Persistence, Polish & CI Gate** | Room + FTS4 (`KwuoDatabase` / `SessionStore`) with legacy `kwuo-session.json` migration; `MarkdownExporter`; tab status dots; CI unit test gate. | **Mostly implemented** (emulator unit tests, `:app:lintRelease`, 16 KB ELF check, haptics, and full on-device checklist pass open) | All 12 verification checks pass on physical hardware. |

### Human-Owned Release Items (Tracked Outside Git)
- Name clearance & licence selection
- Production release signing keystore (`KWUO_KEYSTORE_BASE64`, `KWUO_KEYSTORE_PASS`, `KWUO_KEY_ALIAS`, `KWUO_KEY_PASS`)
- Play / developer verification metadata
- API keys (if smart-match proxy is enabled)
- Spending & beta testers
