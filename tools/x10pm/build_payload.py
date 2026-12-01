"""Builds module/x10pm/payload/ (Find X10 Pro Max, PMX110 17.0.1.204, camera 7.013.60) from the stock X10PM dump.

Usage:  python3 tools/x10pm/build_payload.py [--dump DIR]      (default $X10PM_DUMP or /workspace/work/dump/x)

Every edit is a text-level (or, for the protobuf, byte-level) splice into the stock file; each splice first
asserts the stock snippet it replaces, so a different firmware stops the build instead of producing a
wrong file. Outputs are plaintext like the X9U payload (the stock files are AES-128-ECB envelopes, see
decrypt()). What each output is for and why: docs in /workspace/work/re/drive/report_cfg.md and
module/x10pm/payload/README.md (written by this script).

Outputs (module/x10pm/payload/), per X10PM switch (pop, tilt, gr, food, p6x; FILE_FEATURES):
  variants/camera_unit_config/<key>                  + retro_camera_mode / tilt_shift_mode / gr_mode / fine_food_mode
  variants/camera_unit_feature_config.protobuf/<key> + the same modes (gen_feature_config.py)
  variants/oplus_camera_config/<key>                 + tilt / retro / GR / food flags, GR zoom keys, 'gr' in the HDR
                                                       lists, portrait max zoom 6 + 6(140)
  variants/oplus_camera_algo_switch_config/<key>     BasicTone on in common (pop), tilt shift, retroCamera, grmode
  variants/oplus_camera_preview_decision_config.json/pop  POP BasicTone branches (rear + front), non-POP guard
  unlock25mp/oplus_camera_preview_decision_config.json[.pop]  25MP gate relaxation (3 nodes) [+ the POP edits]
  unlock25mp/oplus_camera_aps_config       QBC / TurboRaw thermal tables opened
  setting_Retro/SimTool_Master.ini, SimTool_Photo_Master.ini  POP BasicTone settings from the X10 stock inis
  meishe_lut_gr/gr.{bw,hi.bw,nega,posi}.rgba.bin  GR filter LUTs (module-own, tools/x10pm/gr_luts.py), switch gr
Not produced (stock already right / not applicable on X10PM): audio_policy_volumes.xml, gamma_*.json,
CameraHWConfiguration.config (ISZ), face200m/, x10_basictone/, oplus_camera_aps_config (base),
oplus_preview_decision_params.json.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import gen_feature_config  # noqa: E402
import gen_pop_assets  # noqa: E402
import gr_luts  # noqa: E402

REPO = HERE.parent.parent
OUT = REPO / "module/x10pm/payload"
X9U_PAYLOAD = REPO / "module/payload"
KEY = bytes.fromhex("6f2170406c247525535e4326412a4d28")  # Kill3rEz/oplus-camera-config-dump (libOplusSecurity.so)

GR_AVAILABLE = "0.6(13),1(24),2(47),3(70),6(140)"
GR_MARKED = "1.1666667(28),1.6666667(40)"


# ---------------------------------------------------------------- envelope
def _aes_ecb_decrypt(data: bytes) -> bytes:
    try:
        from Crypto.Cipher import AES  # pycryptodome
        return AES.new(KEY, AES.MODE_ECB).decrypt(data)
    except ImportError:
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
        d = Cipher(algorithms.AES(KEY), modes.ECB()).decryptor()
        return d.update(data) + d.finalize()


def decrypt(path: Path) -> bytes:
    """Stock envelope: 01 01 xx xx | AES-128-ECB(PKCS7) | 4 bytes ending ff. Plaintext passes through."""
    data = path.read_bytes()
    if data[:2] != b"\x01\x01":
        return data
    if data[-1] != 0xFF or (len(data) - 8) % 16:
        raise RuntimeError(f"unexpected envelope: {path}")
    plain = _aes_ecb_decrypt(data[4:-4])
    pad = plain[-1]
    if not 1 <= pad <= 16 or plain[-pad:] != bytes([pad]) * pad:
        raise RuntimeError(f"bad padding (wrong key?): {path}")
    plain = plain[:-pad]
    if plain.lstrip()[:1] not in (b"{", b"["):
        raise RuntimeError(f"decrypted data is not JSON: {path}")
    return plain


# ---------------------------------------------------------------- text helpers
def once(text: str, old: str, new: str, what: str) -> str:
    n = text.count(old)
    if n != 1:
        raise RuntimeError(f"{what}: expected the stock snippet once, found {n}: {old[:80]!r}")
    return text.replace(old, new)


def match_close(text: str, i: int) -> int:
    """Index just past the bracket matching text[i] ('{' or '['); skips strings and // comments."""
    assert text[i] in "{["
    depth, j, n = 0, i, len(text)
    while j < n:
        c = text[j]
        if c == '"':
            j += 1
            while text[j] != '"':
                j += 2 if text[j] == "\\" else 1
        elif c == "/" and text[j + 1] == "/":
            j = text.index("\n", j)
        elif c in "{[":
            depth += 1
        elif c in "}]":
            depth -= 1
            if depth == 0:
                return j + 1
        j += 1
    raise RuntimeError("unbalanced")


def object_with(text: str, needle_re: str, start: int = 0, end: int | None = None) -> tuple[int, int]:
    """Span of the innermost {...} that contains the single match of needle_re in [start, end)."""
    hits = [m for m in re.finditer(needle_re, text[start:end])]
    if len(hits) != 1:
        raise RuntimeError(f"expected one match of {needle_re}, got {len(hits)}")
    pos = start + hits[0].start()
    depth, j = 0, pos
    while j >= 0:  # walk back to the opening brace (no braces inside the keys we search for)
        if text[j] == "}":
            depth += 1
        elif text[j] == "{":
            if depth == 0:
                return j, match_close(text, j)
            depth -= 1
        j -= 1
    raise RuntimeError("no enclosing object")


