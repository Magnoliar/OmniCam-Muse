#!/usr/bin/env python3
"""Verify every offset the native hooks use on X9U and X10PM, and generate the per-device offset headers.

Usage: native_offsets.py [--x9 DIR] [--x10 DUMPDIR] [--out app/src/main/cpp]

Checks (lief + capstone), for each library:
  * the GNU build-id;
  * the exported function each anchor belongs to;
  * every structure-field offset, by finding the instruction inside that exported function whose memory operand
    uses it (the header records that instruction's offset and its word, which the runtime guard re-reads);
  * getSettingInt: the call site inside getLmtParamsV1 must be a BL to it, and its first instruction words are recorded;
  * the natural-mode eps pair (mov/movk 0x33d6bf95) inside mergedGdfUpsampleAndCalOutput.
Any failure aborts with a non-zero exit and writes nothing.
"""
import argparse, os, struct, sys
import lief, capstone

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
ap = argparse.ArgumentParser()
ap.add_argument('--x9', default='/workspace/work/re/x9')
ap.add_argument('--x10', default='/workspace/work/dump/x')
ap.add_argument('--out', default=os.path.join(ROOT, 'app/src/main/cpp'))
args = ap.parse_args()

md = capstone.Cs(capstone.CS_ARCH_ARM64, capstone.CS_MODE_ARM)
md.detail = True


class Lib:
    def __init__(self, path):
        self.path = path
        self.elf = lief.ELF.parse(path)
        self.data = open(path, 'rb').read()
        self.syms = {s.name: s for s in self.elf.dynamic_symbols if s.value}
        bid = None
        for n in self.elf.notes:
            if n.type == lief.ELF.Note.TYPE.GNU_BUILD_ID:
                bid = bytes(n.description).hex()
        self.build_id = bid

    def off(self, va):
        return self.elf.virtual_address_to_offset(va)

    def word(self, va):
        return struct.unpack_from('<I', self.data, self.off(va))[0]

    def words(self, va, n):
        return [self.word(va + 4 * i) for i in range(n)]

    def func(self, name):
        s = self.syms.get(name)
        if not s or not s.size:
            sys.exit(f'FAIL {os.path.basename(self.path)}: no export {name}')
        return s.value, s.size

    def insns(self, name):
        start, size = self.func(name)
        code = self.data[self.off(start):self.off(start) + size]
        return list(md.disasm(code, start))


def fail(msg):
    sys.exit('FAIL ' + msg)


def field_anchor(lib, fn, disp, kind=None):
    """First instruction in fn with a memory operand [xN, #disp] or 'add xD, xN, #disp'."""
    for i in lib.insns(fn):
        for op in i.operands:
            if op.type == capstone.arm64.ARM64_OP_MEM and op.mem.disp == disp:
                return i.address, lib.word(i.address), f'{i.mnemonic} {i.op_str}'
        if i.mnemonic == 'add' and i.op_str.endswith(f'#{hex(disp)}'):
            return i.address, lib.word(i.address), f'{i.mnemonic} {i.op_str}'
    fail(f'{os.path.basename(lib.path)}: no access to +{hex(disp)} in {fn}')


def bl_target(word, at):
    if word >> 26 != 0b100101:
        return None
    imm = word & 0x3ffffff
    if imm & 0x2000000:
        imm -= 1 << 26
    return at + 4 * imm


LMT_V1 = '_ZN7android14getLmtParamsV1ER12ProcessParamPNS_15AlgoProcessDataEi'


def algo(lib, get_setting_int, call_site, expect_bid):
    if lib.build_id != expect_bid:
        fail(f'{lib.path} build-id {lib.build_id} != {expect_bid}')
    start, size = lib.func(LMT_V1)
    if not start <= call_site < start + size:
        fail(f'call site {hex(call_site)} outside getLmtParamsV1')
    w = lib.word(call_site)
    if bl_target(w, call_site) != get_setting_int:
        fail(f'{hex(call_site)} is not bl {hex(get_setting_int)} ({w:#x})')
    return {
        'build_id': lib.build_id,
        'get_setting_int': get_setting_int,
        'get_setting_int_words': lib.words(get_setting_int, 4),
        'lmt_v1': start,
        'lmt_call_site': call_site,
        'lmt_call_word': w,
    }


