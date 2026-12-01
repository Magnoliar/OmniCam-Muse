"""GR filter LUTs for the Find X10 Pro Max: gr.{bw,hi.bw,nega,posi}.rgba.bin.

The camera (FilterHelper) and libAlgoInterface ask /odm/etc/camera/meishe_lut for these four names; stock X10PM
has none of them (the GR filters then render nothing / a pure green capture, 06_P0问题分析.md P0-4/P0-5). All four
are module-own data in the MS-LUT container (32^3 u8, LeicaM9.cube.rgb.bin header), no OEM file:
  gr.posi / gr.nega  = the module's JG_RICOH_POSITIVE / JG_RICOH_NEGATIVE (user LUT pack, 理光正片 / 负片)
  gr.bw              = Rec.709 luminance black and white (neutral)
  gr.hi.bw           = the same with an S curve (k = 1.6), hard black and white
Origin: /workspace/work/re/gr_luts/make_gr_luts.py (same maths). build() is called by build_payload.py.
"""
from __future__ import annotations

import sys
from pathlib import Path

NAMES = ("gr.bw.rgba.bin", "gr.hi.bw.rgba.bin", "gr.nega.rgba.bin", "gr.posi.rgba.bin")


def build(repo: Path) -> dict[str, bytes]:
    import numpy as np
    sys.path.insert(0, str(repo / "tools"))
    from bake_rec709_to_serenity_mslut import bake, identity_table, load_header
    lut = repo / "module/payload/meishe_lut"
    hdr = load_header(lut / "LeicaM9.cube.rgb.bin")
    t = identity_table(33)  # Rec.709-encoded identity, (33, 33, 33, 3)

    def srgb_inv(u):
        return np.where(u <= 0.04045, u / 12.92, ((u + 0.055) / 1.055) ** 2.4)

    def srgb(u):
        return np.where(u <= 0.0031308, 12.92 * u, 1.055 * np.power(np.maximum(u, 0), 1 / 2.4) - 0.055)

    def scurve(v, k):  # contrast around mid grey in encoded space
        return np.clip(0.5 + (v - 0.5) * k - 0.25 * (k - 1) * np.sin(2 * np.pi * (v - 0.5)) / np.pi, 0, 1)

    y = srgb_inv(t) @ np.array([0.2126, 0.7152, 0.0722])
    bw = np.repeat(srgb(np.clip(y, 0, 1))[..., None], 3, axis=-1)
    hibw = np.repeat(scurve(srgb(np.clip(y, 0, 1)), 1.6)[..., None], 3, axis=-1)
    out = {
        "gr.bw.rgba.bin": hdr + bake(bw, 0.0, 1.0, "srgb", "css4").tobytes(),
        "gr.hi.bw.rgba.bin": hdr + bake(hibw, 0.0, 1.0, "srgb", "css4").tobytes(),
        "gr.nega.rgba.bin": (lut / "JG_RICOH_NEGATIVE.cube.rgb.bin").read_bytes(),
        "gr.posi.rgba.bin": (lut / "JG_RICOH_POSITIVE.cube.rgb.bin").read_bytes(),
    }
    for name, data in out.items():
        assert data[:8] == b".MS-LUT " and len(data) == 98480, name
    return out


if __name__ == "__main__":
    repo = Path(__file__).resolve().parents[2]
    dest = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(".")
    for name, data in build(repo).items():
        (dest / name).write_bytes(data)
        print(dest / name, len(data))
