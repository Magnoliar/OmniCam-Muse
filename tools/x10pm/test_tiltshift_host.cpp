#include "tiltshift_params.h"
#include "tiltshift_neon.h"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>

using namespace tiltshift;

namespace {

void makeSyntheticScene(int w, int h, int stride, std::vector<uint8_t> &yBuf, std::vector<uint8_t> &uvBuf) {
    yBuf.assign(static_cast<size_t>(h) * stride, 0xA5);
    uvBuf.assign(static_cast<size_t>(h / 2) * stride, 0x5A);

    // Paint RGB scene into NV21:
    // - Checkerboard + fine bars across the whole frame (shows sharp focus band vs creamy OOF blur)
    // - Bright circular point lights in upper/lower OOF zones (shows circular aperture bokeh + highlight bloom + bright rim)
    std::vector<uint8_t> rImg(static_cast<size_t>(w) * h);
    std::vector<uint8_t> gImg(static_cast<size_t>(w) * h);
    std::vector<uint8_t> bImg(static_cast<size_t>(w) * h);

    struct Light { float x, y, rad, r, g, b; };
    const Light lights[] = {
        {110.f,  70.f, 2.6f, 255.f, 235.f, 180.f},
        {240.f,  55.f, 2.2f, 180.f, 240.f, 255.f},
        {390.f,  75.f, 2.8f, 255.f, 195.f, 140.f},
        {530.f,  60.f, 2.4f, 255.f, 250.f, 220.f},
        {140.f, 415.f, 2.6f, 255.f, 220.f, 160.f},
        {320.f, 430.f, 2.8f, 200.f, 235.f, 255.f},
        {500.f, 410.f, 2.4f, 255.f, 180.f, 210.f},
    };

    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            int idx = y * w + x;
            float baseR = 24.f + 16.f * (static_cast<float>(x) / w);
            float baseG = 28.f + 18.f * (static_cast<float>(y) / h);
            float baseB = 42.f;

            // Fine resolution grid + bars (period 12 px)
            if ((x % 12) < 2 || (y % 12) < 2) {
                baseR += 85.f;
                baseG += 85.f;
                baseB += 85.f;
            }
            // High-frequency detail target in the middle band (focus check)
            if (x > 260 && x < 380 && y > 205 && y < 275) {
                int stripe = ((x + y) / 3) & 1;
                baseR = baseG = baseB = stripe ? 210.f : 40.f;
            }

            for (const auto &L : lights) {
                float dx = static_cast<float>(x) - L.x;
                float dy = static_cast<float>(y) - L.y;
                if (dx * dx + dy * dy <= L.rad * L.rad) {
                    baseR = L.r;
                    baseG = L.g;
                    baseB = L.b;
                }
            }

            rImg[idx] = static_cast<uint8_t>(std::clamp(static_cast<int>(baseR), 0, 255));
            gImg[idx] = static_cast<uint8_t>(std::clamp(static_cast<int>(baseG), 0, 255));
            bImg[idx] = static_cast<uint8_t>(std::clamp(static_cast<int>(baseB), 0, 255));
        }
    }

    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            int idx = y * w + x;
            uint8_t yv, uv, vv;
            srgbU8ToNv21(rImg[idx], gImg[idx], bImg[idx], yv, uv, vv);
            yBuf[static_cast<size_t>(y) * stride + x] = yv;
            if ((y & 1) == 0 && (x & 1) == 0) {
                size_t uvOff = static_cast<size_t>(y / 2) * stride + x;
                uvBuf[uvOff] = vv;
                uvBuf[uvOff + 1] = uv;
            }
        }
    }
}

void nv21ToRgb(const uint8_t *yBuf, const uint8_t *uvBuf, int w, int h, int stride, std::vector<uint8_t> &rgb) {
    rgb.resize(static_cast<size_t>(w) * h * 3);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            uint8_t yv = yBuf[static_cast<size_t>(y) * stride + x];
            size_t uvOff = static_cast<size_t>(y / 2) * stride + (x & ~1);
            uint8_t r8, g8, b8;
            nv21ToSrgbU8(yv, uvBuf[uvOff], uvBuf[uvOff + 1], r8, g8, b8);
            size_t out = (static_cast<size_t>(y) * w + x) * 3;
            rgb[out] = r8;
            rgb[out + 1] = g8;
            rgb[out + 2] = b8;
        }
    }
}

