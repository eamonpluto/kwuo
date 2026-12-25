# Kwuo v3.0 Spec — Release Readiness, Soak Testing & Power-User Polish

> Supersedes the completed v2.0 spec. Kwuo's core architecture (persistent Apache 2.0 `TerminalSession`, `MarkSplitter`/`BlockAssembler`, Compose Chat cards with 256/TrueColor SGR, Room/FTS4, dynamic Chat PTY sizing, multi-line composer, and CI gates) is implemented. This spec tracks the remaining gaps required for a rock-solid public release.

---

## 1. On-Device Soak Testing & Compatibility Matrix

Run structured manual + scripted checks across real Android hardware (target minimum: 1 modern Pixel/AOSP device on Android 14–16, 1 aggressive-OEM device such as Samsung/Xiaomi/OnePlus, and 1 older device on Android 8–10).

### 1.1 Full-Screen TUIs & Alt-Screen Transitions
- **Apps to test:** `vim`/`vi`, `nano`, `less`, `htop`/`top`, `tmux` (with splits), `git log` pager, `ssh` into a Linux host running `vim`/`tmux`.
- **Verify:**
  - Auto-switch into `FullScreenTerminal` on `?1049h` and clean return to Chat on `?1049l`.
  - No stray escape sequences leaked into Chat blocks after exiting a TUI.
  - No duplicate shells spawned; `onDetach()` restores the headless `TerminalSessionClient` reliably.
  - Dynamic PTY resize (`TIOCSWINSZ`) reflows cleanly when rotating the phone, toggling the soft IME, or switching between Chat and Full Terminal.
  - Hardware keyboard shortcuts (`Ctrl+Shift+C`/`V`), volume-key `Ctrl`/`Alt` latching, and pinch-to-zoom font scaling work without hijacking system keys unexpectedly.

### 1.2 Signal 9 (Phantom Process Killer & LMK)
- **Scenarios:**
  - Long-running command (`sleep 600`, `npm install`, `apt upgrade`) with screen off and battery saver enabled.
  - Running >32 child processes inside `tmux`/build scripts on Android 12–16.
- **Verify:**
  - Foreground service + wake lock keep the session alive within OS limits.
  - When killed with exit code `137`, `ExitCodeExplainer` displays the signal 9 card with actionable guidance (battery optimization exemption, Android developer options phantom process setting / `adb` tip).
  - Room/FTS4 history and pinned blocks survive an abrupt process kill with zero corruption.

### 1.3 API 28 Route A Execution Verification
- Confirm `targetSdk = 28` executes binaries extracted into `filesDir/usr/bin` on Android 10–16 without `EACCES` / W^X denials.
- Verify `bootstrap-aarch64.zip` fresh install, `pkg update`, `pkg install`, and Settings **Repair bootstrap** (confirming `$HOME` and `~/.kwuo/` are preserved while `filesDir/usr` is refreshed).
- Confirm `lib/arm64-v8a/libtermux.so` passes 16 KB ELF page-size alignment on a 16 KB-page emulator/device.

### 1.4 IME & OEM Edge Cases
- Test with **Gboard**, **Samsung Keyboard**, and at least one third-party IME (e.g., FlorisBoard / Unexpected Keyboard).
- Verify backspace, enter, arrow/Tab keys, multi-line paste, and secret (`echoOff`) input never leak text into IME suggestions/clipboard or history.
- Verify background persistence under OEM battery managers (and link users to battery-optimization settings when killed).

---

## 2. Braille & Powerline Font Coverage

Currently `app/src/main/res/font/` bundles **DejaVu Sans Mono** (Regular + Bold), which covers box-drawing (`U+2500..U+257F`, 128/128) and block elements (`U+2580..U+259F`, 32/32), but **lacks** Braille (`U+2800..U+28FF`) and Powerline (`U+E0A0..U+E0D4`).

### 2.1 Requirements
- Bundle a permissively licensed (OFL/Apache/MIT) compact monospace font—or subsetted fallback—that covers:
  - **Box drawing:** `U+2500..U+257F`
  - **Block elements:** `U+2580..U+259F`
  - **Braille patterns:** `U+2800..U+28FF` (used by CLI spinners, charts, `btop`)
  - **Powerline symbols:** `U+E0A0..U+E0D4` (used by prompts, `tmux` status bars, `lsd`/`eza`)
- Keep total bundled font size reasonable (target **≤ 1.5 MB** combined; subset if needed, or offer an optional user-imported `.ttf` / `.otf` slot in Settings).
- Candidates: **JetBrains Mono Nerd Font Mono** (subsetted), **Iosevka Term** (custom build), or **DejaVu Sans Mono + Symbols Nerd Font Mono** fallback.
- Update `NOTICE` with the font's license and provenance.

### 2.2 Acceptance Criteria
- Spinners (e.g., `ora`, `rich`, `cargo`), `btop`-style Braille bars, and Powerline prompts render without tofu (`□`) in both Chat cards and `FullScreenTerminal`.
- Glyph-coverage test script in CI verifies required Unicode ranges on the bundled `.ttf` file(s).

---

## 3. Power-User Customization