def basictone(lib, expect_bid, load_lut_sym, cache_key, loaded, lut_slots, dest, context_syms, setting_dir=None):
    if lib.build_id != expect_bid:
        fail(f'{lib.path} build-id {lib.build_id} != {expect_bid}')
    anchors = []
    for disp, what in ((cache_key, 'cache key'), (loaded, 'loaded flag')):
        a = field_anchor(lib, load_lut_sym, disp)
        anchors.append((what, disp) + a)
    if setting_dir is not None:
        anchors.append(('setting dir', setting_dir) + field_anchor(lib, load_lut_sym, setting_dir))
    for sym in context_syms:
        for disp, what in zip(lut_slots + [dest], ['LMT table', 'ODT table', 'SC+CWCM table', 'merge dest']):
            anchors.append((f'{what} ({"loadContext_CPU" if "CPU" in sym else "loadContext"})', disp) + field_anchor(lib, sym, disp))
    return {'build_id': lib.build_id, 'anchors': anchors,
            'load_lut': lib.func(load_lut_sym)[0]}


def eps_pair(lib, expect_bid, fn_prefix, mov, movk, fn_off):
    if lib.build_id != expect_bid:
        fail(f'{lib.path} build-id {lib.build_id} != {expect_bid}')
    names = [n for n in lib.syms if n.startswith(fn_prefix)]
    if len(names) != 1 or lib.syms[names[0]].value != fn_off:
        fail(f'mergedGdfUpsampleAndCalOutput export mismatch {names}')
    start, size = lib.func(names[0])
    hits = []
    insns = lib.insns(names[0])
    for k, i in enumerate(insns):
        w = lib.word(i.address)
        if (w & ~((0xffff << 5) | 0x1f)) == 0x52800000 and ((w >> 5) & 0xffff) == 0xbf95:
            reg = w & 0x1f
            for j in insns[k + 1:k + 17]:
                if lib.word(j.address) == (0x72a00000 | (0x33d6 << 5) | reg):
                    hits.append((i.address, j.address))
                    break
    if hits != [(mov, movk)]:
        fail(f'eps pair {[(hex(a), hex(b)) for a, b in hits]} != {(hex(mov), hex(movk))}')
    return {'build_id': lib.build_id, 'fn': start, 'mov': mov, 'movk': movk,
            'mov_word': lib.word(mov), 'movk_word': lib.word(movk)}


def plain(lib, expect_bid, sym):
    if lib.build_id != expect_bid:
        fail(f'{lib.path} build-id {lib.build_id} != {expect_bid}')
    s = lib.func(sym)[0]
    return {'build_id': lib.build_id, 'sym': s, 'words': lib.words(s, 4)}


x9, x10 = args.x9, args.x10
X9U = {
    'algo': algo(Lib(f'{x9}/libAlgoInterface.so'), 0x150cdd0, 0x2035b78, 'ec79188dfdadb842e280e57375e00a60'),
    'bt': basictone(Lib(f'{x9}/libBasicTonePhotoX9.so'), '6c31bad6a46f0625a3d422c167f79b51ae4c2167',
                    '_ZN13BasicTone_OGL7loadLutE7CamMode', 0xeb0, 0xea8, [0xd48, 0xd50, 0xd58], 0xed8,
                    ['_ZN13BasicTone_OGL11loadContextE15ImageFormatTypeS0_PvS1_']),
}
X10 = {
    'algo': algo(Lib(f'{x10}/odm/lib64/libAlgoInterface.so'), 0x50aa88, 0xfeb5dc, '565b444890b1e851c31694a8575b739f'),
    'bt': basictone(Lib(f'{x10}/odm/lib64/libBasicTonePhoto.so'), 'a5063513a636e77c73ed2f46ca4edfaa35d1ccd2',
                    '_ZN13BasicTone_OGL7loadLutE7CamModePKcb', 0x10b8, 0x10b0, [0xf50, 0xf58, 0xf60], 0x10e8,
                    ['_ZN13BasicTone_OGL11loadContextE15ImageFormatTypeS0_PvS1_',
                     '_ZN13BasicTone_OGL15loadContext_CPUE15ImageFormatTypeS0_PvS1_PPfPiS4_'], setting_dir=0xa08),
    'hdrt': eps_pair(Lib(f'{x10}/odm/lib64/libOPAlgoCamHDRTransformCamera.so'), 'e3ee216ee513199f6f825e84e256e2c77a53b16a',
                     '_ZN18TmcDownTransModule29mergedGdfUpsampleAndCalOutput', 0x2e7e8c, 0x2e7e98, 0x2e7d80),
    'combine': plain(Lib(f'{x10}/product/lib64/libCombineLut.so'), 'bc136dcae4ee4f7b975e775241f6b6916bad270f',
                     '_Z22MergeLutTet_resize2rgbPfS_S_iiii'),
}