void writePpm(const char *path, int w, int h, const std::vector<uint8_t> &rgb) {
    FILE *f = std::fopen(path, "wb");
    if (!f) return;
    std::fprintf(f, "P6\n%d %d\n255\n", w, h);
    std::fwrite(rgb.data(), 1, rgb.size(), f);
    std::fclose(f);
}

}  // namespace

int main(int argc, char **argv) {
    const int W = 640;
    const int H = 480;
    const int STRIDE = 704;  // Non-equal stride with 0xA5/0x5A sentinel padding

    std::vector<uint8_t> srcY, srcUv;
    makeSyntheticScene(W, H, STRIDE, srcY, srcUv);

    std::vector<uint8_t> srcRgb;
    nv21ToRgb(srcY.data(), srcUv.data(), W, H, STRIDE, srcRgb);

    // 1. Linear strip tilt-shift (type=1, horizontal band around center, blur=100)
    std::vector<uint8_t> linY = srcY;
    std::vector<uint8_t> linUv = srcUv;
    TiltShiftParamsStruct linP{640, 480, 1, 320, 240, 48, 96, 0, 100};
    TiltShiftBokehParam linParam{linY.data(), linUv.data(), W, H, STRIDE, 0, linY.data(), linUv.data(), &linP};
    TiltShiftTuning optTuning;  // bokehBoost=1.35, rimStrength=0.35, blurScale=1.0
    int rc1 = processTiltShiftBokeh(&linParam, optTuning);
    assert(rc1 == 0);

    // Verify zero OOB writes in stride sentinel columns [W..STRIDE)
    for (int y = 0; y < H; ++y) {
        for (int x = W; x < STRIDE; ++x) {
            if (linY[static_cast<size_t>(y) * STRIDE + x] != 0xA5) {
                std::fprintf(stderr, "FAIL: Y stride overwrite at (%d, %d)\n", x, y);
                return 1;
            }
        }
    }
    for (int y = 0; y < H / 2; ++y) {
        for (int x = W; x < STRIDE; ++x) {
            if (linUv[static_cast<size_t>(y) * STRIDE + x] != 0x5A) {
                std::fprintf(stderr, "FAIL: UV stride overwrite at (%d, %d)\n", x, y);
                return 1;
            }
        }
    }

    // Verify focus band zero-loss passthrough (y in [210..270] -> inside clearDistance 48 around y=240)
    int focusDiffs = 0;
    for (int y = 210; y <= 270; ++y) {
        for (int x = 0; x < W; ++x) {
            size_t idx = static_cast<size_t>(y) * STRIDE + x;
            if (linY[idx] != srcY[idx]) ++focusDiffs;
        }
    }
    for (int hy = 105; hy <= 135; ++hy) {
        for (int x = 0; x < W; ++x) {
            size_t idx = static_cast<size_t>(hy) * STRIDE + x;
            if (linUv[idx] != srcUv[idx]) ++focusDiffs;
        }
    }
    if (focusDiffs != 0) {
        std::fprintf(stderr, "FAIL: in-focus region altered (%d bytes)\n", focusDiffs);
        return 1;
    }

    // 2. Compare highlight bokeh disc brightness vs non-boosted uniform blur (bokehBoost=0, rim=0) around point light (320, 430)
    std::vector<uint8_t> flatY = srcY;
    std::vector<uint8_t> flatUv = srcUv;
    TiltShiftBokehParam flatParam{flatY.data(), flatUv.data(), W, H, STRIDE, 0, flatY.data(), flatUv.data(), &linP};
    TiltShiftTuning flatTuning{0.0f, 0.0f, 1.0f, 0.42f, 1.8f};
    int rcFlat = processTiltShiftBokeh(&flatParam, flatTuning);
    assert(rcFlat == 0);

    // Measure peak/mean luminance inside the bokeh disc at (320, 430), radius 10px
    double optEnergy = 0.0, flatEnergy = 0.0;
    int discSamples = 0;
    // Measure disc circularity (max vs min radius around (320, 430) where Y > baseline + 10)
    double sumW = 0.0;
    double cxSum = 0.0, cySum = 0.0;
    for (int y = 410; y <= 450; ++y) {
        for (int x = 300; x <= 340; ++x) {
            int dx = x - 320, dy = y - 430;
            double d = std::sqrt(static_cast<double>(dx * dx + dy * dy));
            size_t idx = static_cast<size_t>(y) * STRIDE + x;
            if (d <= 12.0) {
                optEnergy += linY[idx];
                flatEnergy += flatY[idx];
                ++discSamples;
            }
            double excess = std::max(0.0, static_cast<double>(linY[idx]) - 45.0);
            sumW += excess;
            cxSum += x * excess;
            cySum += y * excess;
        }
    }
    double optMean = optEnergy / discSamples;
    double flatMean = flatEnergy / discSamples;
    double cX = cxSum / std::max(sumW, 1.0);
    double cY = cySum / std::max(sumW, 1.0);
    double mxx = 0.0, myy = 0.0, mxy = 0.0;
    for (int y = 410; y <= 450; ++y) {
        for (int x = 300; x <= 340; ++x) {
            size_t idx = static_cast<size_t>(y) * STRIDE + x;
            double excess = std::max(0.0, static_cast<double>(linY[idx]) - 45.0);
            double dx = x - cX, dy = y - cY;
            mxx += dx * dx * excess;
            myy += dy * dy * excess;
            mxy += dx * dy * excess;
        }
    }
    double trace = mxx + myy;
    double det = mxx * myy - mxy * mxy;
    double discr = std::sqrt(std::max(0.0, trace * trace * 0.25 - det));
    double lam1 = trace * 0.5 + discr;
    double lam2 = std::max(1e-6, trace * 0.5 - discr);
    double circularity = std::sqrt(lam2 / lam1);

    // 3. Tilted linear strip (angle=25 deg) & Circular mode (type=0)
    std::vector<uint8_t> rotY = srcY, rotUv = srcUv;
    TiltShiftParamsStruct rotP{640, 480, 1, 320, 240, 48, 96, 25, 100};
    TiltShiftBokehParam rotParam{rotY.data(), rotUv.data(), W, H, STRIDE, 0, rotY.data(), rotUv.data(), &rotP};
    assert(processTiltShiftBokeh(&rotParam, optTuning) == 0);

    std::vector<uint8_t> circY = srcY, circUv = srcUv;
    TiltShiftParamsStruct circP{640, 480, 0, 320, 240, 72, 110, 0, 100};
    TiltShiftBokehParam circParam{circY.data(), circUv.data(), W, H, STRIDE, 0, circY.data(), circUv.data(), &circP};
    assert(processTiltShiftBokeh(&circParam, optTuning) == 0);

    std::printf("QA PASS: focusDiffs=0 strideGuard=OK optDiscMean=%.2f flatDiscMean=%.2f boostRatio=%.2fx circularity=%.4f\n",
                optMean, flatMean, optMean / std::max(flatMean, 1.0), circularity);

    if (circularity < 0.90) {
        std::fprintf(stderr, "FAIL: bokeh circularity %.4f < 0.90\n", circularity);
        return 1;
    }
    if (optMean < flatMean * 1.45) {
        std::fprintf(stderr, "FAIL: highlight boost ratio %.2fx too low\n", optMean / std::max(flatMean, 1.0));
        return 1;
    }

    if (argc >= 2) {
        std::vector<uint8_t> linRgb, rotRgb, circRgb;
        nv21ToRgb(linY.data(), linUv.data(), W, H, STRIDE, linRgb);
        nv21ToRgb(rotY.data(), rotUv.data(), W, H, STRIDE, rotRgb);
        nv21ToRgb(circY.data(), circUv.data(), W, H, STRIDE, circRgb);

        // 2x2 montage: [Input | Linear 0 deg] / [Tilted 25 deg | Circular]
        int MW = W * 2, MH = H * 2;
        std::vector<uint8_t> grid(static_cast<size_t>(MW) * MH * 3, 0);
        auto blit = [&](const std::vector<uint8_t> &src, int ox, int oy) {
            for (int y = 0; y < H; ++y) {
                std::memcpy(&grid[(static_cast<size_t>(oy + y) * MW + ox) * 3],
                            &src[static_cast<size_t>(y) * W * 3], static_cast<size_t>(W) * 3);
            }
        };
        blit(srcRgb, 0, 0);
        blit(linRgb, W, 0);
        blit(rotRgb, 0, H);
        blit(circRgb, W, H);
        writePpm(argv[1], MW, MH, grid);
    }
    return 0;
}
