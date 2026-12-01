"""X10PM camera_unit_feature_config.protobuf: adds tilt_shift_mode, retro_camera_mode, gr_mode and fine_food_mode.

Byte-level surgery on the stock file (no re-serialisation of anything stock):
  * three strings are appended to str_pool, right after the last stock str_pool record;
  * four ModeFeatureTablesEntry records are appended inside camera_feature_table (field 2), whose
    length prefix is rewritten; every stock byte inside it is kept as is;
  * camera_group_feature_table (3) and version (4) are copied unchanged.
The new mode tables are built from the raw bytes of the stock X10PM tables (photo_mode / professional_mode),
following exactly what the X9U payload did on X9U (module/payload/camera_unit_feature_config.protobuf):
  tilt_shift_mode   = photo_mode without front_main, + tilt.shift (name=key, entry '', type string) at the end
                      of common and of every rear table
  retro_camera_mode = photo_mode, + retro_camera at index 1 of common, ai_composition removed from rear tables
  gr_mode           = professional_mode; common gets hdr_all_route + gr_photo after the first feature
                      (+ filter if common has none) and loses both live_photo entries
  fine_food_mode    = photo_mode without front_main, nothing added (美食: SDK FineFoodMode extends PhotoMode; the
                      app's com.oplus.camera.feature.fine_food presenter class is not in the 7.013 APK, so no
                      feature entry for it)
Schema: tools/x10pm/camera_unit_feature_config.desc (from the SDK jar, see fcproto.py). The result is
verified with python-protobuf.
"""
from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fcproto  # noqa: E402
import pbwire as w  # noqa: E402

P = "com.oplus.camera.feature."
TILT, RETRO, GR = P + "tilt.shift", P + "retro_camera", P + "gr_photo"
ENTRY_ALL = "main_menu,other_app,video_other_app,quick_launch,watch,gimbal"


def _mode_entries(b: bytes, ps: int, pe: int) -> dict[str, tuple[int, int]]:
    """mode name -> (payload start, end) of its ModeFeatureTable inside camera_feature_table."""
    out = {}
    for fn, wt, rs, eps, ee in w.fields(b, ps, pe):
        assert fn == 1 and wt == 2
        key = val = None
        for f2, _, _, p2, e2 in w.fields(b, eps, ee):
            if f2 == 1:
                key = b[p2:e2].decode()
            elif f2 == 2:
                val = (p2, e2)
        out[key] = val if val else (ee, ee)
    return out


def _tables(b: bytes, span: tuple[int, int]) -> list[tuple[int, list[bytes]]]:
    """ModeFeatureTable -> [(camera type str index, [raw Feature payloads])] in stock order."""
    res = []
    for fn, _, _, ps, pe in w.fields(b, *span):
        assert fn == 1
        ct, feats = 0, []
        for f2, _, _, p2, e2 in w.fields(b, ps, pe):
            if f2 == 1:
                ct, _ = w.varint(b, p2)
            elif f2 == 2:
                feats = [b[p3:e3] for f3, _, _, p3, e3 in w.fields(b, p2, e2) if f3 == 1]
        res.append((ct, feats))
    return res


def _fname(raw: bytes) -> int:
    for fn, wt, _, ps, _ in w.fields(raw):
        if fn == 1:
            return w.varint(raw, ps)[0]
    return 0


def _build_mode(name: str, tables: list[tuple[int, list[bytes]]]) -> bytes:
    body = b""
    for ct, feats in tables:
        tab = b"".join(w.ld(1, f) for f in feats)
        body += w.ld(1, w.vi(1, ct) + w.ld(2, tab))
    return w.ld(1, w.ld(1, name.encode()) + w.ld(2, body))


ALL_MODES = ("tilt_shift_mode", "retro_camera_mode", "gr_mode", "fine_food_mode")