def emit(name, d, has_x10_extra):
    a, b = d['algo'], d['bt']
    L = [f'// Generated by tools/x10pm/native_offsets.py from the {name.upper()} libraries; do not edit.',
         '// Every offset was checked against the library bytes (capstone); the words are what the runtime guard',
         '// (hook_guard.cpp) re-reads before a hook or a field access is enabled.', '#pragma once',
         '#include "hook_guard.h"', '', f'namespace offsets::{name} {{', '']
    L.append(f'constexpr char kAlgoBuildId[] = "{a["build_id"]}";')
    L.append(f'constexpr uint32_t kGetSettingInt = {a["get_setting_int"]:#x};')
    L.append(f'constexpr uint32_t kLmtCallSite = {a["lmt_call_site"]:#x};  // bl getSettingInt in getLmtParamsV1 ({a["lmt_v1"]:#x})')
    checks = [(a['get_setting_int'] + 4 * i, w, f'getSettingInt +{4*i}') for i, w in enumerate(a['get_setting_int_words'])]
    checks.append((a['lmt_call_site'], a['lmt_call_word'], 'bl getSettingInt'))
    L.append('constexpr hookguard::Check kAlgoChecks[] = {')
    L += [f'    {{{o:#x}, {w:#010x}}},  // {c}' for o, w, c in checks]
    L.append('};')
    L.append('')
    L.append(f'constexpr char kBasicToneBuildId[] = "{b["build_id"]}";')
    L.append('constexpr hookguard::Check kBasicToneChecks[] = {')
    for what, disp, at, w, text in b['anchors']:
        L.append(f'    {{{at:#x}, {w:#010x}}},  // +{disp:#x} {what}: {text}')
    L.append('};')
    if has_x10_extra:
        h, c = d['hdrt'], d['combine']
        L += ['', f'constexpr char kHdrtBuildId[] = "{h["build_id"]}";',
              f'constexpr uint32_t kEpsFunction = {h["fn"]:#x};',
              f'constexpr uint32_t kEpsMov = {h["mov"]:#x};', f'constexpr uint32_t kEpsMovk = {h["movk"]:#x};',
              'constexpr hookguard::Check kHdrtChecks[] = {',
              f'    {{{h["mov"]:#x}, {h["mov_word"]:#010x}}},  // mov  wN, #0xbf95 (stock eps 1e-7)',
              f'    {{{h["movk"]:#x}, {h["movk_word"]:#010x}}},  // movk wN, #0x33d6, lsl #16', '};',
              '', f'constexpr char kCombineLutBuildId[] = "{c["build_id"]}";',
              'constexpr hookguard::Check kCombineLutChecks[] = {']
        L += [f'    {{{c["sym"] + 4*i:#x}, {w:#010x}}},  // MergeLutTet_resize2rgb +{4*i}' for i, w in enumerate(c['words'])]
        L.append('};')
    L += ['', f'}}  // namespace offsets::{name}', '']
    return '\n'.join(L)


open(os.path.join(args.out, 'offsets_x9u.h'), 'w').write(emit('x9u', X9U, False))
open(os.path.join(args.out, 'offsets_x10pm.h'), 'w').write(emit('x10pm', X10, True))
for name, d in (('X9U', X9U), ('X10PM', X10)):
    print(name, 'algo', d['algo']['build_id'], hex(d['algo']['get_setting_int']), hex(d['algo']['lmt_call_site']))
    for what, disp, at, w, text in d['bt']['anchors']:
        print(f'  bt +{disp:#x} {what}: {at:#x} {w:#010x} {text}')
print('X10PM hdrt eps', hex(X10['hdrt']['mov']), hex(X10['hdrt']['movk']))
print('OK: offsets_x9u.h / offsets_x10pm.h written to', args.out)
