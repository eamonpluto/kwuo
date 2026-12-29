# Tasks

> Previous v2.0 core milestones (#1–#11, #16) and SFTP client (`v0.2.0`–`v0.3.6`) are complete.
> Current active work tracks [SPEC.md](SPEC.md) — **Kwuo Top-100 Custom-Prefix APT Repository (GitHub Free Tier)**.

## Active — Top-100 APT Repo ([SPEC.md](SPEC.md))

| # | Task | SPEC | Status | Done when |
|---|---|---|---|---|
| 1 | Commit `bootstrap/packages.txt` (100 curated `aarch64` packages) | §3 | Done | Committed on `main` (100 unique packages) |
| 2 | Audit `release-bootstrap.yml` & live `gh-pages` `apt/` layout and GPG secret names | §3, §4.3 | Done | Pool: `apt/pool/main/`, Release: `Origin/Label: Kwuo`, `Suite/Codename: stable`, `Components: main`, `Architectures: aarch64`, Secret: `KWUO_GPG_PRIVATE_KEY` |
| 3 | Add incremental build workflow (`apt-packages.yml`) with batch selector, live `Packages` skip check, and per-package failure logging | §4.1, §4.2, §4.4 | Done | Added [`.github/workflows/apt-packages.yml`](.github/workflows/apt-packages.yml) with all 12 batches + `all-light` + `publish-only` + `force_rebuild` |
| 4 | Add `publish-repo` job with latest-version `.deb` deduplication, `InRelease`/`Release.gpg` signing, 950 MB size guard, and orphan force-push to `gh-pages` | §4.3 | Done | Implemented in `publish-repo` job of `apt-packages.yml` (warn > 800 MB, fail > 950 MB, orphan force-push) |
| 5 | Run first light batch (`sys-utils` + `shells-ux`) and verify `apt update` + `pkg install` on device | §5 | Open | `ripgrep`, `fzf`, `bat`, `zsh` install cleanly inside Kwuo |
| 6 | Run remaining medium batches (`files-archives`, `editors-text`, `networking`, `git-buildtools`, `data-crypto`, `langs-mid`) | §4.1 | Open | Failures logged/triaged; successful `.deb`s published |
| 7 | Run isolated heavy jobs (`heavy-golang`, `heavy-bun`, `heavy-rust`, `heavy-clang`) within 950 MB Pages budget | §4.1, §4.3 | Open | Fits under 950 MB, or largest deferred toolchain(s) documented in `bootstrap/packages.txt` |
| 8 | Update `README.md` to reflect actual published package count & migration guidance | §5 | Open | `README.md` accurately describes supported `pkg`/`apt` packages + `npm`/`pip` path for others |

## Backlog (Unchanged)

| # | Task | Status | Notes |
|---|---|---|---|
| B1 | On-device SFTP & TUI soak testing (ed25519/ECDSA/RSA, signal 9, IMEs) | Open | Run on ≥2 physical devices |
| B2 | Braille & Powerline font coverage + CI glyph check | Open | Subsetted Nerd Font fallback + `NOTICE` |
| B3 | Power-user customization (extra keys JSON, fonts, shell defaults) | Open | Persist in `KwuoPrefs` with reset |
| B4 | Accessibility & diagnostics sheet | Open | TalkBack, `48dp` targets, `FLAG_SECURE` |
| B5 | Signed public releases & distribution | Open (human-owned) | Keystore, licence, dev verification |
