#!/usr/bin/env python3
"""Build module/x10pm/lib64/libAlgoInterface.so from the X10PM (PMX110) stock libAlgoInterface.so.

Stock: md5 bf6e4895134819d1513ca28ce9dad15d, build-id 565b444890b1e851c31694a8575b739f
(/odm/lib64/libAlgoInterface.so, ColorOS PMX110_17.0.1.204(CN01)).

Patches (see /workspace/work/re/drive/report_algo.md):
  (a) POP/SDR captures also get the BasicTone node:
        ApsCapDecisionRearNormal26015::addCommonPipelines  0x1257c9c  tbz w0,#0 -> nop
        ApsCapDecisionFrontNormal26015::addCommonPipelines 0x1278074  tbz w0,#0 -> nop
  (b) BasicTone precheck "POP and all four values 0 -> skip": 0xff8b50 cbz w8 -> nop (fn 0xff89a0)
  (c) portrait/front palette pipelines: NOT needed, stock X10PM adds palette nodes in all four
      *26015 classes.
  (d) grain gate: two trampolines (tools/x10pm/algo_tail.S) in the code cave after .plt,
        setMesheFilterParam join 0xa51428 -> grain_join; doFilterProcessV2 0xa540d4 -> skip_check.
      The RX PT_LOAD p_filesz/p_memsz grows 0x117ba30 -> 0x117c000 to map the cave.

Every original word (and neighbour context) is verified before anything is written; any mismatch
aborts without output. Usage:
  patch_algointerface.py [--in STOCK] [--out OUT]     build OUT (default module/x10pm/lib64/...)
  patch_algointerface.py --check [--in STOCK] [--out OUT]   rebuild in memory, compare with OUT
Assembling the tail needs clang + ld.lld + llvm-objcopy; without them the committed
tools/x10pm/algo_tail.bin is used (its words are verified against the expected encodings anyway).
"""
from __future__ import annotations

import argparse
import hashlib
import shutil
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
STOCK = Path("/workspace/work/dump/x/odm/lib64/libAlgoInterface.so")
OUT = REPO / "module/x10pm/lib64/libAlgoInterface.so"
TAIL_S = HERE / "algo_tail.S"
TAIL_LD = HERE / "algo_tail.ld"
TAIL_BIN = HERE / "algo_tail.bin"

STOCK_MD5 = "bf6e4895134819d1513ca28ce9dad15d"
STOCK_BUILD_ID = "565b444890b1e851c31694a8575b739f"
STOCK_SIZE = 27897128

NOP = 0xD503201F

# ---- code cave ----
CAVE_FREE_START = 0x1657A30   # end of .plt == end of RX PT_LOAD
CAVE = 0x1657A40              # tail link address (algo_tail.ld)
CAVE_END = 0x1658000          # next PT_LOAD (RW, .data.rel.ro)
RX_VADDR = 0x4DC000
RX_SIZE_OLD = 0x117BA30
RX_SIZE_NEW = CAVE_END - RX_VADDR  # 0x117c000

# ---- (a)/(b) NOP sites: addr -> (orig, {neighbour addr: word}) ----
NOP_SITES = {
    0x1257C9C: (0x36000440, {0x1257C98: 0x97CACE5F, 0x1257CA0: 0x394163E8}),  # RearNormal26015, bl getSettingBool
    0x1278074: (0x36000440, {0x1278070: 0x97CA4D69, 0x1278078: 0x394163E8}),  # FrontNormal26015, bl getSettingBool
    0xFF8B50: (0x340001C8, {0xFF8B4C: 0x2A090108, 0xFF8B54: 0x2A1F03F3}),     # BasicTone precheck cbz w8
}

# ---- (d) grain gate ----
JOIN = 0xA51428               # ldrb w9, [x23]
JOIN_ORIG = 0x394002E9
JOIN_CTX = {0xA51424: 0x942FABC7, 0xA5142C: 0x5290221C, 0xA51420: 0x14000002}
SKIP = 0xA540D4               # cbnz w11, 0xa54200
SKIP_ORIG = 0x3500096B
SKIP_CTX = {0xA540D0: 0x9A890148, 0xA540D8: 0xB5000948, 0xA540DC: 0x5286F7A8}
GRAIN_BLOCK = 0xA50C10
PROCESS = 0xA54200
GET_FLOAT = 0x515628
KEY_GRAIN = 0x1DCDB9
# words the tail relies on (entry fingerprints of its targets)
TARGET_CTX = {
    GRAIN_BLOCK: 0xD0008FE8,          # adrp x8, ...
    GRAIN_BLOCK + 0x30: 0xBD4073E0,   # 0xa50c40 ldr s0, [sp, #0x70] (amount slot)
    0xA50C78: 0xF8796AA0,             # ldr x0, [x21, x25] (needs w25 = 0x8110)
    0xA50C54: 0xBD0046C0,             # str s0, [x22, #0x44] (x22 = SMsEffectParam*)
    0xA4DC68: 0xAA0303F6,             # prologue: mov x22, x3
    0xA4E2FC: 0xBD0073E0,             # str s0, [sp, #0x70] (filter_grain_amount read)
    PROCESS: 0xB0006108,
    GET_FLOAT: None,                  # checked via the fingerprint below
    0xA53C78: 0x91402018,             # add x24, x0, #8, lsl #12
    0xA53DA0: 0xF9408B00,             # retro read: ldr x0, [x24, #0x110]
    0xA53DA4: 0x910C23E1,             # retro read: add x1, sp, #0x308
    0xA53DC4: 0x97EB0619,             # retro read: bl getFloat
}
KEY_BYTES = b"filter_grain_amount\x00"

