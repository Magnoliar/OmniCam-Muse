"""GR filter LUTs for the Find X10 Pro Max: gr.{bw,hi.bw,nega,posi}.rgba.bin.

The camera (FilterHelper) and libAlgoInterface ask /odm/etc/camera/meishe_lut for these four names; stock X10PM
has none of them. Using X10PM's .MS-LUT v3 HDR format (ver=3, N=33, flags=0x98 = primaries 3 / transfer 2 / B-fastest,
matching blackandwhite_HC_master.bin / positive_hdr_master.bin) makes CNvCompoundLut::GetLutType return 2
(useLut3D2446A), so both 8-bit preview and 10-bit P010 HDR capture evaluate the 3D LUT without turning green:
  gr.posi / gr.nega  = resampled from the module's JG_RICOH_POSITIVE / JG_RICOH_NEGATIVE (32^3 R-fastest -> 33^3 B-fastest)
  gr.bw              = Rec.709 luminance black and white (neutral)
  gr.hi.bw           = the same with an S curve (k = 1.6), hard black and white
build() is called by build_payload.py.
"""
from __future__ import annotations

import argparse
import hashlib
import struct
import sys
from pathlib import Path

NAMES = ("gr.bw.rgba.bin", "gr.hi.bw.rgba.bin", "gr.nega.rgba.bin", "gr.posi.rgba.bin")
LUT_SIZE = 33
FLAGS_X10PM_HDR = 152  # 0x98: layout=0 (B-fastest), primaries=3, transfer=2 (HLG -> GetLutType=2)
OFF_RAMP = 48
OFF_DATA = OFF_RAMP + LUT_SIZE * 4  # 180
TOTAL_BYTES = OFF_DATA + (LUT_SIZE ** 3) * 3  # 107,991


def _mslut_v3_header() -> bytes:
    hdr = b".MS-LUT " + struct.pack(
        "<10I",
        3,                # version = 3
        LUT_SIZE,         # N = 33
        0,                # dataType = 0 (uint8)
        1,                # is3D = 1
        FLAGS_X10PM_HDR,  # bitfield flags (0x98)
        0,
        OFF_RAMP,         # ramp offset = 48
        0,
        OFF_DATA,         # lut data offset = 180
        0,
    )
    ramp = struct.pack(f"<{LUT_SIZE}f", *(i / float(LUT_SIZE - 1) for i in range(LUT_SIZE)))
    out = hdr + ramp
    assert len(out) == OFF_DATA
    return out


def _identity_rgb_grid(n: int):
    import numpy as np
    axis = np.linspace(0.0, 1.0, n, dtype=np.float64)
    r, g, b = np.meshgrid(axis, axis, axis, indexing="ij")
    # Shape (n, n, n, 3) indexed by [r, g, b] -> C-order flattens with b varying fastest (B-fastest)
    return np.stack([r, g, b], axis=-1)


def _load_r_fastest_mslut_as_rgb_grid(path: Path):
    """Load a ver=1 R-fastest MS-LUT into normalized float64 [0,1] shape (N, N, N, 3) indexed [r, g, b]."""
    import numpy as np
    raw = path.read_bytes()
    if raw[:8] != b".MS-LUT ":
        raise RuntimeError(f"bad MS-LUT magic: {path}")
    ver, n, dt, is3d, flags, _, off1, _, off2, _ = struct.unpack("<10I", raw[8:48])
    if ver != 1 or n != 32 or dt != 0 or is3d != 1:
        raise RuntimeError(f"unexpected source LUT header in {path}: {(ver, n, dt, is3d, flags)}")
    arr = np.frombuffer(raw[off2:off2 + n * n * n * 3], dtype=np.uint8).astype(np.float64) / 255.0
    # R-fastest means index = b*N*N + g*N + r -> shape (b, g, r, 3) -> transpose to (r, g, b, 3)
    return arr.reshape((n, n, n, 3)).transpose(2, 1, 0, 3)


def _resample_trilinear(src_rgb_grid, target_n: int):
    """Trilinearly resample (S, S, S, 3) [r, g, b] LUT to (target_n, target_n, target_n, 3)."""
    import numpy as np
    s = src_rgb_grid.shape[0]
    coords = np.linspace(0.0, float(s - 1), target_n, dtype=np.float64)
    i0 = np.floor(coords).astype(np.int64)
    i1 = np.minimum(i0 + 1, s - 1)
    f = coords - i0

    r0, g0, b0 = np.meshgrid(i0, i0, i0, indexing="ij")
    r1, g1, b1 = np.meshgrid(i1, i1, i1, indexing="ij")
    fr, fg, fb = np.meshgrid(f, f, f, indexing="ij")
    fr, fg, fb = fr[..., None], fg[..., None], fb[..., None]

    c000 = src_rgb_grid[r0, g0, b0]
    c001 = src_rgb_grid[r0, g0, b1]
    c010 = src_rgb_grid[r0, g1, b0]
    c011 = src_rgb_grid[r0, g1, b1]
    c100 = src_rgb_grid[r1, g0, b0]
    c101 = src_rgb_grid[r1, g0, b1]
    c110 = src_rgb_grid[r1, g1, b0]
    c111 = src_rgb_grid[r1, g1, b1]

    c00 = c000 * (1.0 - fb) + c001 * fb
    c01 = c010 * (1.0 - fb) + c011 * fb
    c10 = c100 * (1.0 - fb) + c101 * fb
    c11 = c110 * (1.0 - fb) + c111 * fb
    c0 = c00 * (1.0 - fg) + c01 * fg
    c1 = c10 * (1.0 - fg) + c11 * fg
    return np.clip(c0 * (1.0 - fr) + c1 * fr, 0.0, 1.0)


