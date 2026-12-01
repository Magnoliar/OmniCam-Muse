#!/usr/bin/env python3
"""Generate and validate X10PM POP (retro_camera_mode) fisheye mask asset.

Reads of /odm/etc/camera/meishe_lut/fisheyelayer.rgba.bin from libmsnativefilter.so
CNvCompoundLut::ParamSet (864x648 raw RGBA8888, 2,239,488 bytes) bound to fishEyeBlackSampler,
composited in the compoundLut shader as: maskColor.rgb * maskColor.a + img * (1 - maskColor.a).
"""
from __future__ import annotations

import argparse
import hashlib
import math
import pathlib
import sys

WIDTH = 864
HEIGHT = 648
EXPECTED_BYTES = WIDTH * HEIGHT * 4  # 2,239,488

REPO = pathlib.Path(__file__).resolve().parents[2]
DEFAULT_OUT = REPO / "module/x10pm/payload/meishe_lut_pop/fisheyelayer.rgba.bin"


def _smootherstep(edge0: float, edge1: float, x: float) -> float:
    t = max(0.0, min(1.0, (x - edge0) / (edge1 - edge0)))
    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0)


def build_fisheyelayer() -> bytes:
    """Builds 864x648 RGBA8888 circular black border mask (transparent center, black outer frame)."""
    buf = bytearray(EXPECTED_BYTES)
    cx = (WIDTH - 1) * 0.5   # 431.5
    cy = (HEIGHT - 1) * 0.5  # 323.5
    radius = HEIGHT * 0.5    # 324.0 -> full circle inside 4:3 frame
    r_inner = radius * 0.89
    r_outer = radius * 0.965

    for y in range(HEIGHT):
        dy = y - cy
        dy2 = dy * dy
        row_off = y * WIDTH * 4
        for x in range(WIDTH):
            dx = x - cx
            dist = math.sqrt(dx * dx + dy2)
            if dist <= r_inner:
                a = 0
            elif dist >= r_outer:
                a = 255
            else:
                a = int(round(255.0 * _smootherstep(r_inner, r_outer, dist)))
            # RGB = (0, 0, 0), Alpha = a
            buf[row_off + x * 4 + 3] = a
    return bytes(buf)


def verify_bytes(data: bytes) -> None:
    if len(data) != EXPECTED_BYTES:
        raise RuntimeError(f"fisheyelayer.rgba.bin size {len(data)} != {EXPECTED_BYTES}")
    # Verify all RGB channels are 0
    rgb_nonzero = any(data[i] != 0 or data[i + 1] != 0 or data[i + 2] != 0 for i in range(0, len(data), 4))
    if rgb_nonzero:
        raise RuntimeError("fisheyelayer.rgba.bin contains non-zero RGB channel")
    center_a = data[((HEIGHT // 2) * WIDTH + (WIDTH // 2)) * 4 + 3]
    corner_a = data[3]
    if center_a != 0:
        raise RuntimeError(f"center alpha expected 0, got {center_a}")
    if corner_a != 255:
        raise RuntimeError(f"corner alpha expected 255, got {corner_a}")


def write_preview(data: bytes, png_path: pathlib.Path) -> None:
    from PIL import Image

    mask = Image.frombytes("RGBA", (WIDTH, HEIGHT), data)
    # Checkerboard / colorful gradient test image under the fisheye mask
    bg = Image.new("RGBA", (WIDTH, HEIGHT))
    px = bg.load()
    for y in range(HEIGHT):
        for x in range(WIDTH):
            grid = ((x // 48) + (y // 48)) & 1
            base_r = int(80 + 140 * (x / (WIDTH - 1)))
            base_g = int(120 + 100 * (y / (HEIGHT - 1)))
            base_b = 200 if grid else 90
            px[x, y] = (base_r, base_g, base_b, 255)
    comp = Image.alpha_composite(bg, mask).convert("RGB")
    png_path.parent.mkdir(parents=True, exist_ok=True)
    comp.save(png_path)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=pathlib.Path, default=DEFAULT_OUT)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--preview", type=pathlib.Path, default=None)
    args = ap.parse_args()

    if args.check:
        if not args.out.is_file():
            print(f"MISSING {args.out}", file=sys.stderr)
            return 1
        existing = args.out.read_bytes()
        verify_bytes(existing)
        expected = build_fisheyelayer()
        if existing != expected:
            print(f"MISMATCH {args.out}: file differs from deterministic generator", file=sys.stderr)
            return 1
        print(f"OK {args.out} ({len(existing)} bytes, sha256={hashlib.sha256(existing).hexdigest()[:16]})")
        if args.preview:
            write_preview(existing, args.preview)
            print(f"Preview written to {args.preview}")
        return 0

    data = build_fisheyelayer()
    verify_bytes(data)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_bytes(data)
    print(f"Wrote {args.out} ({len(data)} bytes, sha256={hashlib.sha256(data).hexdigest()[:16]})")
    if args.preview:
        write_preview(data, args.preview)
        print(f"Preview written to {args.preview}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