def value_span(text: str, key: str, start: int, end: int) -> tuple[int, int]:
    """Span of the {...}/[...] value of "key" in [start, end) (single occurrence)."""
    hits = list(re.finditer(r'"' + re.escape(key) + r'"\s*:\s*([\[{])', text[start:end]))
    if len(hits) != 1:
        raise RuntimeError(f"{key}: expected one, got {len(hits)}")
    o = start + hits[0].start(1)
    return o, match_close(text, o)


def loads_dupes(text: str):
    """json.loads that tolerates duplicate keys (keeps a list of pairs) and // comments."""
    clean = re.sub(r'("(?:\\.|[^"\\])*")|//[^\n]*', lambda m: m.group(1) or "", text)
    return json.loads(clean, strict=False, object_pairs_hook=lambda p: p)


def as_dict(pairs):
    return {k: v for k, v in pairs}


# ---------------------------------------------------------------- camera_unit_config
# Config-level features (X10PM switches, see module/x10pm/x10pm_lib.sh): each one adds only its own entries, so
# every subset is a valid file; the full set reproduces the stage-2 payload byte for byte.
FEATURES = ("pop", "tilt", "gr", "food", "p6x")
MODE_OF = {"gr": "gr_mode", "pop": "retro_camera_mode", "tilt": "tilt_shift_mode", "food": "fine_food_mode"}
# Which features each bound file depends on (the boot script picks variants/<file>/<key> by the same lists).
FILE_FEATURES = {
    "camera_unit_config": ("pop", "tilt", "gr", "food"),
    "camera_unit_feature_config.protobuf": ("pop", "tilt", "gr", "food"),
    "oplus_camera_config": ("pop", "tilt", "gr", "food", "p6x"),
    "oplus_camera_algo_switch_config": ("pop", "tilt", "gr"),
    "oplus_camera_preview_decision_config.json": ("pop",),
}
ALL = frozenset(FEATURES)


def variant_key(feats) -> str:
    return "+".join(f for f in FEATURES if f in feats)


def camera_unit_config(text: str, feats=ALL) -> str:
    # mode_type_list: retro in every list with photo_mode, tilt in those minus front_main,
    # gr in rear_wide/main/tele (the lists that have professional_mode)
    s, e = value_span(text, "mode_type_list", 0, len(text))
    block = text[s:e]
    # fine_food_mode (美食, rear only: the app's mode row has support_front=false) like tilt_shift_mode
    want_all = {"rear_wide": ("gr_mode", "retro_camera_mode", "tilt_shift_mode", "fine_food_mode"),
                "rear_main": ("gr_mode", "retro_camera_mode", "tilt_shift_mode", "fine_food_mode"),
                "rear_tele": ("gr_mode", "retro_camera_mode", "tilt_shift_mode", "fine_food_mode"),
                "front_main": ("retro_camera_mode",),
                "rear_sat": ("retro_camera_mode", "tilt_shift_mode", "fine_food_mode")}
    on = {MODE_OF[f] for f in feats if f in MODE_OF}
    want = {lens: tuple(a for a in add if a in on) for lens, add in want_all.items()}
    for lens, add in want_all.items():
        m = re.search(r'("' + lens + r'"\s*:\s*\[)([^\]]*)(\])', block)
        items = re.findall(r'"([^"]+)"', m.group(2))
        assert "photo_mode" in items and not any(a in items for a in add), lens
        assert ("professional_mode" in items) == ("gr_mode" in add), lens
        add = want[lens]
        new = m.group(2) + "".join(f', "{a}"' for a in add)
        block = block[:m.start(2)] + new + block[m.end(2):]
    for lens, items in re.findall(r'"(\w+)"\s*:\s*\[([^\]]*)\]', block):
        if '"photo_mode"' in items and lens not in want_all:
            raise RuntimeError(f"unexpected list with photo_mode: {lens}")
    text = text[:s] + block + text[e:]

    # mode_operation_mode
    photo_ops = "".join(f'    "{m}": "8001",\n' for m in ("tilt_shift_mode", "retro_camera_mode", "fine_food_mode") if m in on)
    text = once(text, '    "photo_mode": "8001",\n', '    "photo_mode": "8001",\n' + photo_ops, "mode_operation_mode photo")
    text = once(text, '    "professional_mode": "8009",\n',
                '    "professional_mode": "8009",\n' + ('    "gr_mode": "8009",\n' if "gr_mode" in on else ""),
                "mode_operation_mode professional")

    # usecase_info: copies of the stock cases
    s, e = value_span(text, "usecase_info", 0, len(text))
    def case_line(name: str) -> str:
        m = re.search(r'\n(    "' + name + r'"\s*:\s*\[[^\n]*\]),?\n', text[s:e])
        return m.group(1)
    new_cases = []
    if "pop" in feats:
        new_cases.append(case_line("sat_photo_none_yuv_full_size_case").replace("sat_photo_none_yuv_full_size_case", "retro_camera_case", 1))
    if "gr" in feats:
        new_cases += [case_line("professional_case").replace("professional_case", "gr_mode_case", 1),
                      case_line("professional_hqraw_case").replace("professional_hqraw_case", "gr_mode_hq_raw_case", 1)]
    if "food" in feats:
        # SDK constant FINE_FOOD_CASE; 7.013 / the X10PM SDK never select it (FineFoodMode inherits
        # PhotoMode.getSurfaceUseCase), added only so the name resolves if a later build does.
        new_cases.append(case_line("sat_photo_none_yuv_case").replace("sat_photo_none_yuv_case", "fine_food_case", 1))
    last = case_line("xpan_case")
    if new_cases:
        usecase = text[s:e]
        usecase = once(usecase, "\n" + last + "\n", "\n" + last + ",\n" + ",\n".join(new_cases) + "\n", "usecase_info tail")
        text = text[:s] + usecase + text[e:]

    # capture_stream_number: tilt/retro = copy of photo_mode, gr = copy of professional_mode
    s, e = value_span(text, "capture_stream_number", 0, len(text))
    def copy_after(text: str, src: str, names: list[str]) -> str:
        if not names:
            return text
        cs, ce = value_span(text, "capture_stream_number", 0, len(text))
        m = re.search(r'\n([ \t]*)"' + src + r'"\s*:\s*\{', text[cs:ce])
        bs = cs + m.start() + 1
        be = match_close(text, cs + m.end() - 1)
        body = text[bs:be]
        assert text[be] == ",", f"{src} is the last capture_stream_number entry"
        extra = "".join(",\n\n" + body.replace(f'"{src}"', f'"{n}"', 1) for n in names)
        return text[:be] + extra + text[be:]
    text = copy_after(text, "photo_mode", [m for m in ("tilt_shift_mode", "retro_camera_mode", "fine_food_mode") if m in on])
    text = copy_after(text, "professional_mode", ["gr_mode"] if "gr_mode" in on else [])

    # verify
    d = as_dict(loads_dupes(text))
    mtl = as_dict(d["mode_type_list"])
    for lens, add in want_all.items():
        assert all((a in mtl[lens]) == (a in on) for a in add), lens
    mom = as_dict(d["mode_operation_mode"])
    for m, op in (("gr_mode", "8009"), ("tilt_shift_mode", "8001"), ("retro_camera_mode", "8001"), ("fine_food_mode", "8001")):
        assert mom.get(m) == (op if m in on else None), m
    uc = as_dict(d["usecase_info"])
    assert ("retro_camera_case" in uc) == ("pop" in feats) and ("gr_mode_case" in uc) == ("gr" in feats)
    assert ("fine_food_case" in uc) == ("food" in feats)
    if "pop" in feats:
        assert uc["retro_camera_case"] == uc["sat_photo_none_yuv_full_size_case"]
    if "gr" in feats:
        assert uc["gr_mode_case"] == uc["professional_case"] and uc["gr_mode_hq_raw_case"] == uc["professional_hqraw_case"]
    if "food" in feats:
        assert uc["fine_food_case"] == uc["sat_photo_none_yuv_case"]
    csn = as_dict(d["capture_stream_number"])
    for m in ("tilt_shift_mode", "retro_camera_mode", "fine_food_mode"):
        assert (csn.get(m) == csn["photo_mode"]) if m in on else m not in csn, m
    assert (csn.get("gr_mode") == csn["professional_mode"]) if "gr_mode" in on else "gr_mode" not in csn
    return text


