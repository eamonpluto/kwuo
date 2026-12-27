# Tasks

> v2.0 core milestones (#1–#11) are complete, including the multi-line composer, dynamic Chat PTY sizing, extended 256/TrueColor SGR, bundled DejaVu Sans Mono fallback font, CI gates, and §3.6 UX polish. Open work tracks [SPEC.md](SPEC.md) v3.0.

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

## Open (v3.0 — Release Readiness & Polish)
| # | Task | SPEC | Status | Done when |
|---|---|---|---|---|
| 12 | On-device soak testing (TUIs, signal 9, API 28 Route A, IMEs) | §1 | Open | Verified on ≥2 physical devices, critical bugs fixed |
| 13 | Braille & Powerline font coverage + CI glyph check | §2 | Open | Spinners & Powerline prompts render without tofu; `NOTICE` updated |
| 14 | Power-user customization (configurable extra keys, fonts, shell defaults) | §3 | Open | Custom extra keys persist as JSON with reset |
| 15 | Security, privacy, backup, SAF, accessibility & diagnostics | §5 | Open | `FLAG_SECURE`, manifest/secret-leak audit, TalkBack pass |
| 16 | Smart match proxy (opt-in) | — | Done (Jev 98% vs KW 49%) | Deployed on Modal, wired in Android, 55-action catalog |
| 17 | Signed public releases & distribution | §4 | Open (human-owned: keystore, licence, dev verification) | Signed APK verified with `apksigner verify` + `SHA256SUMS.txt` |
