<p align="center">
  <img src="design/kwuo-logo.svg" alt="Kwuo" width="260" />
</p>

<p align="center">
  An Android terminal that reads like a chat — real PTY, real shell, zero loss of function.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android-3DDC84?logo=android&logoColor=white" alt="Platform: Android" />
  <img src="https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin + Jetpack Compose" />
  <a href="LICENSE"><img src="https://img.shields.io/github/license/eamonpluto/kwuo" alt="License" /></a>
  <a href="https://github.com/eamonpluto/kwuo/releases"><img src="https://img.shields.io/github/v/release/eamonpluto/kwuo?include_prereleases" alt="Latest Release" /></a>
</p>

---

## Screenshots

<p align="center">
  <img src="docs/screenshots/screenshot-1.jpg" width="30%" alt="Kwuo screenshot 1" />
  <img src="docs/screenshots/screenshot-2.jpg" width="30%" alt="Kwuo screenshot 2" />
  <img src="docs/screenshots/screenshot-3.jpg" width="30%" alt="Kwuo screenshot 3" />
</p>
<p align="center">
  <img src="docs/screenshots/screenshot-4.jpg" width="30%" alt="Kwuo screenshot 4" />
  <img src="docs/screenshots/screenshot-5.jpg" width="30%" alt="Kwuo screenshot 5" />
  <img src="docs/screenshots/screenshot-6.jpg" width="30%" alt="Kwuo screenshot 6" />
</p>

## Features

- **Chat-style command blocks** — Persistent `TerminalSession` blocks rendered in Jetpack Compose with full ANSI 256/TrueColor SGR support.
- **Full-screen terminal** — Seamless switch into raw TUI/alt-screen mode powered by the Apache 2.0 Termux `terminal-emulator` and `terminal-view` modules.
- **Ask mode & action catalog** — Offline keyword search over 55 curated Android terminal actions with shell-quoted blanks and a risk checker before anything runs.
- **Opt-in Smart Match** — Optional Modal + TypeSafe Jev proxy (`match-proxy/`) that picks only a valid catalog ID (never invents or executes shell commands). Off until the user explicitly consents, with a 2-second timeout, secret-pattern guard, no-reorder touch protection, and persistent per-IP/per-install/global rate limits.
- **Free built-in SFTP client** — Multi-tab remote & Local file browser (`:core-sftp`, powered by Apache-2.0 SSHJ) with one-tap **Files** access from active `ssh` sessions, `~/.ssh/config` & `known_hosts` SHA256 verification, secret-safe auth prompts, SAF upload/download, direct server-to-server transfers, pause/resume queue, `chmod`, symlink badges, and an inline text editor with `mtime` conflict detection.
- **Termux-compatible aarch64 bootstrap & APT repo** — HTTPS-verified `bash`, `apt`, and `pkg` environment backed by a signed custom-prefix APT repository (`https://eamonpluto.github.io/kwuo/apt/`, **89/100** curated CLI packages live / **496** total indexed packages including dependencies, ~507 MB). Install tools on demand with `pkg install <name>` or `apt install <name>` (e.g. `ripgrep`, `fzf`, `bat`, `zsh`, `neovim`, `gh`, `golang`, `bun`). Standalone Node/Python/binary CLIs (e.g. `opencode`) can be installed via `npm`, `pip`, or upstream release binaries.
- **Power-user essentials** — Multi-line composer, quick keys row, swipe reply, pins, Room/FTS4 history search, Bin (safe trash), and Markdown export.

## Project Structure

| Module / Path | Purpose |
|---|---|
| `app/` | Android app (Kotlin + Jetpack Compose UI, `SessionService`, `SftpManager`, `SftpScreen`, `BootstrapManager`) |
| `core-catalog/` | Action catalog (`DefaultCatalog`), `KeywordSearch`, `ShellQuoter`, and `SmartMatchClient` |
| `core-session/` | `MarkSplitter`, `AnsiParser`, `RiskChecker`, `CommandBlock`, `PromptDetector`, and Markdown export |
| `core-sftp/` | Pure Kotlin/JVM SFTP client (`SshjSftpClient`, `LocalSftpClient`, `SshCommandParser`, `SshConfigParser`, `KnownHostsStore`, `TransferQueue`, `ShellQuote`) |
| `core-exec/` | PTY execution layer |
| `core-terminal/` | Vendored Apache 2.0 `terminal-emulator` and `terminal-view` |
| `data/` | Seed `catalog.json` (55 actions) and `risk_cases.json` |
| `match-proxy/` | Optional Modal + TypeSafe Jev Smart Match proxy (`modal_app.py`) and local Node fallback (`server.mjs`) |
| `shell/` | `kwuo.bash` shell integration (OSC 133/7777 marks) |

## Design Principles

- **Real shell, real PTY** — Nothing runs without user action.
- **Safe by default** — Every blank filled into a catalog command is shell-quoted; Smart Match can only choose catalog IDs.
- **Privacy first** — No secrets in the repo or APK, `allowBackup="false"`, and Smart Match stays off until explicit consent.

## Build & Run

```bash
./gradlew assembleDebug
```

See [TASKS.md](TASKS.md) for project status and [match-proxy/README.md](match-proxy/README.md) for deploying the optional Smart Match proxy.

## License

See [LICENSE](LICENSE) and [NOTICE](NOTICE). `terminal-emulator` and `terminal-view` are Apache 2.0.