def _pack_u8_b_fastest(grid) -> bytes:
    import numpy as np
    u8 = np.clip(np.rint(grid * 255.0), 0, 255).astype(np.uint8)
    assert u8.shape == (LUT_SIZE, LUT_SIZE, LUT_SIZE, 3)
    # In [r, g, b, 3] C-contiguous layout, b is the fastest spatial axis.
    return np.ascontiguousarray(u8).tobytes()


def build(repo: Path) -> dict[str, bytes]:
    import numpy as np
    lut = repo / "module/payload/meishe_lut"
    hdr = _mslut_v3_header()
    t = _identity_rgb_grid(LUT_SIZE)

    def srgb_inv(u):
        return np.where(u <= 0.04045, u / 12.92, ((u + 0.055) / 1.055) ** 2.4)

    def srgb(u):
        return np.where(u <= 0.0031308, 12.92 * u, 1.055 * np.power(np.maximum(u, 0.0), 1.0 / 2.4) - 0.055)

    def scurve(v, k):
        return np.clip(0.5 + (v - 0.5) * k - 0.25 * (k - 1.0) * np.sin(2.0 * np.pi * (v - 0.5)) / np.pi, 0.0, 1.0)

    y = srgb_inv(t) @ np.array([0.2126, 0.7152, 0.0722])
    bw = np.repeat(srgb(np.clip(y, 0.0, 1.0))[..., None], 3, axis=-1)
    hibw = np.repeat(scurve(srgb(np.clip(y, 0.0, 1.0)), 1.6)[..., None], 3, axis=-1)

    nega_grid = _resample_trilinear(_load_r_fastest_mslut_as_rgb_grid(lut / "JG_RICOH_NEGATIVE.cube.rgb.bin"), LUT_SIZE)
    posi_grid = _resample_trilinear(_load_r_fastest_mslut_as_rgb_grid(lut / "JG_RICOH_POSITIVE.cube.rgb.bin"), LUT_SIZE)

    out = {
        "gr.bw.rgba.bin": hdr + _pack_u8_b_fastest(bw),
        "gr.hi.bw.rgba.bin": hdr + _pack_u8_b_fastest(hibw),
        "gr.nega.rgba.bin": hdr + _pack_u8_b_fastest(nega_grid),
        "gr.posi.rgba.bin": hdr + _pack_u8_b_fastest(posi_grid),
    }
    for name, data in out.items():
        verify_lut_bytes(name, data)
    return out


def verify_lut_bytes(name: str, data: bytes) -> None:
    import numpy as np
    if data[:8] != b".MS-LUT ":
        raise RuntimeError(f"{name}: bad MS-LUT magic")
    if len(data) != TOTAL_BYTES:
        raise RuntimeError(f"{name}: size {len(data)} != {TOTAL_BYTES}")
    ver, n, dt, is3d, flags, _, off1, _, off2, _ = struct.unpack("<10I", data[8:48])
    if (ver, n, dt, is3d, flags, off1, off2) != (3, LUT_SIZE, 0, 1, FLAGS_X10PM_HDR, OFF_RAMP, OFF_DATA):
        raise RuntimeError(f"{name}: unexpected v3 header {(ver, n, dt, is3d, flags, off1, off2)}")
    cube = np.frombuffer(data[off2:], dtype=np.uint8).reshape((n, n, n, 3))
    if name in ("gr.bw.rgba.bin", "gr.hi.bw.rgba.bin"):
        if not (np.array_equal(cube[..., 0], cube[..., 1]) and np.array_equal(cube[..., 1], cube[..., 2])):
            raise RuntimeError(f"{name}: monochrome LUT has chroma drift")
        # Luminance sensitivity G > R > B
        if not (cube[0, n - 1, 0, 0] > cube[n - 1, 0, 0, 0] > cube[0, 0, n - 1, 0]):
            raise RuntimeError(f"{name}: unexpected B-fastest luminance axis order")
    else:
        r_end = cube[n - 1, 0, 0]
        g_end = cube[0, n - 1, 0]
        b_end = cube[0, 0, n - 1]
        if not (r_end[0] > r_end[1] and r_end[0] > r_end[2]):
            raise RuntimeError(f"{name}: R axis mismatch {r_end}")
        if not (g_end[1] > g_end[0] and g_end[1] > g_end[2]):
            raise RuntimeError(f"{name}: G axis mismatch {g_end}")
        if not (b_end[2] > b_end[0] and b_end[2] > b_end[1]):
            raise RuntimeError(f"{name}: B axis mismatch {b_end}")


def main() -> int:
    repo = Path(__file__).resolve().parents[2]
    default_dest = repo / "module/x10pm/payload/meishe_lut_gr"
    ap = argparse.ArgumentParser()
    ap.add_argument("--dest", type=Path, default=default_dest)
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()

    built = build(repo)
    if args.check:
        for name, expected in built.items():
            p = args.dest / name
            if not p.is_file():
                print(f"MISSING {p}", file=sys.stderr)
                return 1
            have = p.read_bytes()
            verify_lut_bytes(name, have)
            if have != expected:
                print(f"MISMATCH {p}", file=sys.stderr)
                return 1
            print(f"OK {p.name} ({len(have)}B, sha256={hashlib.sha256(have).hexdigest()[:16]})")
        return 0

    args.dest.mkdir(parents=True, exist_ok=True)
    for name, data in built.items():
        (args.dest / name).write_bytes(data)
        print(f"Wrote {args.dest / name} ({len(data)} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