def build(stock: bytes, modes=ALL_MODES) -> bytes:
    """Adds the given subset of ALL_MODES (X10PM switches); all four reproduce the stage-2 file byte for byte."""
    wanted = tuple(m for m in ALL_MODES if m in modes)
    top = list(w.fields(stock))
    pool = [stock[ps:pe].decode() for fn, _, _, ps, pe in top if fn == 1]
    assert [fn for fn, *_ in top] == [1] * len(pool) + [2, 3, 4], "top-level layout changed"
    for s in (TILT, RETRO, GR):
        assert s not in pool, f"stock already has {s}"
    new_strings = [s for s, m in ((GR, "gr_mode"), (RETRO, "retro_camera_mode"), (TILT, "tilt_shift_mode")) if m in wanted]
    idx = {s: len(pool) + i for i, s in enumerate(new_strings)}
    si = {s: i for i, s in reversed(list(enumerate(pool)))}  # first occurrence
    for s in ("", "string", ENTRY_ALL, "common"):
        assert s in si
    assert si["common"] == 0

    def feature(name_i: int, entry: str) -> bytes:
        return (w.vi(1, name_i) + w.vi(2, name_i) + w.vi(3, si[""]) + w.vi(4, si[""]) + w.vi(5, si[entry])
                + w.vi(6, si["string"]))

    _, _, f2s, f2p, f2e = top[len(pool)]
    modes = _mode_entries(stock, f2p, f2e)
    for m in ("tilt_shift_mode", "retro_camera_mode", "gr_mode", "fine_food_mode"):
        assert m not in modes
    photo = _tables(stock, modes["photo_mode"])
    pro = _tables(stock, modes["professional_mode"])
    rear = {i for i, s in enumerate(pool) if s.startswith("rear_")}
    front_main = si["front_main"]
    n = lambda s: si[P + s]  # noqa: E731

    idx.setdefault(TILT, -1)
    idx.setdefault(RETRO, -1)
    idx.setdefault(GR, -1)
    # tilt_shift_mode
    tilt = [(ct, feats + [feature(idx[TILT], "")] if idx[TILT] >= 0 else feats) for ct, feats in photo
            if ct != front_main and (ct == 0 or ct in rear)]
    assert len(tilt) == len(photo) - 1, "photo_mode has a camera type that is neither common, rear_* nor front_main"
    # retro_camera_mode
    retro = []
    for ct, feats in photo:
        if ct == 0:
            feats = feats[:1] + ([feature(idx[RETRO], "")] if idx[RETRO] >= 0 else []) + feats[1:]
        elif ct in rear:
            before = len(feats)
            feats = [f for f in feats if _fname(f) != n("ai_composition")]
            assert before - len(feats) == 1, f"ai_composition count in {pool[ct]}"
        retro.append((ct, feats))
    # gr_mode
    hdr_all = None
    for ct, feats in pro:
        for f in feats:
            if _fname(f) == n("hdr_all_route"):
                hdr_all = hdr_all or f
                assert f == hdr_all, "hdr_all_route definitions differ between professional tables"
    filt = next((f for ct, feats in photo if ct in rear for f in feats if _fname(f) == n("filter")), None)
    gr = []
    for ct, feats in pro:
        if ct == 0:
            assert not any(_fname(f) == n("hdr_all_route") for f in feats)
            extra = [hdr_all, feature(idx[GR], ENTRY_ALL) if idx[GR] >= 0 else b""]
            if not any(_fname(f) == n("filter") for f in feats):
                extra.append(filt)
            lives = [f for f in feats if _fname(f) == n("live_photo")]
            assert len(lives) == 2, "professional common live_photo count"
            feats = [f for f in feats[:1] + extra + feats[1:] if _fname(f) != n("live_photo")]
        gr.append((ct, feats))

    # fine_food_mode
    food = [(ct, feats) for ct, feats in photo if ct != front_main]
    assert len(food) == len(photo) - 1

    built = {"tilt_shift_mode": tilt, "retro_camera_mode": retro, "gr_mode": gr, "fine_food_mode": food}
    new_modes = b"".join(_build_mode(m, built[m]) for m in wanted)
    last_pool_end = top[len(pool) - 1][4]
    out = (stock[:last_pool_end]
           + b"".join(w.ld(1, s.encode()) for s in new_strings)
           + w.ld(2, stock[f2p:f2e] + new_modes)
           + stock[f2e:])
    verify(stock, out, new_strings, wanted)
    return out


def verify(stock: bytes, out: bytes, new_strings: list[str], modes=ALL_MODES) -> None:
    a, b = fcproto.load(stock), fcproto.load(out)
    assert list(b.str_pool) == list(a.str_pool) + new_strings
    assert b.version == a.version
    assert b.camera_group_feature_table.SerializeToString(deterministic=True) == \
        a.camera_group_feature_table.SerializeToString(deterministic=True)
    am, bm = a.camera_feature_table.mode_feature_tables, b.camera_feature_table.mode_feature_tables
    assert set(bm) == set(am) | set(modes)
    for k in am:
        assert am[k].SerializeToString(deterministic=True) == bm[k].SerializeToString(deterministic=True), k
    photo, pro = fcproto.dump_mode(b, "photo_mode"), fcproto.dump_mode(b, "professional_mode")
    if "tilt_shift_mode" in modes:
        tilt = fcproto.dump_mode(b, "tilt_shift_mode")
        tdef = (TILT, TILT, "", "", "", "string", False, 0)
        assert set(tilt) == set(photo) - {"front_main"}
        for ct in tilt:
            assert tilt[ct] == photo[ct] + [tdef], ct
    if "retro_camera_mode" in modes:
        retro = fcproto.dump_mode(b, "retro_camera_mode")
        assert retro["common"] == photo["common"][:1] + [(RETRO, RETRO, "", "", "", "string", False, 0)] + photo["common"][1:]
        for ct in photo:
            if ct.startswith("rear_"):
                assert retro[ct] == [f for f in photo[ct] if f[0] != P + "ai_composition"]
            elif ct != "common":
                assert retro[ct] == photo[ct]
    if "gr_mode" in modes:
        gr = fcproto.dump_mode(b, "gr_mode")
        names = [f[0] for f in gr["common"]]
        assert names[1:3] == [P + "hdr_all_route", P + "gr_photo"] and P + "live_photo" not in names
        assert gr["common"][2] == (GR, GR, "", "", ENTRY_ALL, "string", False, 0)
        assert names.count(P + "filter") == 1
        for ct in pro:
            if ct != "common":
                assert gr[ct] == pro[ct]
    if "fine_food_mode" in modes:
        food = fcproto.dump_mode(b, "fine_food_mode")
        assert set(food) == set(photo) - {"front_main"}
        for ct in food:
            assert food[ct] == photo[ct], ct


if __name__ == "__main__":
    src, dst = Path(sys.argv[1]), Path(sys.argv[2])
    dst.write_bytes(build(src.read_bytes()))
    print(f"feature config: {src.stat().st_size} -> {dst.stat().st_size} bytes, +tilt_shift_mode +retro_camera_mode +gr_mode +fine_food_mode")