# ---------------------------------------------------------------- algo switch
def _mode_block(text: str, section: str, mode: str) -> tuple[int, int]:
    s, e = value_span(text, section, 0, len(text))
    return object_with(text, r'"mode"\s*:\s*"' + re.escape(mode) + r'"', s, e)


def _set_algo(block: str, key: str, value: int, expect: int | None = None, count: int | None = None) -> str:
    pat = re.compile(r'("' + key + r'"\s*:\s*)(\d+)')
    found = pat.findall(block)
    if count is not None and len(found) != count:
        raise RuntimeError(f"{key}: expected {count}, found {len(found)}")
    if expect is not None and any(int(v) != expect for _, v in found):
        raise RuntimeError(f"{key}: stock value is not {expect}")
    return pat.sub(lambda m: m.group(1) + str(value), block)


def _drop_key(block: str, key: str) -> str:
    """Remove every '"key" : v' line of the entity objects, fixing the comma when it was the last member."""
    lines = block.split("\n")
    out = []
    for line in lines:
        if re.match(r'\s*"' + key + r'"\s*:', line):
            if not line.rstrip().endswith(","):  # last member: drop the previous member's comma
                k = len(out) - 1
                while not out[k].strip():
                    k -= 1
                out[k] = re.sub(r",(\s*(//.*)?)$", r"\1", out[k])
            continue
        out.append(line)
    return "\n".join(out)


def algo_switch(text: str, feats=ALL) -> str:
    # common capture: BasicTone on for both entities (POP gate 1), tilt shift in id 0
    s, e = _mode_block(text, "aps_capture_configs", "common")
    common = text[s:e]
    common = _set_algo(common, "aps_algo_basic_tone", 1 if "pop" in feats else 0, expect=0, count=2)
    m = list(re.finditer(r'\n([ \t]*)"aps_algo_basic_tone"\s*:\s*\d,', common))[0]  # id 0 (first entity)
    assert "aps_algo_tilt_shift" not in common
    if "tilt" in feats:
        common = common[:m.start()] + f'\n{m.group(1)}"aps_algo_tilt_shift" : 1,' + common[m.start():]
    text = text[:s] + common + text[e:]
    # retroCamera capture: common without aimoon / super text / text enhance / colour palette
    if "pop" in feats:
        retro = common.replace('"common"', '"retroCamera"', 1)
        for key in ("aps_algo_aimoon", "aps_algo_super_text", "aps_algo_text_enhance"):
            retro = _set_algo(retro, key, 0)
        retro = _drop_key(retro, "aps_algo_color_palette")
        s, e = _mode_block(text, "aps_capture_configs", "common")
        text = text[:e] + ",\n        " + retro + text[e:]
    if "gr" in feats:
        # grmode capture = master
        s, e = _mode_block(text, "aps_capture_configs", "master")
        text = text[:e] + ",\n        " + text[s:e].replace('"master"', '"grmode"', 1) + text[e:]
    # preview: retroCamera = common, grmode = master
    if "pop" in feats:
        s, e = _mode_block(text, "aps_preview_configs", "common")
        text = text[:e] + ",\n        " + text[s:e].replace('"common"', '"retroCamera"', 1) + text[e:]
    if "gr" in feats:
        s, e = _mode_block(text, "aps_preview_configs", "master")
        text = text[:e] + ",\n        " + text[s:e].replace('"master"', '"grmode"', 1) + text[e:]

    # verify
    d = as_dict(loads_dupes(text))
    def modes(sec):
        return {as_dict(m)["mode"]: as_dict(m) for m in d[sec]}
    cap, pv = modes("aps_capture_configs"), modes("aps_preview_configs")
    ents = [as_dict(x) for x in cap["common"]["entity"]]
    bt = 1 if "pop" in feats else 0
    assert [x["aps_algo_basic_tone"] for x in ents] == [bt, bt]
    assert (ents[0].get("aps_algo_tilt_shift") == 1) if "tilt" in feats else "aps_algo_tilt_shift" not in ents[0]
    assert ("retroCamera" in cap) == ("retroCamera" in pv) == ("pop" in feats)
    assert ("grmode" in cap) == ("grmode" in pv) == ("gr" in feats)
    if "pop" in feats:
        rents = [as_dict(x) for x in cap["retroCamera"]["entity"]]
        for c, r in zip(ents, rents):
            assert "aps_algo_color_palette" not in r
            for k, v in c.items():
                if k == "aps_algo_color_palette":
                    continue
                assert r[k] == (0 if k in ("aps_algo_aimoon", "aps_algo_super_text", "aps_algo_text_enhance") else v), k
        assert pv["retroCamera"]["entity"] == pv["common"]["entity"]
    if "gr" in feats:
        assert cap["grmode"]["entity"] == cap["master"]["entity"] and pv["grmode"]["entity"] == pv["master"]["entity"]
    return text


