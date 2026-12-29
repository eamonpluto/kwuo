# Tasks

> v2.0 core milestones (#1–#11) are complete. Current active work tracks [SPEC.md](SPEC.md) — **Kwuo First-Class SFTP Client**.

## Completed (v2.0)
| # | Task | Status |
|---|---|---|
| 1 | Gradle project, modules | Done |
| 2 | PTY + Apache 2.0 emulator, raw terminal screen | Done |
| 3 | MarkSplitter compiled and tested on fixture | Done |
| 4 | Persistent TerminalSession blocks in Compose list | Done |
| 5 | Custom-prefix aarch64 bootstrap (`bash`, `apt`, `pkg`) | Done |
| 6 | Multi-line composer, ⌘/Ask toggle, quick keys row | Done |
| 7 | Result menu, swipe reply, pins | Done |
| 8 | Offline catalog + keyword search | Done |
| 9 | Risk checker (`risk_cases.json` passes) | Done |
| 10 | Full screen, long jobs, signal 9 help, hardware shortcuts | Done |
| 11 | Bin, Room/FTS4 search, attach, storage, Markdown export | Done |
| 16 | Smart match proxy (opt-in) | Done (Jev 98% vs KW 49%) |

## Active — SFTP Client (SPEC.md)
| # | Task | SPEC | Status | Done when |
|---|---|---|---|---|
| 18 | `:core-sftp` module + SSH/SFTP engine (`sshj`, Apache-2.0) | §2.1–2.2 | In progress | Module compiles; `SshCommandParser`, `SshConfigParser`, `KnownHostsStore`, `ShellQuote`, `TransferQueue` unit tests pass |
| 19 | `SessionService` `SftpConnectionPool` + Room v1→v2 migration | §2.3, §4 | Open | Non-secret `sftp_connections` & `sftp_transfers` tables persisted; connections survive UI churn; foreground notification tracks active transfers |
| 20 | Multi-tab SFTP browser + Kwuo-native host-key & auth cards | §3.1–3.3 | Open | Breadcrumbs, sort/filter/dotfiles, multi-select, `chmod`, symlink badges, SHA256 host-key prompt, secret-safe password/passphrase prompt |
| 21 | SAF Upload/Download, Transfer Queue sheet & server-to-server | §3.5 | Open | Streaming SAF upload/download, pause/resume/cancel/retry, conflict dialog, direct tab-to-tab transfer |
| 22 | Built-in file viewer/editor + Chat/Term synergy | §3.4, §3.6 | Open | Text editor with line numbers, find, `mtime` conflict check, `Tail in Term`, `Insert path in Chat`, `Open Term here`, active `ssh` **Files** shortcut |
| 23 | Security audit, `NOTICE`, & device verification | §4–§6 | Open | Zero secrets persisted/logged, `NOTICE` updated with SFTP deps, tested on Android 8–16 |

## Backlog (Release Readiness)
| # | Task | Status | Notes |
|---|---|---|---|
| 12 | On-device soak testing (TUIs, signal 9, API 28 Route A, IMEs) | Open | Run on ≥2 physical devices |
| 13 | Braille & Powerline font coverage + CI glyph check | Open | Subsetted Nerd Font fallback + `NOTICE` |
| 14 | Power-user customization (extra keys JSON, fonts, shell defaults) | Open | Persist in `KwuoPrefs` with reset |
| 15 | Accessibility & diagnostics sheet | Open | TalkBack, `48dp` targets, `FLAG_SECURE` |
| 17 | Signed public releases & distribution | Open (human-owned) | Keystore, licence, dev verification |