EXPECTED_TAIL = [
    0xBD4073E0, 0x1E202008, 0x54000064, 0x394002E9, 0x17CFE677, 0x1E214000, 0xBD0073E0, 0x52902219,
    0x17CFE46C,                                                     # grain_join (0x1657a40)
    0x3500022B, 0xB5000208, 0xB0FF5C29, 0x9136E529, 0xF9408B00, 0x3DC00120, 0xB940112A, 0x528004C8,
    0x910C23E1, 0x390C23E8, 0x3C801020, 0xB801102A, 0x2F00E400, 0x97BAF6E4, 0x1E202008, 0x54000044,
    0x17CFF18E, 0x17CFF1D6,                                         # skip_check (0x1657a64)
]
GRAIN_JOIN_ADDR = CAVE
SKIP_CHECK_ADDR = CAVE + 9 * 4

# nat1 verifies these words at runtime: they must stay stock.
NAT1_WORDS = [0x50AA88] + list(range(0xFEB5A4, 0xFEB5DC + 4, 4)) + [0xFEB8B8, 0xFEB344, 0xFEA5B8, 0xFEA5C4,
                                                                 0xFE8F7C, 0xA42EA0]


def fail(msg: str) -> None:
    raise SystemExit(f"ERROR: {msg}")


def b_to(src: int, dst: int) -> int:
    return 0x14000000 | (((dst - src) >> 2) & 0x3FFFFFF)


def build_id(data: bytes) -> str:
    e_shoff, = struct.unpack_from("<Q", data, 0x28)
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 0x3A)
    for i in range(e_shnum):
        sh = e_shoff + i * e_shentsize
        sh_type, = struct.unpack_from("<I", data, sh + 4)
        off, size = struct.unpack_from("<QQ", data, sh + 0x18)
        if sh_type != 7:  # SHT_NOTE
            continue
        p = off
        while p < off + size:
            namesz, descsz, ntype = struct.unpack_from("<III", data, p)
            name = data[p + 12:p + 12 + namesz]
            desc_off = p + 12 + ((namesz + 3) & ~3)
            if ntype == 3 and name.rstrip(b"\0") == b"GNU":
                return data[desc_off:desc_off + descsz].hex()
            p = desc_off + ((descsz + 3) & ~3)
    return ""


def phdrs(data: bytes):
    e_phoff, = struct.unpack_from("<Q", data, 0x20)
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 0x36)
    out = []
    for i in range(e_phnum):
        at = e_phoff + i * e_phentsize
        p_type, p_flags, p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_align = struct.unpack_from(
            "<IIQQQQQQ", data, at)
        out.append(dict(at=at, type=p_type, flags=p_flags, offset=p_offset, vaddr=p_vaddr,
                        filesz=p_filesz, memsz=p_memsz))
    return out


def load_offsets() -> dict:
    import json
    return json.loads((HERE / "algo_offsets.json").read_text())


def assemble_tail() -> bytes:
    tools = [shutil.which(t) for t in ("clang", "ld.lld", "llvm-objcopy")]
    if not all(tools):
        print("clang/ld.lld/llvm-objcopy missing: using committed", TAIL_BIN.name)
        return TAIL_BIN.read_bytes()
    with tempfile.TemporaryDirectory() as td:
        o, elf, binp = (Path(td) / n for n in ("t.o", "t.elf", "t.bin"))
        subprocess.run(["clang", "-c", "--target=aarch64-linux-android", str(TAIL_S), "-o", str(o)], check=True)
        subprocess.run(["ld.lld", "-T", str(TAIL_LD), "-e", "grain_join", "-o", str(elf), str(o)], check=True)
        nm = subprocess.run(["llvm-nm", str(elf)], capture_output=True, text=True).stdout if shutil.which(
            "llvm-nm") else ""
        for line in nm.splitlines():
            parts = line.split()
            if len(parts) == 3 and parts[2] == "grain_join" and int(parts[0], 16) != GRAIN_JOIN_ADDR:
                fail("grain_join linked at wrong address")
            if len(parts) == 3 and parts[2] == "skip_check" and int(parts[0], 16) != SKIP_CHECK_ADDR:
                fail("skip_check linked at wrong address")
        subprocess.run(["llvm-objcopy", "-O", "binary", "--only-section=.text", str(elf), str(binp)], check=True)
        tail = binp.read_bytes()
    if TAIL_BIN.exists() and TAIL_BIN.read_bytes() != tail:
        print("WARNING: assembled tail differs from committed algo_tail.bin (update it if algo_tail.S changed)")
    return tail


