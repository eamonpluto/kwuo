# SPEC — Kwuo Top-100 Custom-Prefix APT Repository (GitHub Free Tier)

> **Status:** Ready for implementation (handoff spec).
> **Owner:** Public GitHub repo `eamonpluto/kwuo` (100% GitHub free tier).
> **Single source of truth:** [`bootstrap/packages.txt`](bootstrap/packages.txt) (100 `aarch64` Termux package names: 23 already built + 77 new).

---

## 1. Goal

Expand Kwuo's custom-prefix APT repository (`https://eamonpluto.github.io/kwuo/apt/`) from **23** to **100** curated CLI packages so migrating Termux users can install the tools they actually use via `pkg install <name>` / `apt install <name>`.

**Important user model:** Users do **not** download all 100 packages on install. They download the Kwuo APK + the starter bootstrap (base shell, `apt`/`pkg`, core utils), and only fetch individual `.deb` files when they explicitly run `pkg install <name>`.

---

## 2. Hard Constraints (GitHub Free Tier)

| Constraint | Limit | Required Mitigation |
|---|---|---|
| GitHub Pages repo size | ~1 GB soft limit | Keep **only the latest version** of each `.deb`. Fail/warn in CI if `apt/` exceeds **900 MB**. |
| GitHub Pages git history | Bloats on binary updates | **Squash / force-push** `gh-pages` (single orphan commit per publish) so old `.deb`s never accumulate in git history. |
| GitHub Pages bandwidth | ~100 GB/month soft limit | Expected ~20–40 MB per typical user install → ~2,500–5,000 installs/month. No change needed. |
| GitHub Actions minutes | Free & unlimited (public repo) | Standard `ubuntu-latest` runners only. No paid/larger runners. |
| GitHub Actions job limits | 6 hours max, ~14 GB free disk | Split builds into **small batches**. Isolate heavy toolchains (`clang`, `rust`, `golang`, `bun`) into their own jobs. |
| Secrets | No secrets in repo | Keep APT GPG private key exclusively in GitHub Actions secrets. Public key stays at [`bootstrap/kwuo-repo.gpg`](bootstrap/kwuo-repo.gpg). |
| Custom prefix | `dev.kwuo.app` (not `com.termux`) | Every `.deb` MUST be compiled for Kwuo's custom prefix via `termux-packages` `build-package.sh`. Do NOT copy upstream `com.termux` `.deb`s. |

---

## 3. Existing Repo State

| Path / Resource | Purpose |
|---|---|
| `bootstrap/packages.txt` | Curated top-100 CLI package list (23 existing + 77 new, grouped with `#` comments). |
| `bootstrap/kwuo-repo.gpg` | Public GPG key trusted by Kwuo's `apt`. |
| `.github/workflows/bootstrap.yml` | Current custom-prefix build workflow (`PKGS=(...)` arrays, `APT_REPO_URL: https://eamonpluto.github.io/kwuo/apt/`). |
| `.github/workflows/release-bootstrap.yml` | Existing bootstrap release/publish workflow. Inspect it before editing so signing secret names and `gh-pages` layout match exactly. |
| `https://eamonpluto.github.io/kwuo/apt/` | Live APT repository served from GitHub Pages (`gh-pages`). |

### Already Built (23 packages)
`bash`, `coreutils`, `termux-keyring`, `termux-tools`, `apt`, `dash`, `findutils`, `grep`, `sed`, `gawk`, `tar`, `gzip`, `xz-utils`, `curl`, `openssh`, `git`, `tmux`, `python`, `nano`, `vim`, `nodejs-lts`, `htop`, `jq`

---

## 4. Target Architecture

### 4.1 Batch Plan (stay well under 6h & 14 GB disk per job)

Group the 77 new packages from `bootstrap/packages.txt` into independent batches so any failed batch or package can be retried cleanly without redoing the rest:

| Batch | Packages | Expected Build Weight |
|---|---|---|
| `shells-ux` | `zsh`, `fish`, `starship`, `fzf`, `zoxide`, `bat`, `eza`, `fd`, `ripgrep` | Light–medium |
| `files-archives` | `unzip`, `zip`, `p7zip`, `zstd`, `bzip2`, `rsync`, `tree`, `ncdu`, `duf`, `mc`, `yazi` | Light–medium |
| `editors-text` | `neovim`, `micro`, `less`, `diffutils`, `patch`, `yq`, `dos2unix` | Light–medium |
| `networking` | `wget`, `aria2`, `dnsutils`, `nmap`, `netcat-openbsd`, `socat`, `traceroute`, `mtr`, `iproute2`, `iperf3`, `httpie`, `sshpass`, `mosh`, `rclone` | Medium |
| `git-buildtools` | `gh`, `lazygit`, `git-delta`, `make`, `cmake`, `ninja`, `pkg-config`, `autoconf`, `automake`, `libtool`, `gdb` | Medium |
| `data-crypto` | `sqlite`, `gnupg`, `openssl-tool`, `age`, `pass`, `qrencode`, `exiftool` | Light–medium |
| `sys-utils` | `btop`, `fastfetch`, `procps`, `lsof`, `strace`, `file`, `which`, `cronie`, `man` | Light |
| `langs-mid` | `ruby`, `perl`, `php`, `lua54`, `uv` | Medium–heavy |
| `heavy-golang` | `golang` | Heavy (isolated job) |
| `heavy-bun` | `bun` | Heavy (isolated job) |
| `heavy-rust` | `rust` | Very heavy (isolated job) |
| `heavy-clang` | `clang` | Very heavy (isolated job; biggest `.deb` + `libllvm`) |