# ---------------------------------------------------------------- decision json
POP_REAR = {"and3": {"eq": ["captureMode", "APS_CAPMODE_REAR_NORMAL"], "eq1": ["paramsHolder->retro_camera_mode", True]}}
POP_FRONT = {"and4": {"eq": ["captureMode", "APS_CAPMODE_FRONT_NORMAL"], "eq1": ["paramsHolder->retro_camera_mode", True]}}
NON_POP_GUARD = {"not": {"and": {
    "eq": ["paramsHolder->capture_mode", "common"],
    "not_eq": ["paramsHolder->retro_camera_mode", True],
    "or": {
        "eq": ["captureMode", "APS_CAPMODE_REAR_NORMAL"],
        "eq1": ["captureMode", "APS_CAPMODE_REAR_BOKEH"],
        "eq2": ["captureMode", "APS_CAPMODE_REAR_NIGHT"],
        "eq3": ["captureMode", "APS_CAPMODE_AI_HIGH_PIXEL"],
        "eq4": ["captureMode", "APS_CAPMODE_FRONT_NORMAL"],
        "eq5": ["captureMode", "APS_CAPMODE_FRONT_BOKEH"],
        "eq6": ["captureMode", "APS_CAPMODE_FRONT_NIGHT"],
    },
}}}
STOCK_BASIC_TONE_CONDITION = {"or": {
    "eq": ["captureMode", "APS_CAPMODE_MASTER"],
    "eq1": ["captureMode", "APS_CAPMODE_XPAN_PARALLEL"],
    "and2": {"or": {"eq": ["captureMode", "APS_CAPMODE_AI_HIGH_PIXEL"], "eq1": ["captureMode", "APS_CAPMODE_FRONT_NIGHT"],
                    "eq2": ["captureMode", "APS_CAPMODE_FRONT_NORMAL"], "eq3": ["captureMode", "APS_CAPMODE_FRONT_BOKEH"],
                    "eq4": ["captureMode", "APS_CAPMODE_REAR_NORMAL"], "eq5": ["captureMode", "APS_CAPMODE_REAR_BOKEH"],
                    "eq6": ["captureMode", "APS_CAPMODE_REAR_NIGHT"]},
             "eq": ["paramsHolder->ultra_hdr_enable", True]},
    "and": {"eq": ["captureMode", "APS_CAPMODE_VIDEO"], "eq1": ["paramsHolder->dolby_enable", True]},
}}


def _insert_members(text: str, obj_open: int, entry: dict) -> str:
    """Insert entry's members at the top of the object whose '{' is at obj_open, in the file's style."""
    m = re.compile(r"\{(\s*)").match(text, obj_open)
    ws = m.group(1)
    indent = ws.split("\n")[-1]
    lines = json.dumps(entry, indent=2, separators=(",", ":")).split("\n")[1:-1]
    return text[:m.end()] + ("\n" + indent).join(line[2:] for line in lines) + "," + ws + text[m.end():]


def pop_basictone(text: str) -> str:
    if "paramsHolder->retro_camera_mode" in text:
        raise RuntimeError("decision config already has the POP edits")
    ns, ne = object_with(text, r'"mode"\s*:\s*"SINGLE_ALGO_BASIC_TONE"')
    cs, ce = value_span(text, "condition", ns, ne)
    if json.loads(text[cs:ce]) != STOCK_BASIC_TONE_CONDITION:
        raise RuntimeError("SINGLE_ALGO_BASIC_TONE condition differs from stock 17.0.1.204")
    os_ = re.compile(r'"or"\s*:\s*\{').search(text, cs).end() - 1  # top-level or: the first one in the condition
    a2, _ = value_span(text, "and2", cs, ce)
    text = _insert_members(text, a2, NON_POP_GUARD)  # later offset first
    text = _insert_members(text, os_, {**POP_REAR, **POP_FRONT})
    ns, ne = object_with(text, r'"mode"\s*:\s*"SINGLE_ALGO_BASIC_TONE"')
    cond = json.loads(text[slice(*value_span(text, "condition", ns, ne))])
    expect = {"or": {**POP_REAR, **POP_FRONT, **STOCK_BASIC_TONE_CONDITION["or"]}}
    expect["or"]["and2"] = {**NON_POP_GUARD, **STOCK_BASIC_TONE_CONDITION["or"]["and2"]}
    assert cond == expect
    return text