### 3.1 Configurable Extra Keys Row
- Allow users to customize the extra-keys toolbar in **both** `FullScreenTerminal` and Chat quick-keys row.
- Persist layout as JSON in `KwuoPrefs` with sensible defaults and a **Reset to default** button.
- Support:
  - Reordering, adding, and removing keys (standard symbols, `ESC`, `TAB`, `CTRL`, `ALT`, `SHIFT`, `HOME`, `END`, `PGUP`, `PGDN`, arrows, `F1`–`F12`, `^C`, `^D`, `^Z`, `^L`).
  - Two-row vs. single scrollable row toggle.
  - Optional haptic click toggle on extra-key tap.

### 3.2 Appearance & Editor Ergonomics
- User-selectable font family (`Bundled Mono`, `System Mono`, or imported `.ttf`).
- Independent font size sliders for **Chat cards** and **Full Terminal** (plus pinch-to-zoom sync).
- Configurable theme presets (existing Dark/Light/Midnight/AMOLED) plus optional custom accent color.
- Toggle for `auto-collapse` line threshold (currently fixed at `40` lines).

### 3.3 Shell & Session Defaults
- Configurable default starting directory (`$HOME` vs. last session's `cwd` vs. custom path).
- Toggle to confirm before closing a tab with an active running command.
- Configurable scrollback buffer limit for `TerminalSession` (currently `4000` rows).

---

## 4. Signed Public Releases & Distribution

### 4.1 Human-Owned Prerequisites
Confirm and record before cutting a public beta tag:
- App name clearance and trademark check.
- Open-source licence decision (repo `LICENSE` + third-party `NOTICE`).
- Final `applicationId` (currently `dev.kwuo.app`).
- Release keystore generation, offline backup, and GitHub Actions secrets (`KWUO_KEYSTORE_BASE64`, `KWUO_KEYSTORE_PASS`, `KWUO_KEY_ALIAS`, `KWUO_KEY_PASS`).
- Google/OEM developer verification if distributing outside direct sideload.

### 4.2 Release Pipeline (`release-apk.yml`)
- Trigger on semver tag push (`v*`).
- Gate release publication on:
  - `:core-session:test`
  - `:core-catalog:test`
  - `:core-terminal:terminal-emulator:testDebugUnitTest`
  - `:app:lintRelease`
  - `lib/arm64-v8a/libtermux.so` present and 16 KB ELF aligned
  - `apksigner verify` confirming v2/v3 signatures on the release APK
- Publish GitHub Release with:
  - Signed APK + `SHA256SUMS.txt`
  - Release notes summarizing changes and known issues
  - Matching `bootstrap-aarch64.zip` URL/version pin

### 4.3 Distribution Channels
- **GitHub Releases** (primary direct download).
- **Obtainium** config JSON / README instructions for automatic update tracking.
- **F-Droid / IzzyOnDroid** evaluation (requires reproducible builds and Route A / `targetSdk` policy review).

---

## 5. Additional High-Value Improvements

### 5.1 Security & Privacy Hardening
- Verify `FLAG_SECURE` option (user toggle) to prevent terminal output from appearing in Android recents screenshots.
- Audit all exported components in `AndroidManifest.xml` (ensure no unintended exported services/receivers).
- Add automated unit tests verifying secret (`echoOff`) inputs are never written to Room, FTS4, logs, or Markdown export.

### 5.2 Backup, Export & Restore
- Export/import app settings (theme, extra-keys layout, font size, toggles) as JSON.
- Quick backup helper for `$HOME` dotfiles (`.bashrc`, `.gitconfig`, `.ssh/config` — excluding private keys by default with an explicit warning).

### 5.3 Storage & SAF Integration
- In-app action to pick/attach files from Android's Storage Access Framework (`OpenDocument`) and copy or pass their path cleanly into the composer (shell-quoted).
- Clear cache / storage usage breakdown in Settings (`filesDir/usr`, `$HOME`, Room DB, `~/.kwuo/bin`).

### 5.4 Accessibility (TalkBack & Contrast)
- Audit all icon-only buttons, tab close buttons, and extra-key chips for clear `contentDescription` strings.
- Ensure minimum `48dp` touch targets on header actions, composer toggle, and block action bars.
- Verify WCAG contrast ratios for ANSI colors across all 4 built-in themes (especially Light mode yellow/cyan).

### 5.5 Diagnostics & Opt-In Update Check
- Local-only **Diagnostics sheet** in Settings: app version, ABI, bootstrap status/version, PTY native load state, page size (4 KB vs. 16 KB), and copyable bug-report snippet (no secrets or command history).
- Optional, user-triggered **Check for updates** button querying the GitHub Releases API (no background telemetry).

---

## 6. Exit Criteria for Public Beta (`v0.1.0-beta`)

- [ ] Soak test matrix (§1) completed on ≥2 physical devices with critical bugs resolved.
- [ ] Braille and Powerline glyphs (§2) render cleanly with updated `NOTICE`.
- [ ] Extra-keys customization (§3.1) persisted and resettable.
- [ ] Signed APK built by `release-apk.yml`, verified with `apksigner verify`, and published with `SHA256SUMS.txt` (§4).
- [ ] Accessibility and manifest/secret-leak audits (§5.1, §5.4) complete.