def build(stock: bytes) -> bytes:
    off = load_offsets()
    if hashlib.md5(stock).hexdigest() != STOCK_MD5:
        fail(f"stock md5 {hashlib.md5(stock).hexdigest()} != {STOCK_MD5}")
    if build_id(stock) != STOCK_BUILD_ID:
        fail(f"build-id {build_id(stock)} != {STOCK_BUILD_ID}")
    if len(stock) != STOCK_SIZE:
        fail("size mismatch")
    data = bytearray(stock)
    word = lambda a: struct.unpack_from("<I", data, a)[0]  # noqa: E731
    put = lambda a, v: struct.pack_into("<I", data, a, v)  # noqa: E731

    def expect(a: int, v: int, what: str) -> None:
        if word(a) != v:
            fail(f"{what}: word at {a:#x} is {word(a):#010x}, expected {v:#010x}")

    # file offset == vaddr for the RX segment (checked here)
    ph = phdrs(data)
    rx = [p for p in ph if p["type"] == 1 and p["flags"] == 5]
    if len(rx) != 1 or rx[0]["vaddr"] != RX_VADDR or rx[0]["offset"] != RX_VADDR:
        fail("unexpected RX PT_LOAD")
    rx = rx[0]
    if rx["filesz"] != RX_SIZE_OLD or rx["memsz"] != RX_SIZE_OLD:
        fail(f"RX PT_LOAD size {rx['filesz']:#x}/{rx['memsz']:#x} != {RX_SIZE_OLD:#x}")
    nxt = min(p["vaddr"] for p in ph if p["type"] == 1 and p["vaddr"] > RX_VADDR)
    if nxt < CAVE_END:
        fail(f"next PT_LOAD at {nxt:#x} overlaps grown RX segment")
    if any(data[CAVE_FREE_START:CAVE_END]):
        fail("cave 0x1657a30-0x1658000 not zero")

    # fingerprints of everything we jump to or rely on
    for a, (orig, ctx) in NOP_SITES.items():
        expect(a, orig, "nop site")
        for c, v in ctx.items():
            expect(c, v, f"context of {a:#x}")
    expect(JOIN, JOIN_ORIG, "setMesheFilterParam join")
    for c, v in JOIN_CTX.items():
        expect(c, v, "join context")
    expect(SKIP, SKIP_ORIG, "doFilterProcessV2 skip check")
    for c, v in SKIP_CTX.items():
        expect(c, v, "skip context")
    for a, v in TARGET_CTX.items():
        if v is not None:
            expect(a, v, "target context")
    gf = bytes.fromhex(off["functions"]["getFloat"]["fingerprint"])
    if bytes(data[GET_FLOAT:GET_FLOAT + len(gf)]) != gf:
        fail("getFloat fingerprint mismatch")
    if bytes(data[KEY_GRAIN:KEY_GRAIN + len(KEY_BYTES)]) != KEY_BYTES:
        fail("key string mismatch")
    nat1_before = {a: word(a) for a in NAT1_WORDS}

    # tail
    tail = assemble_tail()
    words = list(struct.unpack(f"<{len(tail) // 4}I", tail))
    if words != EXPECTED_TAIL:
        fail("tail encoding differs from the expected words (algo_tail.S changed?)")
    if CAVE + len(tail) > CAVE_END:
        fail("tail overflows cave")
    data[CAVE:CAVE + len(tail)] = tail

    # (a)/(b)
    for a in NOP_SITES:
        put(a, NOP)
    # (d)
    put(JOIN, b_to(JOIN, GRAIN_JOIN_ADDR))
    put(SKIP, b_to(SKIP, SKIP_CHECK_ADDR))
    # grow RX PT_LOAD
    struct.pack_into("<QQ", data, rx["at"] + 0x20, RX_SIZE_NEW, RX_SIZE_NEW)

    # only the intended bytes changed
    allowed = set()
    for a in list(NOP_SITES) + [JOIN, SKIP]:
        allowed.update(range(a, a + 4))
    allowed.update(range(CAVE, CAVE + len(tail)))
    allowed.update(range(rx["at"] + 0x20, rx["at"] + 0x30))
    diff = _diff(stock, data)
    stray = [i for i in diff if i not in allowed]
    if stray:
        fail(f"unexpected byte changes at {[hex(i) for i in stray[:8]]}")
    for a, v in nat1_before.items():
        if word(a) != v:
            fail(f"nat1 word {a:#x} changed")
    return bytes(data)