# 25MP (normal photo, full-binning QBC): same rules as tools/patch_25mp.py, X10PM node names / terms.
NODES_25M = ("ALGO_HR_REAR_UW_DAYTIME_2DOL_25M", "ALGO_HR_REAR_W1X_DAYTIME_2DOL_25M", "ALGO_HR_REAR_T3X_DAYTIME_2DOL_25M")
REMOVE_25M = {"mLimitedQBC", "turboRawNightLimiter", "oplusMeta->com.qti.stats_control.motion_detected",
              "paramsHolder->motion_capture_enable", "paramsHolder->current_burst_capture_type",
              "paramsHolder->under_water_status", "paramsHolder->macro_closeup_enable"}
KEEP_25M = {"currentPipeline", "zoomRatio", "aecDolState", "paramsHolder->full_bining_qbc_open", "hrDebugMode",
            "isSupportHR2Dol", "oplusMeta->com.qti.stats_control.is_flash_snapshot", "captureMode",
            "paramsHolder->key_is_telephoto->false",  # lens selection (telephoto mode off)
            "oplusMeta->com.oplus.aec.flickermode", "currentIso", "dcgVLNotStable", "dcgVSNotStable"}
ISO_OPEN = 999999


def _base(k: str) -> str:
    return re.sub(r"\d+$", "", k)


def _strip(node: dict, seen: dict) -> dict | None:
    out = {}
    for key, body in node.items():
        op = _base(key)
        if op not in ("and", "or", "not"):
            raise RuntimeError(f"unexpected operator {key}")
        kept, always_true = {}, False
        for k, v in body.items():
            if isinstance(v, dict):
                inner = _strip({k: v}, seen)
                if inner is None:
                    always_true = True
                else:
                    kept.update(inner)
                continue
            name = v[0]
            if name in REMOVE_25M:
                seen[name] = seen.get(name, 0) + 1
                always_true = True
                continue
            if name not in KEEP_25M:
                raise RuntimeError(f"unclassified 25M term {name}")
            if name == "currentIso":
                assert _base(k) == "lt" and v[1] == 3000, v
                v = [name, ISO_OPEN]
            kept[k] = v
        if op == "not":
            raise RuntimeError("'not' in a 25M node")
        if (op == "or" and always_true) or not kept:
            continue
        out[key] = kept
    return out or None


def _renumber(node):
    if not isinstance(node, dict):
        return node
    counts, out = {}, {}
    for k, v in node.items():
        b = _base(k)
        i = counts.get(b, 0)
        counts[b] = i + 1
        out[b if i == 0 else f"{b}{i}"] = _renumber(v)
    return out


def unlock_25m(text: str) -> str:
    seen: dict = {}
    for mode in NODES_25M:
        ns, ne = object_with(text, r'"mode"\s*:\s*"' + re.escape(mode) + r'"')
        cs, ce = value_span(text, "condition", ns, ne)
        cond = json.loads(text[cs:ce])
        new = _renumber(_strip(cond, seen))
        assert json.dumps(new).count("currentIso") == 1 and str(ISO_OPEN) in json.dumps(new), mode
        indent = re.search(r"\n([ \t]*)\"condition\"", text[ns:ne]).group(1)
        dumped = json.dumps(new, indent=2, separators=(",", ":")).replace("\n", "\n" + indent)
        text = text[:cs] + dumped + text[ce:]
    missing = REMOVE_25M - set(seen)
    if missing:
        raise RuntimeError(f"25M terms not found: {missing}")
    return text


def aps_thermal(text: str) -> str:
    for tag, value in (("com.oplus.aps.params.qbc.thermallevel", 1000), ("com.oplus.aps.params.turboraw.thermallevel", 24)):
        pat = re.compile(r'("VendorTag":\s*"' + re.escape(tag) + r'",[^{}]*?"Value":\s*")([^"]*)(")', re.S)
        found = pat.findall(text)
        if len(found) != 1 or len(found[0][1].split(",")) != 21:
            raise RuntimeError(f"APS tag {tag}")
        text = pat.sub(lambda m: m.group(1) + ", ".join([str(value)] * 21) + m.group(3), text)
    return text


# ---------------------------------------------------------------- oplus_camera_config
NEW_TAGS = [  # (tag, type, value, feature); count = number of comma separated items (x-separated sizes: as X9U)
    ("com.oplus.feature.tilt.shift.photo.support", "Byte", "1", "1", "tilt"),
    ("com.oplus.feature.retro.camera.support", "Byte", "1", "1", "pop"),
    ("com.oplus.camera.retro.fisheye.enable", "Byte", "1", "1", "pop"),
    ("com.oplus.feature.retro.camera.livephoto.output.size", "Int32", "8", "1296x1296x1728x1296x1728x972x1728x636", "pop"),
    ("com.oplus.gr.mode.support", "Byte", "1", "1", "gr"),
    ("com.oplus.available.gr.mode.zoomvalues", "String", str(GR_AVAILABLE.count(",") + 1), GR_AVAILABLE, "gr"),
    ("com.oplus.gr.mode.marked.zoomvalues", "String", str(GR_MARKED.count(",") + 1), GR_MARKED, "gr"),
    ("com.oplus.camera.livephoto.grmode.support", "Byte", "1", "0", "gr"),
    ("com.oplus.camera.gr.raw.capture_defer.not.support", "Byte", "1", "0", "gr"),
    # 美食 (FineFoodMode, mode id 38 in the more-modes panel); the app and SDK classes are in 7.013 / the X10PM jar
    ("com.oplus.feature.fine.food.mode.support", "Byte", "1", "1", "food"),
    # portrait 6x: NO portrait_third / portrait_four zoom points. With portrait_four set the app sends
    # com.oplus.portrait.body.type = half_body_2nd at that zoom (re.k.P), i.e. the second telephoto, which X10PM
    # does not have: the SDK closes the session and never reconfigures (06_P0问题分析.md P0-2). 6x stays inside
    # the half_body (tele + main) session: PORTRAIT_EDITS only.
]
# Never generated (asserted absent in every variant); x10pm_lib.sh / service.sh still delete old app-side copies.
PORTRAIT_REMOVED = ("com.oplus.portrait_third.zoom.point.specific.value",
                    "com.oplus.portrait_four.zoom.point.specific.value")
