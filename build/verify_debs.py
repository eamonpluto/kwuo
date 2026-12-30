#!/usr/bin/env python3
"""Verify built .deb packages for prefix, com.termux refs, apt URLs, and 16KB ELF64 alignment."""
import io
import os
import pathlib
import struct
import subprocess
import sys
import tarfile

PKG_NAME = os.environ.get("PKG_NAME", "dev.kwuo.app")
ALLOWED_PREFIX = f"data/data/{PKG_NAME}"
FORBIDDEN_PREFIX = b"/data/data/com.termux"
FORBIDDEN_APT_HOST = b"termux.dev"
MIN_ALIGN = int(os.environ.get("MIN_ELF_ALIGN", "16384"))

APT_CONFIG_MARKERS = (
    "/etc/apt/sources.list",
    "/etc/apt/apt.conf",
    "/etc/termux/mirrors",
)

debs_dir = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "out/debs")
debs = sorted(debs_dir.glob("*.deb"))
print(f"Found {len(debs)} .deb file(s): {[d.name for d in debs]}")
if not debs:
    print("ERROR: No .deb files found")
    raise SystemExit(1)


def min_elf64_align(data: bytes):
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] != 2:
        return None
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
    found = None
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if off + 56 > len(data):
            break
        if struct.unpack_from("<I", data, off)[0] != 1:
            continue
        align = struct.unpack_from("<Q", data, off + 48)[0]
        if found is None or align < found:
            found = align
    return found


def is_apt_config(norm_path: str) -> bool:
    return any(marker in f"/{norm_path}" for marker in APT_CONFIG_MARKERS)


checked = 0
align_failures = []
prefix_failures = []
ref_failures = []
apt_url_failures = []

for deb in debs:
    print(f"Inspecting {deb.name} ({deb.stat().st_size} bytes):")
    raw = subprocess.check_output(["dpkg-deb", "--fsys-tarfile", str(deb)])
    with tarfile.open(fileobj=io.BytesIO(raw), mode="r:*") as tf:
        for m in tf.getmembers():
            norm = m.name.lstrip("./")
            if norm in ("", "data", "data/data", ALLOWED_PREFIX):
                continue
            if not (norm == ALLOWED_PREFIX or norm.startswith(ALLOWED_PREFIX + "/")):
                prefix_failures.append(f"{deb.name}:{m.name}")
            if m.issym() or m.islnk():
                if FORBIDDEN_PREFIX.decode() in m.linkname:
                    ref_failures.append(f"{deb.name}:{m.name} -> {m.linkname}")
                continue
            if not m.isfile():
                continue
            f = tf.extractfile(m)
            if not f:
                continue
            data = f.read()
            if FORBIDDEN_PREFIX in data:
                ref_failures.append(f"{deb.name}:data:{m.name}")
            if is_apt_config(norm) and FORBIDDEN_APT_HOST in data:
                apt_url_failures.append(f"{deb.name}:apt:{m.name}")
            align = min_elf64_align(data)
            if align is not None:
                checked += 1
                print(f"  ELF64 {deb.name}:{m.name} -> align={align}")
                if align < MIN_ALIGN:
                    align_failures.append((f"{deb.name}:{m.name}", align))

    ctrl_raw = subprocess.check_output(["dpkg-deb", "--ctrl-tarfile", str(deb)])
    with tarfile.open(fileobj=io.BytesIO(ctrl_raw), mode="r:*") as ctf:
        for m in ctf.getmembers():
            if not m.isfile():
                continue
            f = ctf.extractfile(m)
            if not f:
                continue
            data = f.read()
            if FORBIDDEN_PREFIX in data:
                ref_failures.append(f"{deb.name}:ctrl:{m.name}")

total_bytes = sum(d.stat().st_size for d in debs)
print(f"\n=== Summary ===")
print(f"Total .deb size: {total_bytes} bytes ({total_bytes / (1024 * 1024):.2f} MiB)")
print(f"GitHub Pages 1 GiB limit: {'OK' if total_bytes < 1024**3 else 'EXCEEDS'}")
print(f"ELF64 checked={checked}, align_failures={len(align_failures)}")
if align_failures:
    print(f"  align_failures: {align_failures}")
print(f"prefix_failures={len(prefix_failures)}")
if prefix_failures:
    print(f"  prefix_failures: {prefix_failures[:30]}")
print(f"com.termux_ref_failures={len(ref_failures)}")
if ref_failures:
    print(f"  com.termux_ref_failures: {ref_failures[:30]}")
print(f"apt_termux_dev_url_failures={len(apt_url_failures)}")
if apt_url_failures:
    print(f"  apt_termux_dev_url_failures: {apt_url_failures[:30]}")

if align_failures or prefix_failures or ref_failures or apt_url_failures:
    raise SystemExit(1)