def _diff(a: bytes, b: bytes) -> list[int]:
    out = []
    step = 1 << 16
    for base in range(0, len(a), step):
        if a[base:base + step] != b[base:base + step]:
            out.extend(i for i in range(base, min(base + step, len(a))) if a[i] != b[i])
    return out


def verify(out: bytes) -> None:
    """Disassemble every patched site and the tail, check each branch target."""
    try:
        import capstone
    except ImportError:
        print("WARNING: python capstone missing: disassembly verify skipped (byte-level checks done)")
        return
    md = capstone.Cs(capstone.CS_ARCH_ARM64, capstone.CS_MODE_ARM)

    def ins(a):
        i = next(md.disasm(out[a:a + 4], a))
        return i

    def target(i):
        return int(i.op_str.split("#")[-1], 16)

    print("== patched sites")
    for a in NOP_SITES:
        i = ins(a)
        print(f"  {a:#x}: {i.mnemonic} {i.op_str}")
        assert i.mnemonic == "nop"
    for a, dst in ((JOIN, GRAIN_JOIN_ADDR), (SKIP, SKIP_CHECK_ADDR)):
        i = ins(a)
        print(f"  {a:#x}: {i.mnemonic} {i.op_str}")
        assert i.mnemonic == "b" and target(i) == dst
    print("== tail")
    want = {  # branch address -> target
        CAVE + 0x08: CAVE + 0x14, CAVE + 0x10: 0xA5142C, CAVE + 0x20: GRAIN_BLOCK,
        SKIP_CHECK_ADDR + 0x00: SKIP_CHECK_ADDR + 0x44, SKIP_CHECK_ADDR + 0x04: SKIP_CHECK_ADDR + 0x44,
        SKIP_CHECK_ADDR + 0x34: GET_FLOAT, SKIP_CHECK_ADDR + 0x3C: SKIP_CHECK_ADDR + 0x44,
        SKIP_CHECK_ADDR + 0x40: 0xA540DC, SKIP_CHECK_ADDR + 0x44: PROCESS,
    }
    seen = set()
    for i in md.disasm(out[CAVE:CAVE + 4 * len(EXPECTED_TAIL)], CAVE):
        line = f"  {i.address:#x}: {i.mnemonic:6} {i.op_str}"
        if i.address in want:
            t = target(i)
            assert t == want[i.address], f"bad target at {i.address:#x}"
            seen.add(i.address)
            line += "   ok"
        if i.mnemonic == "adrp":
            adrp_page = target(i)
        if i.mnemonic == "add" and i.address == SKIP_CHECK_ADDR + 0x0C:
            assert adrp_page + 0xDB9 == KEY_GRAIN
            line += f"   -> {KEY_GRAIN:#x} {out[KEY_GRAIN:KEY_GRAIN + 19].decode()}"
        print(line)
    assert seen == set(want), "missing branches"
    if shutil.which("llvm-readelf"):
        with tempfile.NamedTemporaryFile(suffix=".so") as f:
            f.write(out)
            f.flush()
            r = subprocess.run(["llvm-readelf", "-l", f.name], capture_output=True, text=True).stdout
        for line in r.splitlines():
            if "LOAD" in line:
                print(" ", line.strip())
        assert "0x117c000 0x117c000 R E" in r, "RX PT_LOAD not grown"
    print("verify: OK")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--in", dest="inp", type=Path, default=STOCK)
    ap.add_argument("--out", type=Path, default=OUT)
    ap.add_argument("--check", action="store_true", help="rebuild in memory and compare with --out")
    a = ap.parse_args()
    stock = a.inp.read_bytes()
    out = build(stock)
    verify(out)
    md5 = hashlib.md5(out).hexdigest()
    if a.check:
        if not a.out.exists():
            fail(f"{a.out} missing")
        have = hashlib.md5(a.out.read_bytes()).hexdigest()
        if have != md5:
            fail(f"{a.out} md5 {have} != rebuilt {md5}")
        print(f"check OK: {a.out} md5 {md5}")
        return
    a.out.parent.mkdir(parents=True, exist_ok=True)
    a.out.write_bytes(out)
    print(f"wrote {a.out} md5 {md5}")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        sys.exit(f"VERIFY FAILED: {e}")