# Portrait: stock max 3 -> 6 (140 mm = 2x crop of the 70 mm tele, the stock photo-mode more.tele point), and
# 6(140) appended to the portrait focal-length list. (tag, type, stock count, stock value, new value)
PORTRAIT_EDITS = [
    ("com.oplus.portrait.max.zoom.value", "Float", "1", "3", "6"),
    ("com.oplus.available.none.sat.portrait.all.zoomvalues", "String", "5",
     "1(24),1.47(35),2(47),3(70),3.64(85)", "1(24),1.47(35),2(47),3(70),3.64(85),6(140)"),
]
PORTRAIT_STOCK_KEEP = [  # asserted unchanged: the scheme above relies on them
    ("com.oplus.portrait_second.zoom.point.specific.value", "Float", "1", "2"),
    ("com.oplus.portrait.zoom.value.default", "Float", "1", "3"),
    ("com.oplus.available.none.sat.portrait.lens.focal.length", "String", "2", "1.47(35),3.64(85)"),
    ("com.oplus.more.tele.zoom.point.value", "Float", "1", "6"),
]
STOCK_PREVIEW_HDR = "common,professional,night,highPixel,xpan,underWater,telephoto"
STOCK_CAPTURE_HDR = "common,portrait,professional,night,highPixel,xpan,underWater,telephoto,superText"


def _entry(tag: str, typ: str, count: str, value: str) -> str:
    return f'{{\n  "VendorTag": "{tag}",\n  "Type": "{typ}",\n  "Count": "{count}",\n  "Value": "{value}"\n}}'


def _hdr_with_feats(base: str, feats) -> str:
    val = base
    if "gr" in feats:
        val += ",gr"
    if "food" in feats:
        val += ",fineFood"
    return val


def oplus_camera_config(text: str, feats=ALL) -> str:
    for tag, *_ in NEW_TAGS:
        assert f'"{tag}"' not in text, tag
    for tag in PORTRAIT_REMOVED:
        assert f'"{tag}"' not in text, f"{tag} now in stock: review the portrait 6x scheme"
    preview_new = _hdr_with_feats(STOCK_PREVIEW_HDR, feats)
    capture_new = _hdr_with_feats(STOCK_CAPTURE_HDR, feats)
    for tag, stock_count, stock, new in (
            ("com.oplus.camera.preview.hdr.cap.mode.value", "6", STOCK_PREVIEW_HDR, preview_new),
            ("com.oplus.camera.capture.hdr.cap.mode.value", "9", STOCK_CAPTURE_HDR, capture_new)):
        old = _entry(tag, "String", stock_count, stock)
        text = once(text, old, _entry(tag, "String", str(new.count(",") + 1), new) if new != stock else old, tag)
    for tag, typ, count, stock, new in PORTRAIT_EDITS:
        assert new.count(",") + 1 == int(count) + (1 if typ == "String" else 0)
        old = _entry(tag, typ, count, stock)
        text = once(text, old, _entry(tag, typ, str(new.count(",") + 1), new) if "p6x" in feats else old, tag)
    stock_d = {e["VendorTag"]: e for e in json.loads(text, strict=False)}
    for tag, typ, count, stock in PORTRAIT_STOCK_KEEP:
        assert (stock_d[tag]["Type"], stock_d[tag]["Count"], stock_d[tag]["Value"]) == (typ, count, stock), tag
    for tag in ("com.oplus.portrait.none.sat.max.zoom.value", "com.oplus.portrait.tele.izoom.support",
                "com.oplus.portrait.frame.ratio.support", "com.oplus.portrait.half.body.support",
                "com.oplus.rear.portrait.zoom.fourth.point.not.blur.support", "com.oplus.fine.food.custom.max.zoom"):
        assert f'"{tag}"' not in text, f"{tag} now in stock: review the portrait 6x / food scheme"
    once(text, _entry("com.oplus.camera.mode.data.db.version", "Byte", "1", "5"), "", "db.version 5")
    once(text, _entry("com.oplus.flashlevel.configurable.support", "Int32", "1", "1"), "", "flashlevel 1")
    tail = "\n}\n\n]\n"
    assert text.endswith(tail)
    tags = [t[:4] for t in NEW_TAGS if t[4] in feats]
    if tags:
        text = text[: -len(tail)] + "\n},\n\n" + ",\n\n".join(_entry(*t) for t in tags) + "\n\n]\n"
    d = {e["VendorTag"]: e for e in json.loads(text, strict=False)}
    for tag, typ, count, value, feat in NEW_TAGS:
        assert (d.get(tag) == {"VendorTag": tag, "Type": typ, "Count": count, "Value": value}) if feat in feats else tag not in d, tag
    assert d["com.oplus.camera.capture.hdr.cap.mode.value"]["Count"] == str(capture_new.count(",") + 1)
    assert d["com.oplus.camera.preview.hdr.cap.mode.value"]["Count"] == ("6" if preview_new == STOCK_PREVIEW_HDR else str(preview_new.count(",") + 1))
    p6 = "p6x" in feats
    assert d["com.oplus.portrait.max.zoom.value"]["Value"] == ("6" if p6 else "3")
    pz = d["com.oplus.available.none.sat.portrait.all.zoomvalues"]
    assert (pz["Count"] == "6" and pz["Value"].endswith(",6(140)")) if p6 else (pz["Count"] == "5" and "6(140)" not in pz["Value"])
    for tag in PORTRAIT_REMOVED:
        assert tag not in d, f"{tag} must not be generated (half_body_2nd = second tele, absent on X10PM)"
    return text


