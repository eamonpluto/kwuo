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
	rm -f "$TERMUX_PREFIX/etc/apt/trusted.gpg.d"/*.gpg
	ln -sf "$GPG_SHARE_DIR/kwuo-repo.gpg" "$TERMUX_PREFIX/etc/apt/trusted.gpg.d/kwuo-repo.gpg"
}
EOF
echo "Replaced termux-keyring contents:"
ls -la "${KEYRING_DIR}"

# 4. Patch packages/termux-exec/build.sh at source (before compilation)
EXEC_BUILD_SH="${TP_DIR}/packages/termux-exec/build.sh"
cat >> "$EXEC_BUILD_SH" <<'EOF'

# Kwuo override: replace remaining /data/data/com.termux references in source before compilation
termux_step_post_get_source() {
	echo "Kwuo: scanning termux-exec source for /data/data/com.termux"
	grep -rn "/data/data/com.termux" "$TERMUX_PKG_SRCDIR" || true
	find "$TERMUX_PKG_SRCDIR" -type f -exec grep -Il "/data/data/com.termux" {} + | while read -r f; do
		sed -i "s|/data/data/com\.termux|${TERMUX_APP__DATA_DIR}|g" "$f"
	done
}
EOF
echo "Added source patch hook to ${EXEC_BUILD_SH}"

# 5. Patch packages/termux-tools/build.sh at source (before compilation) and preserve TERMUX_PKG_CONFFILES
TOOLS_BUILD_SH="${TP_DIR}/packages/termux-tools/build.sh"
python3 - "$TOOLS_BUILD_SH" <<'PY'
import pathlib, sys

p = pathlib.Path(sys.argv[1])
text = p.read_text()

source_hook = '''
# Kwuo override: replace com.termux and /data/data/com.termux references in source before configure/compilation
termux_step_post_get_source() {
	echo "Kwuo: scanning termux-tools source for com.termux"
	grep -rn "com\.termux" "$TERMUX_PKG_SRCDIR" || true
	find "$TERMUX_PKG_SRCDIR" -type f -exec grep -Il "/data/data/com.termux" {} + | while read -r f; do
		sed -i "s|/data/data/com\.termux|${TERMUX_APP__DATA_DIR}|g" "$f"
	done
	find "$TERMUX_PKG_SRCDIR" -type f -exec grep -Il "com.termux" {} + | while read -r f; do
		sed -i "s|com\.termux|${TERMUX_APP__PACKAGE_NAME}|g" "$f"
	done
}
'''

post_install = '''termux_step_post_make_install() {
	TERMUX_PKG_CONFFILES="$(cat "$TERMUX_PKG_BUILDDIR/conffiles")"
	echo "Kwuo: removing Termux mirror lists and termux-change-repo"
	rm -rf "$TERMUX_PREFIX/etc/termux/mirrors"
	rm -f "$TERMUX_PREFIX/bin/termux-change-repo"
	rm -f "$TERMUX_PREFIX/share/man/man1/termux-change-repo.1"*
}'''

old_post_install = '''termux_step_post_make_install() {
	TERMUX_PKG_CONFFILES="$(cat "$TERMUX_PKG_BUILDDIR/conffiles")"
}'''

if old_post_install not in text:
    raise SystemExit("ERROR: Expected termux_step_post_make_install block not found in termux-tools/build.sh")

text = text.replace(old_post_install, post_install, 1) + source_hook
p.write_text(text)
print(f"Patched {p}")
PY

# 6. Patch packages/openssh/sv/*.run.in for custom prefix (removes com.termux path in comment)
for f in "${TP_DIR}/packages/openssh/sv/"*.run.in; do
	sed -i "s|/data/data/com\.termux|/data/data/${PKG_NAME}|g" "$f"
done
echo "Patched openssh sv scripts:"
grep -n "com\.termux\|${PKG_NAME}" "${TP_DIR}/packages/openssh/sv/"*.run.in || true

# 7. Patch packages/termux-auth/build.sh at source (before compilation)
AUTH_BUILD_SH="${TP_DIR}/packages/termux-auth/build.sh"
cat >> "$AUTH_BUILD_SH" <<'EOF'

# Kwuo override: replace /data/data/com.termux references in source before compilation
termux_step_post_get_source() {
	echo "Kwuo: scanning termux-auth source for /data/data/com.termux"
	grep -rn "/data/data/com.termux" "$TERMUX_PKG_SRCDIR" || true
	find "$TERMUX_PKG_SRCDIR" -type f -exec grep -Il "/data/data/com.termux" {} + | while read -r f; do
		sed -i "s|/data/data/com\.termux|${TERMUX_APP__DATA_DIR}|g" "$f"
	done
}
EOF
echo "Added source patch hook to ${AUTH_BUILD_SH}"

# 8. Drop git GUI/SVN subpackages that pull in tk/X11/libcairo/subversion
# (libcairo 1.18.6 archive fails sha256 verification and Kwuo only needs core CLI git)
rm -f "${TP_DIR}/packages/git/git-gitk.subpackage.sh" \
      "${TP_DIR}/packages/git/git-gui.subpackage.sh" \
      "${TP_DIR}/packages/git/git-svn.subpackage.sh"
sed -i "s|--with-tcltk=\$TERMUX_PREFIX/bin/wish|--without-tcltk|" "${TP_DIR}/packages/git/build.sh"
echo "Dropped git-gitk, git-gui, git-svn subpackages and disabled tcltk:"
grep -n "tcltk" "${TP_DIR}/packages/git/build.sh" || true

