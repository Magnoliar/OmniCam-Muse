"""Write app/src/main/cpp/ccm_dump_source_x10pm.h: the X10PM ProProc prefix (through WB and CCM) for ccm_dump.

The program is the stock X10PM base.cl and proproc.cl, taken verbatim from libOPAlgoCamHybridRaw.so, plus
capture_linear3f_rgb: the stock proproc3F_rgb_p010_u16_c1_buf (41 arguments, the only ProProc kernel on the
X10PM) with the same arguments, except that dst (argument 36) is a float RGB tile written after the CCM,
before the gamma table. ccm_dump.cpp hands it the stock call's arguments with its own buffer at 36.

Usage: gen_ccm_source.py [path/to/X10PM/libOPAlgoCamHybridRaw.so]
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "app/src/main/cpp/ccm_dump_source_x10pm.h"
LIB = Path(sys.argv[1] if len(sys.argv) > 1 else "/workspace/work/dump/x/odm/lib64/libOPAlgoCamHybridRaw.so")

CAPTURE = r"""
// ---- muse: ccm_dump capture kernel (not stock) ----
// proproc3F_rgb_p010_pixel_u16 up to the CCM: same resampling, detail noise, AWB, clamps and CCM.
inline float3 capture_linear3f_pixel(__global half* src, int x, int y, int3 srcSize,
    uchar addNoiseEnable, __global half* noiseMap, int noiseStride, int noiseOriginX, int noiseOriginY,
    int noiseW, int noiseH, float baseWeight, int useCvMask,
    float lrgbDarkThresh, float lrgbBrightThresh, float lrgbDarkWeight, float lrgbBrightWeight,
    float lrgbDarkSpeed, float lrgbBrightSpeed,
    float3 awbGain, float awbMaxValue, float ispGain,
    float3 ccmVec0, float3 ccmVec1, float3 ccmVec2,
    float maxValue, int2 dstSize, float outScaleW, float outScaleH, int offsetX, int offsetY)
{
    float2 dstCoordnorm = ((float2)(x, y) + 0.5f) / (float2)(dstSize.s0, dstSize.s1);
    float2 srcCoordnorm = dstCoordnorm * (float2)(outScaleW, outScaleH);
    float2 srcCoord = srcCoordnorm * (float2)(srcSize.s0, srcSize.s1) + (float2)(offsetX, offsetY);
    float3 srcVec = common_func_resize_bilinear_f16_c3_buf(src, srcCoord.x, srcCoord.y, srcSize.s0, srcSize.s1, srcSize.s2);

    float invMaxValue = 1.f / maxValue;
    srcVec = srcVec * invMaxValue;
    srcVec = clamp(srcVec, 0.f, 1.f);

    if (addNoiseEnable == 1) {
        srcVec = proproc_addnoise_func(srcVec, x, y, noiseMap, noiseStride, noiseOriginX, noiseOriginY,
            noiseW, noiseH, baseWeight, useCvMask, lrgbDarkThresh, lrgbBrightThresh,
            lrgbDarkWeight, lrgbBrightWeight, lrgbDarkSpeed, lrgbBrightSpeed);
    }
    srcVec = srcVec * maxValue * ispGain;
    srcVec = clamp(srcVec * awbGain, 0.f, awbMaxValue);
    srcVec = clamp(srcVec * invMaxValue, 0.f, 1.f);

    float ccmR = clamp(dot(srcVec, ccmVec0), 0.f, 1.f);
    float ccmG = clamp(dot(srcVec, ccmVec1), 0.f, 1.f);
    float ccmB = clamp(dot(srcVec, ccmVec2), 0.f, 1.f);
    return (float3)(ccmR, ccmG, ccmB);
}

// Arguments as proproc3F_rgb_p010_u16_c1_buf; dst = float RGB rows of this submission.
__kernel void capture_linear3f_rgb(__global half* src, int srcW, int srcH, int srcStride, __global float* pars,
    __local float* cache, uchar addNoiseEnable, __global half* noiseMap, int noiseStride, int noiseW, int noiseH,
    int noiseOriginX, int noiseOriginY, float baseWeight, int useCvMask,
    float lrgbDarkThresh, float lrgbBrightThresh, float lrgbDarkWeight, float lrgbBrightWeight,
    float lrgbDarkSpeed, float lrgbBrightSpeed,
    float redGain, float blueGain, float awbMaxValue, float ispGain, int luxIndex, __global float* ccmTable,
    __global ushort* gammaTable, float gammaMaxScale, float maxValue, int dstStride, int dstScanLine,
    float outScaleW, float outScaleH, int offsetX, int offsetY, __global float* dst, int dstOffsetY, int dstHeight,
    float whiteLevel, int lsb2msb)
{
    int srcX = get_global_id(0);
    int srcY = get_global_id(1) + dstOffsetY;
    int dstW = get_global_size(0);
    int3 srcSize = (int3)(srcW, srcH, srcStride);
    int2 dstSize = (int2)(dstW, dstHeight);
    float3 awbGain = (float3)(redGain, 1.f, blueGain);
    float3 rgb = capture_linear3f_pixel(src, srcX, srcY, srcSize,
        addNoiseEnable, noiseMap, noiseStride, noiseOriginX, noiseOriginY, noiseW, noiseH,
        baseWeight, useCvMask, lrgbDarkThresh, lrgbBrightThresh, lrgbDarkWeight, lrgbBrightWeight,
        lrgbDarkSpeed, lrgbBrightSpeed, awbGain, awbMaxValue, ispGain,
        vload3(0, ccmTable), vload3(1, ccmTable), vload3(2, ccmTable),
        maxValue, dstSize, outScaleW, outScaleH, offsetX, offsetY);
    vstore3(rgb, ((int)get_global_id(1) - (int)get_global_offset(1)) * dstW + srcX, dst);
}
"""


def cstring(data: bytes, marker: bytes) -> str:
    i = data.find(marker)
    if i < 0:
        sys.exit(f"{marker!r} not in {LIB}")
    start = data.rfind(b"\0", 0, i) + 1
    end = data.find(b"\0", i)
    return data[start:end].decode()


def params(src, name):
    m = re.search(r"__kernel void " + name + r"\(([^)]*)\)", src)
    return len(m.group(1).split(",")) if m else -1


def main():
    data = LIB.read_bytes()
    base = cstring(data, b"File: - base.cl")
    proproc = cstring(data, b"__kernel void proproc3F_rgb_p010_u16_c1_buf(")
    assert params(proproc, "proproc3F_rgb_p010_u16_c1_buf") == 41
    src = "#define CL_KHR_FP16_ENABLE 1\n" + base + "\n" + proproc + "\n" + CAPTURE
    assert params(src, "capture_linear3f_rgb") == 41
    assert ")muse_cl\"" not in src
    header = (
        "// Stock X10PM (PMX110) ProProc prefix through WB and CCM: base.cl + proproc.cl from libOPAlgoCamHybridRaw.so\n"
        "// and the capture kernel. Generated by tools/nat2/gen_ccm_source.py.\n"
        "#pragma once\n"
        'static constexpr char kCcmDumpSourceX10pm[] = R"muse_cl(\n' + src + '\n)muse_cl";\n'
    )
    OUT.write_text(header, encoding="utf-8", newline="\n")
    print(OUT, len(src), "chars")


if __name__ == "__main__":
    main()