> **Note:** If `clang` + `rust` push the total `apt/` directory past **900 MB**, defer the largest optional toolchain(s) and keep the rest under the 1 GB GitHub Pages limit. Document whichever packages are deferred in `bootstrap/packages.txt` (commented out with reason).

### 4.2 Incremental Build Logic

Each build job MUST:
1. Read its assigned package list (or filter `bootstrap/packages.txt`, ignoring blank lines and `#` comments).
2. Download the **current live `Packages` index** from `https://eamonpluto.github.io/kwuo/apt/` (or from the existing `gh-pages` branch checkout) and parse already-present `Package:` names.
3. **Skip** any package already published in the live repo unless `force_rebuild: true` is passed via `workflow_dispatch`.
4. Pre-seed `termux-packages/output/` with existing `.deb`s from the live repo so dependency resolution doesn't needlessly recompile already-built dependencies.
5. Build each missing package with:
   ```bash
   ./build-package.sh -I -a aarch64 "${pkg}"
   ```
   Wrap each package build with error handling so a single failure is recorded to `build-failures.txt` (uploaded as a job artifact) and does **not** abort the remaining packages in the batch.
6. Upload all newly built `.deb`s (and any newly built dependency `.deb`s) as a workflow artifact named `kwuo-debs-<batch>`.

### 4.3 Publishing to `gh-pages` (Latest Version Only + Flat Git History)

A single `publish-repo` job (runs after build jobs finish, `if: always()` so successful batches still publish):
1. Checks out the existing `gh-pages` branch (or downloads existing `apt/` directory).
2. Copies all new `.deb` files from the batch artifacts into `apt/pool/` (or whatever exact directory layout `release-bootstrap.yml` already uses — **preserve existing layout**).
3. **Deduplicates by package name:** for each `Package`, keep **only the single highest/latest version** `.deb` and delete older versions.
4. Regenerates APT metadata:
   - `dpkg-scanpackages` → `Packages` and `Packages.gz`
   - `Release` (with MD5/SHA1/SHA256 checksums, `Origin`, `Label`, `Architectures: aarch64`, `Date`)
   - GPG-sign `InRelease` and `Release.gpg` using the existing repository signing secret.
5. **Size budget guard:** computes `du -sm apt/`.
   - Prints total size and top 20 largest `.deb` files in the GitHub Actions job summary.
   - Emits a warning if > **800 MB**.
   - Fails the publish step before pushing if > **950 MB** (prevents breaking GitHub Pages).
6. **Flat git history:** creates a clean orphan commit containing the updated `gh-pages` contents (preserving non-`apt/` files if any exist on `gh-pages`) and force-pushes to `gh-pages` so git history never accumulates old binary `.deb`s.

### 4.4 Triggering

Support `workflow_dispatch` with:
- `batch`: `all-light` | `shells-ux` | `files-archives` | `editors-text` | `networking` | `git-buildtools` | `data-crypto` | `sys-utils` | `langs-mid` | `heavy-golang` | `heavy-bun` | `heavy-rust` | `heavy-clang` | `publish-only`
- `force_rebuild`: boolean (default `false`)

Do **not** enable a daily cron schedule until all 100 packages are cleanly building once.

---

## 5. Verification Checklist

1. **Workflow syntax & dry run:** Validate YAML and run a small batch first (e.g., `sys-utils` or `shells-ux`).
2. **APT index integrity:** Verify `curl -fsSL https://eamonpluto.github.io/kwuo/apt/.../InRelease` downloads and passes `gpg --verify` against `bootstrap/kwuo-repo.gpg`.
3. **Size budget:** Confirm total `apt/` size is **< 950 MB** (ideally **< 850 MB**) and `gh-pages` has a single/flat commit history.
4. **On-device smoke test (inside Kwuo):**
   - `apt update` succeeds with zero GPG or prefix errors.
   - `pkg install ripgrep fzf bat zsh gh` installs and runs cleanly.
   - Check at least one heavy package if included (e.g., `pkg install neovim` or `pkg install golang`).
5. **README update:** Once live, update `README.md` to accurately mention the curated 100-package APT repo (and note that standalone Node/Python/binary CLIs like `opencode` can be installed via `npm`/`pip`/release binaries).
