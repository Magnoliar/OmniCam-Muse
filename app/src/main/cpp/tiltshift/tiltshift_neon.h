#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace tiltshift {

// Weighted linear-light pixel representation: RGB premultiplied by specular energy weight W,
// so downsampling and aperture disc gathering conserve point-light bokeh energy without washout.
struct alignas(16) WeightedPixel {
    float rw;
    float gw;
    float bw;
    float w;
};

struct ColorLuts {
    float srgbToLinear[256];
    static constexpr int kOetfSize = 4096;
    uint8_t linearToSrgb[kOetfSize];

    ColorLuts() {
        for (int i = 0; i < 256; ++i) {
            float u = static_cast<float>(i) / 255.0f;
            srgbToLinear[i] = (u <= 0.04045f) ? (u / 12.92f) : std::pow((u + 0.055f) / 1.055f, 2.4f);
        }
        for (int i = 0; i < kOetfSize; ++i) {
            float u = static_cast<float>(i) / static_cast<float>(kOetfSize - 1);
            float s = (u <= 0.0031308f) ? (12.92f * u) : (1.055f * std::pow(u, 1.0f / 2.4f) - 0.055f);
            int q = static_cast<int>(std::lround(std::clamp(s, 0.0f, 1.0f) * 255.0f));
            linearToSrgb[i] = static_cast<uint8_t>(std::clamp(q, 0, 255));
        }
    }

    inline uint8_t encodeSrgb(float lin) const {
        float c = std::clamp(lin, 0.0f, 1.0f);
        int idx = static_cast<int>(c * static_cast<float>(kOetfSize - 1) + 0.5f);
        return linearToSrgb[std::clamp(idx, 0, kOetfSize - 1)];
    }
};

inline const ColorLuts &colorLuts() {
    static const ColorLuts luts;
    return luts;
}

inline void accumWeightedPixel(WeightedPixel &acc, const WeightedPixel &src, float weight) {
#if defined(__aarch64__)
    float32x4_t a = vld1q_f32(&acc.rw);
    float32x4_t s = vld1q_f32(&src.rw);
    a = vmlaq_n_f32(a, s, weight);
    vst1q_f32(&acc.rw, a);
#else
    acc.rw += src.rw * weight;
    acc.gw += src.gw * weight;
    acc.bw += src.bw * weight;
    acc.w += src.w * weight;
#endif
}

inline WeightedPixel average2x2Weighted(const WeightedPixel &p00, const WeightedPixel &p10,
                                        const WeightedPixel &p01, const WeightedPixel &p11) {
#if defined(__aarch64__)
    float32x4_t sum = vaddq_f32(vaddq_f32(vld1q_f32(&p00.rw), vld1q_f32(&p10.rw)),
                                vaddq_f32(vld1q_f32(&p01.rw), vld1q_f32(&p11.rw)));
    sum = vmulq_n_f32(sum, 0.25f);
    WeightedPixel out;
    vst1q_f32(&out.rw, sum);
    return out;
#else
    return {
        0.25f * (p00.rw + p10.rw + p01.rw + p11.rw),
        0.25f * (p00.gw + p10.gw + p01.gw + p11.gw),
        0.25f * (p00.bw + p10.bw + p01.bw + p11.bw),
        0.25f * (p00.w + p10.w + p01.w + p11.w),
    };
#endif
}

inline void nv21ToSrgbU8(uint8_t y, uint8_t v, uint8_t u, uint8_t &rOut, uint8_t &gOut, uint8_t &bOut) {
    // Full-range BT.601 YUV <-> sRGB (standard Android NV21 camera still capture)
    int yf = static_cast<int>(y);
    int cb = static_cast<int>(u) - 128;
    int cr = static_cast<int>(v) - 128;
    int r = yf + ((1436 * cr + 512) >> 10);
    int g = yf - ((352 * cb + 731 * cr + 512) >> 10);
    int b = yf + ((1815 * cb + 512) >> 10);
    rOut = static_cast<uint8_t>(std::clamp(r, 0, 255));
    gOut = static_cast<uint8_t>(std::clamp(g, 0, 255));
    bOut = static_cast<uint8_t>(std::clamp(b, 0, 255));
}

inline void srgbU8ToNv21(uint8_t r, uint8_t g, uint8_t b, uint8_t &yOut, uint8_t &uOut, uint8_t &vOut) {
    int rf = static_cast<int>(r);
    int gf = static_cast<int>(g);
    int bf = static_cast<int>(b);
    int y = (306 * rf + 601 * gf + 117 * bf + 512) >> 10;
    int u = ((-173 * rf - 339 * gf + 512 * bf + 512) >> 10) + 128;
    int v = ((512 * rf - 429 * gf - 83 * bf + 512) >> 10) + 128;
    yOut = static_cast<uint8_t>(std::clamp(y, 0, 255));
    uOut = static_cast<uint8_t>(std::clamp(u, 0, 255));
    vOut = static_cast<uint8_t>(std::clamp(v, 0, 255));
}

}  // namespace tiltshift