# ---------------------------------------------------------------- setting_Retro
def retro_ini(stock: str, x9u_retro: str) -> str:
    """X10 stock ini with the [switch] / [forAppSwitch] / [VigTable] Str* values of the X9U setting_Retro ini.
    Table sizes and everything else stay X10 (the X10 photo ini uses 16^3 SC/CWCM tables, X9U 32^3)."""
    def values(t):
        sec, out = None, {}
        for line in t.splitlines():
            m = re.match(r"\s*\[(\w+)\]", line)
            if m:
                sec = m.group(1)
                continue
            m = re.match(r"\s*(\w+)\s*=\s*(\S+)", line)
            if m:
                out[(sec, m.group(1))] = m.group(2)
        return out
    want = {k: v for k, v in values(x9u_retro).items()
            if k[0] in ("switch", "forAppSwitch") or (k[0] == "VigTable" and k[1].startswith("Str"))}
    have = values(stock)
    out, sec = [], None
    for line in stock.splitlines(keepends=True):
        m = re.match(r"\s*\[(\w+)\]", line)
        if m:
            sec = m.group(1)
        m = re.match(r"(\s*(\w+)\s*=\s*)(\S+)(.*)", line, re.S)
        if m and (sec, m.group(2)) in want:
            line = m.group(1) + want[(sec, m.group(2))] + m.group(4)
        out.append(line)
    missing = set(want) - set(have)
    if missing:
        raise RuntimeError(f"retro ini keys missing in X10 stock: {missing}")
    return "".join(out)


# ---------------------------------------------------------------- main
def sha(p: Path) -> str:
    return hashlib.sha256(p.read_bytes()).hexdigest()[:16]


def subsets(feats):
    """Every non-empty subset of feats (canonical FEATURES order)."""
    from itertools import combinations
    for n in range(1, len(feats) + 1):
        for combo in combinations(feats, n):
            yield frozenset(combo)


def _write_hashes() -> None:
    content = "".join(
        f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.relative_to(OUT).as_posix()}\n"
        for p in sorted(OUT.rglob("*")) if p.is_file() and p.name not in ("README.md", "SHA256SUMS")
    )
    (OUT / "SHA256SUMS").write_bytes(content.encode("utf-8"))


