// Absolute targets are defined in algo_tail.ld (link: ld.lld -T algo_tail.ld).
// X10PM (PMX110, ColorOS 17.0.1.204 CN01) libAlgoInterface.so grain-gate trampolines.
// Stock lib: md5 bf6e4895134819d1513ca28ce9dad15d, build-id 565b444890b1e851c31694a8575b739f.
//
// Linked at the code cave right after .plt (0x1657a30 .. 0x1658000, zero padding before the
// RW segment); tools/x10pm/patch_algointerface.py links it with -Ttext=0x1657a40 and grows the
// RX PT_LOAD to cover it.
//
// Same semantics as tools/patch_grain_gate.py on X9U (tail 0x2902ea0 / 0x2902ec4):
//   * a negative filter_grain_amount is the app's marker (MasterGrainToggle) for "add grain to a
//     filter that has no stock grain"; stock captures never send one, so they run stock code.
//   * grain_join: at the join after every grain block of setMesheFilterParam, a negative amount is
//     made positive and the blackandwhite_HC_/positive grain block is entered, which reads every
//     grain parameter from the metadata. On the second pass the amount is positive -> stock path.
//   * skip_check: doFilterProcessV2 skips the filter node when the filter type is empty and
//     blacksoft/star light are off; read filter_grain_amount there the way the function reads
//     retro_filter_intensity and process the node (without LUT) when it is negative.

// ---- android::setMesheFilterParam (0xa4dc20) ----
// JOIN_NEXT     0xa5142c   // instruction after the join 0xa51428 (ldrb w9, [x23])
// GRAIN_BLOCK   0xa50c10   // blackandwhite_HC_/positive grain block, after its name check
                               // block needs: x22 = SMsEffectParam* (set from x3 in the prologue,
                               // never rewritten), w25 = 0x8110 (AlgoProcessData settings offset),
                               // x21 = AlgoProcessData*; amount at [sp, #0x70] (X9U: #0x60)
// ---- android::doFilterProcessV2 (0xa53c20) ----
// SKIP_NEXT     0xa540dc   // skip path (instruction after `cbnz x8`)
// PROCESS       0xa54200   // process path
// GET_FLOAT     0x515628   // metadata float getter: x0 settings, x1 std::string*, s0 default
// KEY_GRAIN     0x1dcdb9   // "filter_grain_amount" in .rodata (19 chars + NUL)

    .text
    .p2align 2
    .globl grain_join
grain_join:                         // patched in at 0xa51428 (orig 0x394002e9 ldrb w9, [x23])
    ldr     s0, [sp, #0x70]         // filter_grain_amount
    fcmp    s0, #0.0
    b.mi    1f
    ldrb    w9, [x23]               // original instruction
    b       JOIN_NEXT
1:  fneg    s0, s0
    str     s0, [sp, #0x70]
    mov     w25, #0x8110            // set by the block's name check on the stock path
    b       GRAIN_BLOCK

    .globl skip_check
skip_check:                         // patched in at 0xa540d4 (orig 0x3500096b cbnz w11, PROCESS)
    cbnz    w11, 2f                 // blacksoft | star light set
    cbnz    x8, 2f                  // filter type not empty
    adrp    x9, KEY_GRAIN
    add     x9, x9, :lo12:KEY_GRAIN
    ldr     x0, [x24, #0x110]       // settings (x24 = AlgoProcessData + 0x8000)
    ldr     q0, [x9]                // chars 0..15
    ldr     w10, [x9, #0x10]        // chars 16..18 + NUL
    mov     w8, #0x26               // libc++ short string, size 19
    add     x1, sp, #0x308          // the function's temp std::string slot
    strb    w8, [sp, #0x308]
    stur    q0, [x1, #1]
    stur    w10, [x1, #0x11]
    movi    d0, #0                  // default 0.0
    bl      GET_FLOAT
    fcmp    s0, #0.0
    b.mi    2f
    b       SKIP_NEXT
2:  b       PROCESS
