#!/usr/bin/env python3
"""Package OmniCam-Muse-x10pm-ksu.zip from module/ plus the newly built release APK."""
from __future__ import annotations

import argparse
import hashlib
import os
import pathlib
import sys
import zipfile

REPO = pathlib.Path(__file__).resolve().parents[2]
MODULE_DIR = REPO / "module"
DEFAULT_APK = REPO / "app/build/outputs/apk/release/app-release.apk"
EXPECTED_ALGO_MD5 = "ee2b10b76b7e2ccdd74387725076b4b9"


def verify_module() -> None:
    for sh in MODULE_DIR.rglob("*.sh"):
        raw = sh.read_bytes()
        if b"\r\n" in raw:
            raise RuntimeError(f"CRLF found in shell script: {sh}")

    payload = MODULE_DIR / "x10pm/payload"
    sums_file = payload / "SHA256SUMS"
    sums_raw = sums_file.read_bytes()
    if b"\r" in sums_raw:
        raise RuntimeError(f"CR/CRLF found in SHA256SUMS: {sums_file}")
    for p in (payload / "variants").rglob("*"):
        if not p.is_file() or "camera_unit_feature_config.protobuf" in p.parts:
            continue
        if b"\r" in p.read_bytes():
            raise RuntimeError(f"CR/CRLF found in variant config: {p}")
    entries = [ln.strip().split(None, 1) for ln in sums_raw.decode("utf-8").splitlines() if ln.strip()]
    disk = {
        p.relative_to(payload).as_posix()
        for p in payload.rglob("*")
        if p.is_file() and p.name not in ("README.md", "SHA256SUMS")
    }
    listed = {rel for _, rel in entries}
    if disk != listed:
        raise RuntimeError(f"SHA256SUMS mismatch: extra={sorted(disk - listed)} missing={sorted(listed - disk)}")
    for want, rel in entries:
        have = hashlib.sha256((payload / rel).read_bytes()).hexdigest()
        if have != want:
            raise RuntimeError(f"SHA256 mismatch for {rel}: {have} != {want}")

    algo_so = MODULE_DIR / "x10pm/lib64/libAlgoInterface.so"
    md5 = hashlib.md5(algo_so.read_bytes()).hexdigest()
    if md5 != EXPECTED_ALGO_MD5:
        raise RuntimeError(f"libAlgoInterface.so md5 {md5} != {EXPECTED_ALGO_MD5}")


def _write_entry(zf: zipfile.ZipFile, arcname: str, data: bytes, executable: bool) -> None:
    zi = zipfile.ZipInfo(arcname, date_time=(2026, 12, 1, 12, 0, 0))
    mode = 0o100755 if executable else 0o100644
    zi.external_attr = (mode & 0xFFFF) << 16
    zi.compress_type = zipfile.ZIP_DEFLATED
    zf.writestr(zi, data)


def build_zip(apk_path: pathlib.Path, out_zip: pathlib.Path) -> None:
    if not apk_path.is_file():
        raise FileNotFoundError(f"APK not found: {apk_path}")
    verify_module()

    prop = (MODULE_DIR / "module.prop").read_text("utf-8")
    ver = "4.4.4"
    for ln in prop.splitlines():
        if ln.startswith("version="):
            raw_ver = ln.split("=", 1)[1].strip()
            for tok in raw_ver.split():
                if tok[0].isdigit():
                    ver = tok.split("-")[0]
                    break
    apk_arcname = f"omnicam-muse-{ver}.apk"

    out_zip.parent.mkdir(parents=True, exist_ok=True)
    tmp = out_zip.with_suffix(".zip.tmp")
    entries = 0
    with zipfile.ZipFile(tmp, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for p in sorted(MODULE_DIR.rglob("*")):
            if not p.is_file():
                continue
            rel = p.relative_to(MODULE_DIR).as_posix()
            if rel.startswith("merged/") or rel.startswith("x10pm/merged/"):
                continue
            _write_entry(zf, rel, p.read_bytes(), executable=p.suffix == ".sh")
            entries += 1
        _write_entry(zf, apk_arcname, apk_path.read_bytes(), executable=False)
        entries += 1

    with zipfile.ZipFile(tmp, "r") as zf:
        bad = zf.testzip()
        if bad is not None:
            raise RuntimeError(f"Corrupt zip entry: {bad}")
        for name in zf.namelist():
            if name.endswith(".sh") or name == "x10pm/payload/SHA256SUMS" or (
                name.startswith("x10pm/payload/variants/") and "/camera_unit_feature_config.protobuf/" not in name
            ):
                if b"\r" in zf.read(name):
                    raise RuntimeError(f"CR/CRLF inside zipped file: {name}")

    os.replace(tmp, out_zip)
    print(f"Packaged {out_zip} ({out_zip.stat().st_size} bytes, {entries} entries, embedded {apk_arcname})")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", type=pathlib.Path, default=DEFAULT_APK)
    ap.add_argument("--out", type=pathlib.Path, required=True)
    args = ap.parse_args()
    build_zip(args.apk, args.out)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