def refresh_assets() -> None:
    """Refresh derived POP/GR assets, fineFood HDR variant edits, and SHA256SUMS without requiring a firmware dump."""
    OUT.mkdir(parents=True, exist_ok=True)
    pop_dir = OUT / "meishe_lut_pop"
    pop_dir.mkdir(parents=True, exist_ok=True)
    fisheye = gen_pop_assets.build_fisheyelayer()
    gen_pop_assets.verify_bytes(fisheye)
    (pop_dir / "fisheyelayer.rgba.bin").write_bytes(fisheye)

    gr_dir = OUT / "meishe_lut_gr"
    gr_dir.mkdir(parents=True, exist_ok=True)
    for name, data in gr_luts.build(REPO).items():
        (gr_dir / name).write_bytes(data)

    cfg_dir = OUT / "variants/oplus_camera_config"
    if cfg_dir.is_dir():
        for p in sorted(cfg_dir.iterdir()):
            if not p.is_file():
                continue
            feats = set(p.name.split("+"))
            text = p.read_text("utf-8").replace("\r\n", "\n")
            for tag, stock_count, base in (
                ("com.oplus.camera.preview.hdr.cap.mode.value", "6", STOCK_PREVIEW_HDR),
                ("com.oplus.camera.capture.hdr.cap.mode.value", "9", STOCK_CAPTURE_HDR),
            ):
                new_val = _hdr_with_feats(base, feats)
                new_count = stock_count if new_val == base else str(new_val.count(",") + 1)
                pat = re.compile(
                    r'(\{\s*"VendorTag":\s*"' + re.escape(tag) + r'",\s*"Type":\s*"String",\s*"Count":\s*")[^"]+(",\s*"Value":\s*")[^"]+("\s*\})',
                    re.S,
                )
                m = pat.search(text)
                if not m:
                    raise RuntimeError(f"missing {tag} in {p}")
                text = pat.sub(lambda mm: mm.group(1) + new_count + mm.group(2) + new_val + mm.group(3), text, count=1)
            d = {e["VendorTag"]: e for e in json.loads(text, strict=False)}
            assert d["com.oplus.camera.capture.hdr.cap.mode.value"]["Value"] == _hdr_with_feats(STOCK_CAPTURE_HDR, feats)
            assert d["com.oplus.camera.preview.hdr.cap.mode.value"]["Value"] == _hdr_with_feats(STOCK_PREVIEW_HDR, feats)
            p.write_bytes(text.encode("utf-8"))
    _write_hashes()
    print("Refreshed POP/GR assets, fineFood HDR variants, and SHA256SUMS in", OUT)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dump", default=os.environ.get("X10PM_DUMP", "/workspace/work/dump/x"))
    ap.add_argument("--refresh-assets", action="store_true")
    args = ap.parse_args()
    if args.refresh_assets:
        refresh_assets()
        return
    dump = Path(args.dump)
    cfg = dump / "odm/etc/camera/config"
    OUT.mkdir(parents=True, exist_ok=True)
    import shutil
    for stale in ["variants", "unlock25mp", "setting_Retro", "meishe_lut_gr", "meishe_lut_pop", *FILE_FEATURES]:
        target = OUT / stale
        if target.is_dir():
            shutil.rmtree(target)
        elif target.exists():
            target.unlink()
    (OUT / "unlock25mp").mkdir()
    (OUT / "setting_Retro").mkdir()

    def read(name):
        return decrypt(cfg / name).decode("utf-8")

    def write(rel, data, quiet=False):
        p = OUT / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data if isinstance(data, bytes) else data.encode("utf-8"))
        if not quiet:
            print(f"  {rel}: {p.stat().st_size} bytes")

    # One file per bound config and per non-empty subset of the switches it depends on: variants/<file>/<key>,
    # key = the switches joined by '+' in FEATURES order (x10pm_lib.sh builds the same key at boot). With none of
    # them on, the file is not bound at all (stock, still encrypted).
    stock_feature = (cfg / "camera_unit_feature_config.protobuf").read_bytes()
    makers = {
        "camera_unit_config": lambda f: camera_unit_config(read("camera_unit_config"), f),
        "camera_unit_feature_config.protobuf": lambda f: gen_feature_config.build(stock_feature, [MODE_OF[x] for x in f if x in MODE_OF]),
        "oplus_camera_config": lambda f: oplus_camera_config(read("oplus_camera_config"), f),
        "oplus_camera_algo_switch_config": lambda f: algo_switch(read("oplus_camera_algo_switch_config"), f),
        "oplus_camera_preview_decision_config.json": lambda f: pop_basictone(read("oplus_camera_preview_decision_config.json")),
    }
    for name, deps in FILE_FEATURES.items():
        count = 0
        for f in subsets(deps):
            write(f"variants/{name}/{variant_key(f)}", makers[name](f), quiet=True)
            count += 1
        print(f"  variants/{name}: {count} variants")
    decision = read("oplus_camera_preview_decision_config.json")
    # Normal-mode 25MP copies (served by unlock25mp.cpp from the camera's files): with and without the POP edits.
    write("unlock25mp/oplus_camera_preview_decision_config.json", unlock_25m(decision))
    write("unlock25mp/oplus_camera_preview_decision_config.json.pop", pop_basictone(unlock_25m(decision)))
    write("unlock25mp/oplus_camera_aps_config", aps_thermal(read("oplus_camera_aps_config")))
    # GR & POP filter/mask LUTs (switches gr / pop only): merged into /odm/etc/camera/meishe_lut by x10pm_lib.sh.
    stock_luts = {p.name for p in (dump / "odm/etc/camera/meishe_lut").iterdir()}
    for name, data in gr_luts.build(REPO).items():
        assert name not in stock_luts, f"{name} now in stock meishe_lut: drop it from the GR payload"
        write(f"meishe_lut_gr/{name}", data)
    fisheye = gen_pop_assets.build_fisheyelayer()
    gen_pop_assets.verify_bytes(fisheye)
    assert "fisheyelayer.rgba.bin" not in stock_luts, "fisheyelayer.rgba.bin now in stock meishe_lut"
    write("meishe_lut_pop/fisheyelayer.rgba.bin", fisheye)
    bt = dump / "odm/etc/camera/basictone/setting"
    for ini in ("SimTool_Master.ini", "SimTool_Photo_Master.ini"):
        stock = (bt / ini).read_bytes().decode("utf-8")
        write(f"setting_Retro/{ini}", retro_ini(stock, (X9U_PAYLOAD / "setting_Retro" / ini).read_text("utf-8")))

    # Checked, nothing to ship:
    audio = (dump / "odm/etc/audio/audio_policy_volumes.xml").read_text("utf-8")
    assert re.search(r'stream="AUDIO_STREAM_ENFORCED_AUDIBLE" deviceCategory="DEVICE_CATEGORY_SPEAKER"\s*'
                     r'ref="DEFAULT_SYSTEM_VOLUME_CURVE"/>', audio), "X10 enforced speaker curve changed: port tools/patch_audio_volumes.py"
    hw = (dump / "odm/etc/camera/CameraHWConfiguration.config").read_text("utf-8", "replace")
    assert "[InsensorZoom]" not in hw and "iZoomSettins" not in hw, "X10 has a CHI ISZ table now: review the pro video ISZ patch"
    for rel in ("x10_basictone",):  # X9U ships the X10 BasicTone tree; on X10PM it is stock
        for f in (X9U_PAYLOAD / rel).rglob("*"):
            if f.is_file():
                s = dump / "odm/etc/camera/basictone" / f.relative_to(X9U_PAYLOAD / rel)
                assert s.is_file() and s.read_bytes() == f.read_bytes(), f"x10_basictone differs from stock: {f}"

    inputs = ["camera_unit_config", "camera_unit_feature_config.protobuf", "oplus_camera_config",
              "oplus_camera_algo_switch_config", "oplus_camera_preview_decision_config.json", "oplus_camera_aps_config"]
    readme = ["# X10PM payload (generated by tools/x10pm/build_payload.py; do not edit by hand)", "",
              "Stock inputs (PMX110_17.0.1.204, sha256/16):"]
    readme += [f"- odm/etc/camera/config/{n}: {sha(cfg / n)}" for n in inputs]
    readme += [f"- odm/etc/camera/basictone/setting/{n}: {sha(bt / n)}" for n in ("SimTool_Master.ini", "SimTool_Photo_Master.ini")]
    readme += ["", "Switch dependencies (variants/<file>/<key>, key = switches joined by '+'; none on = not bound):"]
    readme += [f"- {n}: {', '.join(d)}" for n, d in FILE_FEATURES.items()]
    readme += ["", "Outputs (sha256/16):"]
    readme += [f"- {p.relative_to(OUT)}: {sha(p)}" for p in sorted(OUT.rglob("*")) if p.is_file() and p.name not in ("README.md", "SHA256SUMS")]
    _write_hashes()
    (OUT / "README.md").write_bytes(("\n".join(readme) + "\n").encode("utf-8"))
    print("X10PM payload written to", OUT)


if __name__ == "__main__":
    main()
