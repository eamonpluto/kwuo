#!/usr/bin/env bash
set -euo pipefail

# Usage: patch_termux_packages.sh <termux-packages-dir> <pkg-name> <apt-repo-url> <kwuo-repo-gpg-path>
TP_DIR="${1:?missing termux-packages dir}"
PKG_NAME="${2:?missing pkg name}"
APT_REPO_URL="${3:?missing apt repo url}"
KWUO_GPG="${4:?missing kwuo-repo.gpg path}"

echo "=== Patching termux-packages at ${TP_DIR} ==="
echo "  PKG_NAME=${PKG_NAME}"
echo "  APT_REPO_URL=${APT_REPO_URL}"
echo "  KWUO_GPG=${KWUO_GPG}"

# 1. Patch package name in scripts/properties.sh
sed -i "s|^TERMUX_APP__PACKAGE_NAME=\"com.termux\"|TERMUX_APP__PACKAGE_NAME=\"${PKG_NAME}\"|" "${TP_DIR}/scripts/properties.sh"
grep -n "^TERMUX_APP__PACKAGE_NAME=\"${PKG_NAME}\"" "${TP_DIR}/scripts/properties.sh"
grep -n "^TERMUX_APP_PACKAGE=" "${TP_DIR}/scripts/properties.sh"

# 2. Patch apt sources.list URL in packages/apt/build.sh
APT_BUILD_SH="${TP_DIR}/packages/apt/build.sh"
python3 - "$APT_BUILD_SH" "$APT_REPO_URL" <<'PY'
import pathlib, re, sys

p = pathlib.Path(sys.argv[1])
url = sys.argv[2]
text = p.read_text()

new_text, count = re.subn(
    r'echo "deb https://packages-cf\.termux\.dev/apt/termux-main/ stable main"',
    f'echo "deb {url} stable main"',
    text,
)
if count == 0:
    raise SystemExit(f"ERROR: Could not find Termux apt URL in {p}")

new_text = re.sub(
    r'\s*echo "# deb https://packages\.termux\.dev/apt/termux-main/ stable main"\n',
    '\n',
    new_text,
)
p.write_text(new_text)
print(f"Patched {p} ({count} replacement)")
PY
grep -n "sources.list\|stable main" "$APT_BUILD_SH" | head -n 10

# 3. Replace Termux keys in packages/termux-keyring with kwuo-repo.gpg only
KEYRING_DIR="${TP_DIR}/packages/termux-keyring"
rm -f "${KEYRING_DIR}"/*.gpg
cp -f "${KWUO_GPG}" "${KEYRING_DIR}/kwuo-repo.gpg"
cat > "${KEYRING_DIR}/build.sh" <<'EOF'
TERMUX_PKG_HOMEPAGE=https://github.com/eamonpluto/kwuo
TERMUX_PKG_DESCRIPTION="GPG public key for the Kwuo apt repository"
TERMUX_PKG_LICENSE="Apache-2.0"
TERMUX_PKG_MAINTAINER="Kwuo"
TERMUX_PKG_VERSION=1.0.0
TERMUX_PKG_AUTO_UPDATE=false
TERMUX_PKG_SKIP_SRC_EXTRACT=true
TERMUX_PKG_PLATFORM_INDEPENDENT=true
TERMUX_PKG_ESSENTIAL=true

termux_step_make_install() {
	local GPG_SHARE_DIR="$TERMUX_PREFIX/share/termux-keyring"
	rm -rf "$GPG_SHARE_DIR"
	mkdir -p "$GPG_SHARE_DIR" "$TERMUX_PREFIX/etc/apt/trusted.gpg.d"
	install -Dm600 "$TERMUX_PKG_BUILDER_DIR/kwuo-repo.gpg" "$GPG_SHARE_DIR/kwuo-repo.gpg"
	# Remove any old symlinks in trusted.gpg.d
	rm -f "$TERMUX_PREFIX/etc/apt/trusted.gpg.d"/*.gpg
	ln -sf "$GPG_SHARE_DIR/kwuo-repo.gpg" "$TERMUX_PREFIX/etc/apt/trusted.gpg.d/kwuo-repo.gpg"
}
EOF
echo "Replaced termux-keyring contents:"
ls -la "${KEYRING_DIR}"

# 4. Patch packages/termux-tools/build.sh to strip Termux mirror lists & repo-switching command
TOOLS_BUILD_SH="${TP_DIR}/packages/termux-tools/build.sh"
cat >> "$TOOLS_BUILD_SH" <<'EOF'

# Kwuo override: remove Termux mirror lists and repo-switching command
termux_step_post_make_install() {
	echo "Kwuo: removing Termux mirror lists and termux-change-repo"
	rm -rf "$TERMUX_PREFIX/etc/termux/mirrors"
	rm -f "$TERMUX_PREFIX/bin/termux-change-repo"
	rm -f "$TERMUX_PREFIX/share/man/man1/termux-change-repo.1"*
}
EOF
echo "Appended kwuo mirror-removal hook to ${TOOLS_BUILD_SH}"
