#include "tiltshift_params.h"
#include "tiltshift_neon.h"

#include <algorithm>
#include <cmath>
#include <condition_variable>
#include <cstring>
#include <functional>
#include <initializer_list>
#include <mutex>
#include <thread>
#include <vector>

namespace tiltshift {
namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kGoldenAngle = 2.39996322972865332f;  // pi * (3 - sqrt(5))

struct TapSample {
    float dx;      // Normalized disc offset in [-1, 1]
    float dy;
    float weight;  // Ring-weighted kernel weight (before bright-rim modulation)
    float radius;  // Radial distance r in [0, 1]
};

struct DiscKernelSet {
    std::vector<TapSample> tier0;  // 19 taps (1 + 6 + 12)
    std::vector<TapSample> tier1;  // 37 taps (1 + 6 + 12 + 18)
    std::vector<TapSample> tier2;  // 55 taps (1 + 6 + 12 + 16 + 20)
    std::vector<TapSample> tier3;  // 73 taps (1 + 6 + 12 + 16 + 18 + 20)

    DiscKernelSet() {
        buildRings(tier0, {1, 6, 12});
        buildRings(tier1, {1, 6, 12, 18});
        buildRings(tier2, {1, 6, 12, 16, 20});
        buildRings(tier3, {1, 6, 12, 16, 18, 20});
    }

    static void buildRings(std::vector<TapSample> &out, std::initializer_list<int> counts) {
        out.clear();
        int rings = static_cast<int>(counts.size());
        int ringIdx = 0;
        for (int n : counts) {
            if (n == 1) {
                out.push_back({0.0f, 0.0f, 1.0f, 0.0f});
                ++ringIdx;
                continue;
            }
            float r = static_cast<float>(ringIdx) / static_cast<float>(rings - 1);
            // Area-proportional ring weight ensures uniform disc brightness without center hot-spotting.
            float phase = (ringIdx & 1) ? (kPi / static_cast<float>(n)) : 0.0f;
            float ringArea = (ringIdx == rings - 1) ? 1.15f : 1.0f;
            for (int k = 0; k < n; ++k) {
                float theta = phase + (2.0f * kPi * static_cast<float>(k)) / static_cast<float>(n);
                out.push_back({r * std::cos(theta), r * std::sin(theta), ringArea, r});
            }
            ++ringIdx;
        }
    }
};

const DiscKernelSet &discKernels() {
    static const DiscKernelSet k;
    return k;
}

class ThreadPool {
public:
    explicit ThreadPool(int maxThreads) {
        unsigned hw = std::thread::hardware_concurrency();
        int n = static_cast<int>(hw == 0 ? 4 : hw);
        n = std::clamp(n, 2, maxThreads);
        workers_.reserve(n - 1);
        for (int i = 0; i < n - 1; ++i) {
            workers_.emplace_back([this] { workerLoop(); });
        }
        workerCount_ = n;
    }

    ~ThreadPool() {
        {
            std::lock_guard<std::mutex> lk(mu_);
            stop_ = true;
        }
        cvStart_.notify_all();
        for (auto &t : workers_) {
            if (t.joinable()) t.join();
        }
    }

    template <typename Fn>
    void parallelRows(int height, Fn &&fn) {
        if (height <= 64 || workerCount_ <= 1) {
            fn(0, height);
            return;
        }
        // Only one tilt-shift capture runs at a time on a serialized pool lock.
        std::lock_guard<std::mutex> runLock(runMu_);
        int tasks = workerCount_;
        {
            std::lock_guard<std::mutex> lk(mu_);
            taskFn_ = [&](int tid) {
                int y0 = (height * tid) / tasks;
                int y1 = (height * (tid + 1)) / tasks;
                if (y0 < y1) fn(y0, y1);
            };
            totalTasks_ = tasks;
            active_ = tasks - 1;
            ++generation_;
        }
        cvStart_.notify_all();
        // Calling thread executes chunk 0 while worker threads execute 1..tasks-1.
        taskFn_(0);
        std::unique_lock<std::mutex> lk(mu_);
        cvDone_.wait(lk, [this] { return active_ == 0; });
    }

private:
    void workerLoop() {
        uint64_t seenGen = 0;
        while (true) {
            int myId = -1;
            std::function<void(int)> fn;
            {
                std::unique_lock<std::mutex> lk(mu_);
                cvStart_.wait(lk, [this, &seenGen] { return stop_ || generation_ != seenGen; });
                if (stop_) return;
                seenGen = generation_;
                if (active_ > 0) {
                    myId = totalTasks_ - active_;
                    --active_;
                    fn = taskFn_;
                }
            }
            if (myId > 0 && fn) {
                fn(myId);
                std::lock_guard<std::mutex> lk(mu_);
                if (active_ == 0) {
                    // Wait until all workers finish their current generation? Wait: active_ was decremented
                    // when claimed! Track remaining_ separately below instead.
                }
            }
        }
    }

    std::vector<std::thread> workers_;
    int workerCount_ = 1;
    std::mutex runMu_;
    std::mutex mu_;
    std::condition_variable cvStart_;
    std::condition_variable cvDone_;
    bool stop_ = false;
    uint64_t generation_ = 0;
    int totalTasks_ = 0;
    int active_ = 0;
    std::function<void(int)> taskFn_;
};

// Clean worker tracking with separate claimed vs remaining counters.
class SafePool {
public:
    explicit SafePool(int maxThreads) {
        unsigned hw = std::thread::hardware_concurrency();
        int n = static_cast<int>(hw == 0 ? 4 : hw);
        totalThreads_ = std::clamp(n, 2, maxThreads);
        for (int i = 1; i < totalThreads_; ++i) {
            workers_.emplace_back([this, i] { run(i); });
        }
    }

    ~SafePool() {
        {
            std::lock_guard<std::mutex> lk(mu_);
            stop_ = true;
        }
        cvStart_.notify_all();
        for (auto &w : workers_) {
            if (w.joinable()) w.join();
        }
    }

    template <typename Fn>
    void parallelRows(int height, Fn &&fn) {
        if (height <= 32 || totalThreads_ <= 1) {
            fn(0, height);
            return;
        }
        std::lock_guard<std::mutex> ser(serialMu_);
        {
            std::lock_guard<std::mutex> lk(mu_);
            curFn_ = [&](int tid) {
                int y0 = (height * tid) / totalThreads_;
                int y1 = (height * (tid + 1)) / totalThreads_;
                if (y0 < y1) fn(y0, y1);
            };
            remaining_ = totalThreads_ - 1;
            ++gen_;
        }
        cvStart_.notify_all();
        curFn_(0);
        {
            std::unique_lock<std::mutex> lk(mu_);
            cvDone_.wait(lk, [this] { return remaining_ == 0; });
        }
    }

private:
    void run(int tid) {
        uint64_t seen = 0;
        while (true) {
            std::function<void(int)> fn;
            {
                std::unique_lock<std::mutex> lk(mu_);
                cvStart_.wait(lk, [this, &seen] { return stop_ || gen_ != seen; });
                if (stop_) return;
                seen = gen_;
                fn = curFn_;
            }
            if (fn) fn(tid);
            {
                std::lock_guard<std::mutex> lk(mu_);
                if (--remaining_ == 0) cvDone_.notify_one();
            }
        }
    }

    int totalThreads_ = 1;
    std::vector<std::thread> workers_;
    std::mutex serialMu_;
    std::mutex mu_;
    std::condition_variable cvStart_;
    std::condition_variable cvDone_;
    bool stop_ = false;
    uint64_t gen_ = 0;
    int remaining_ = 0;
    std::function<void(int)> curFn_;
};

SafePool &pool() {
    static SafePool p(8);
    return p;
}

inline float quinticSmootherstep(float edge0, float edge1, float x) {
    if (edge1 <= edge0) return x >= edge1 ? 1.0f : 0.0f;
    float t = std::clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
    return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
}

inline float rimWeight(float r, float rimStrength) {
    // Soft bright-rim characteristic of spherical-aberration optical discs.
    if (rimStrength <= 0.001f || r <= 0.65f) return 1.0f;
    float t = quinticSmootherstep(0.65f, 1.0f, r);
    return 1.0f + rimStrength * t;
}

struct CocField {
    int mode = 1;            // 1 = linear strip, 0 = circular
    float cx = 0.0f;
    float cy = 0.0f;
    float nx = 0.0f;         // Unit normal perpendicular to focus strip
    float ny = 1.0f;
    float clearRadius = 0.0f;
    float transWidth = 100.0f;

    inline float eval(float x, float y) const {
        float d;
        if (mode == 0) {
            float dx = x - cx;
            float dy = y - cy;
            d = std::sqrt(dx * dx + dy * dy);
        } else {
            d = std::fabs((x - cx) * nx + (y - cy) * ny);
        }
        return quinticSmootherstep(clearRadius, clearRadius + transWidth, d);
    }
};

CocField buildCocField(int width, int height, const TiltShiftParamsStruct *p) {
    CocField f;
    float minDim = static_cast<float>(std::min(width, height));
    float maxDim = static_cast<float>(std::max(width, height));

    if (!p) {
        f.mode = 1;
        f.cx = width * 0.5f;
        f.cy = height * 0.5f;
        f.nx = 0.0f;
        f.ny = 1.0f;
        f.clearRadius = minDim * 0.14f;
        f.transWidth = minDim * 0.22f;
        return f;
    }

    int pLong = std::max(p->previewLong, 1);
    int pShort = std::max(p->previewShort, 1);
    if (pLong < pShort) std::swap(pLong, pShort);

    float sx, sy;
    if (width >= height) {
        sx = static_cast<float>(width) / static_cast<float>(pLong);
        sy = static_cast<float>(height) / static_cast<float>(pShort);
    } else {
        sx = static_cast<float>(width) / static_cast<float>(pShort);
        sy = static_cast<float>(height) / static_cast<float>(pLong);
    }

    float rawCx = static_cast<float>(p->centerX);
    float rawCy = static_cast<float>(p->centerY);
    if (rawCx <= 1.0f && rawCy <= 1.0f && (rawCx > 0.0f || rawCy > 0.0f) && pLong > 16) {
        // Guard against normalized 0..1 coordinates if ever passed by a future firmware.
        f.cx = std::clamp(rawCx * static_cast<float>(width), 0.0f, static_cast<float>(width));
        f.cy = std::clamp(rawCy * static_cast<float>(height), 0.0f, static_cast<float>(height));
    } else {
        f.cx = std::clamp(rawCx * sx, 0.0f, static_cast<float>(width));
        f.cy = std::clamp(rawCy * sy, 0.0f, static_cast<float>(height));
    }

    float scaleUniform = minDim / static_cast<float>(pShort);
    float rawClear = static_cast<float>(std::max(0, p->clearDistance)) * scaleUniform;
    float rawTrans = static_cast<float>(std::max(0, p->shortQuarter)) * scaleUniform;

    f.clearRadius = std::clamp(rawClear, minDim * 0.03f, maxDim * 0.45f);
    f.transWidth = std::max(rawTrans, minDim * 0.14f);
    f.mode = (p->type == 0) ? 0 : 1;

    float rad = static_cast<float>(p->angle) * (kPi / 180.0f);
    // Perpendicular normal to focus strip tilted by angle degrees.
    f.nx = -std::sin(rad);
    f.ny = std::cos(rad);
    return f;
}

struct PyramidLevel {
    int w = 0;
    int h = 0;
    std::vector<WeightedPixel> data;

    inline WeightedPixel sampleBilinear(float fx, float fy) const {
        if (w <= 0 || h <= 0) return {0.0f, 0.0f, 0.0f, 1e-6f};
        float x = std::clamp(fx, 0.0f, static_cast<float>(w - 1));
        float y = std::clamp(fy, 0.0f, static_cast<float>(h - 1));
        int x0 = static_cast<int>(x);
        int y0 = static_cast<int>(y);
        int x1 = std::min(x0 + 1, w - 1);
        int y1 = std::min(y0 + 1, h - 1);
        float tx = x - static_cast<float>(x0);
        float ty = y - static_cast<float>(y0);

        const WeightedPixel &p00 = data[static_cast<size_t>(y0) * w + x0];
        const WeightedPixel &p10 = data[static_cast<size_t>(y0) * w + x1];
        const WeightedPixel &p01 = data[static_cast<size_t>(y1) * w + x0];
        const WeightedPixel &p11 = data[static_cast<size_t>(y1) * w + x1];

        WeightedPixel out{0.0f, 0.0f, 0.0f, 0.0f};
        accumWeightedPixel(out, p00, (1.0f - tx) * (1.0f - ty));
        accumWeightedPixel(out, p10, tx * (1.0f - ty));
        accumWeightedPixel(out, p01, (1.0f - tx) * ty);
        accumWeightedPixel(out, p11, tx * ty);
        return out;
    }
};

inline float computeHighlightWeight(float rl, float gl, float bl, const TiltShiftTuning &tuning) {
    float lum = 0.2126f * rl + 0.7152f * gl + 0.0722f * bl;
    float maxCh = std::max(rl, std::max(gl, bl));
    float metric = std::max(lum, 0.62f * maxCh);
    if (metric <= tuning.highlightThresh || tuning.bokehBoost <= 0.001f) return 1.0f;
    float norm = (metric - tuning.highlightThresh) / std::max(1.0f - tuning.highlightThresh, 0.05f);
    return 1.0f + tuning.bokehBoost * 16.0f * std::pow(std::clamp(norm, 0.0f, 1.5f), tuning.highlightPower);
}

inline WeightedPixel nv21PixelWeighted(const uint8_t *srcY, const uint8_t *srcUv,
                                       int x, int y, int width, int height, int stride,
                                       const ColorLuts &luts, const TiltShiftTuning &tuning) {
    int cx = std::clamp(x, 0, width - 1);
    int cy = std::clamp(y, 0, height - 1);
    uint8_t yv = srcY[static_cast<size_t>(cy) * stride + cx];
    int uvy = cy >> 1;
    int uvx = cx & ~1;
    const uint8_t *uvPtr = srcUv + static_cast<size_t>(uvy) * stride + uvx;
    uint8_t vv = uvPtr[0];
    uint8_t uv = uvPtr[1];

    uint8_t r8, g8, b8;
    nv21ToSrgbU8(yv, vv, uv, r8, g8, b8);
    float rl = luts.srgbToLinear[r8];
    float gl = luts.srgbToLinear[g8];
    float bl = luts.srgbToLinear[b8];
    float w = computeHighlightWeight(rl, gl, bl, tuning);
    return {rl * w, gl * w, bl * w, w};
}

void buildWeightedPyramid(const uint8_t *srcY, const uint8_t *srcUv,
                          int width, int height, int stride,
                          const TiltShiftTuning &tuning,
                          PyramidLevel &l1, PyramidLevel &l2, PyramidLevel &l3) {
    const ColorLuts &luts = colorLuts();

    l1.w = std::max(1, (width + 1) / 2);
    l1.h = std::max(1, (height + 1) / 2);
    l1.data.resize(static_cast<size_t>(l1.w) * l1.h);

    pool().parallelRows(l1.h, [&](int y0, int y1) {
        for (int hy = y0; hy < y1; ++hy) {
            int sy0 = std::min(hy * 2, height - 1);
            int sy1 = std::min(sy0 + 1, height - 1);
            const uint8_t *rowY0 = srcY + static_cast<size_t>(sy0) * stride;
            const uint8_t *rowY1 = srcY + static_cast<size_t>(sy1) * stride;
            const uint8_t *rowUv = srcUv + static_cast<size_t>(sy0 >> 1) * stride;
            WeightedPixel *dstRow = l1.data.data() + static_cast<size_t>(hy) * l1.w;

            for (int hx = 0; hx < l1.w; ++hx) {
                int sx0 = std::min(hx * 2, width - 1);
                int sx1 = std::min(sx0 + 1, width - 1);
                int uvx = sx0 & ~1;
                uint8_t vv = rowUv[uvx];
                uint8_t uv = rowUv[uvx + 1];

                auto mk = [&](uint8_t yv) -> WeightedPixel {
                    uint8_t r8, g8, b8;
                    nv21ToSrgbU8(yv, vv, uv, r8, g8, b8);
                    float rl = luts.srgbToLinear[r8];
                    float gl = luts.srgbToLinear[g8];
                    float bl = luts.srgbToLinear[b8];
                    float w = computeHighlightWeight(rl, gl, bl, tuning);
                    return {rl * w, gl * w, bl * w, w};
                };

                WeightedPixel p00 = mk(rowY0[sx0]);
                WeightedPixel p10 = mk(rowY0[sx1]);
                WeightedPixel p01 = mk(rowY1[sx0]);
                WeightedPixel p11 = mk(rowY1[sx1]);
                dstRow[hx] = average2x2Weighted(p00, p10, p01, p11);
            }
        }
    });

    auto downsample = [&](const PyramidLevel &src, PyramidLevel &dst) {
        dst.w = std::max(1, (src.w + 1) / 2);
        dst.h = std::max(1, (src.h + 1) / 2);
        dst.data.resize(static_cast<size_t>(dst.w) * dst.h);
        pool().parallelRows(dst.h, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                int sy0 = std::min(y * 2, src.h - 1);
                int sy1 = std::min(sy0 + 1, src.h - 1);
                const WeightedPixel *r0 = src.data.data() + static_cast<size_t>(sy0) * src.w;
                const WeightedPixel *r1 = src.data.data() + static_cast<size_t>(sy1) * src.w;
                WeightedPixel *out = dst.data.data() + static_cast<size_t>(y) * dst.w;
                for (int x = 0; x < dst.w; ++x) {
                    int sx0 = std::min(x * 2, src.w - 1);
                    int sx1 = std::min(sx0 + 1, src.w - 1);
                    out[x] = average2x2Weighted(r0[sx0], r0[sx1], r1[sx0], r1[sx1]);
                }
            }
        });
    };

    downsample(l1, l2);
    downsample(l2, l3);
}

inline void sampleDiscFromLevel(const PyramidLevel &lvl, float lvlScale,
                                const std::vector<TapSample> &taps,
                                float cx, float cy, float radiusPx,
                                float centerCoc, const CocField &cocField,
                                float rimStrength, WeightedPixel &acc) {
    float invScale = 1.0f / lvlScale;
    float minSampleCoc = centerCoc * 0.45f;
    for (const TapSample &tap : taps) {
        float sx = cx + tap.dx * radiusPx;
        float sy = cy + tap.dy * radiusPx;
        float sCoc = cocField.eval(sx, sy);
        // Anti-bleed guard prevents sharp foreground/band edges from smearing into deep bokeh.
        float bleed = (sCoc >= minSampleCoc) ? 1.0f : (0.15f + 0.85f * (sCoc / std::max(minSampleCoc, 1e-4f)));
        float kw = tap.weight * rimWeight(tap.radius, rimStrength) * bleed;
        WeightedPixel p = lvl.sampleBilinear(sx * invScale - 0.5f, sy * invScale - 0.5f);
        accumWeightedPixel(acc, p, kw);
    }
}

inline void sampleDiscFromNv21(const uint8_t *srcY, const uint8_t *srcUv,
                               int width, int height, int stride,
                               const std::vector<TapSample> &taps,
                               float cx, float cy, float radiusPx,
                               float centerCoc, const CocField &cocField,
                               float rimStrength, const ColorLuts &luts,
                               const TiltShiftTuning &tuning, WeightedPixel &acc) {
    float minSampleCoc = centerCoc * 0.45f;
    for (const TapSample &tap : taps) {
        float sx = cx + tap.dx * radiusPx;
        float sy = cy + tap.dy * radiusPx;
        float sCoc = cocField.eval(sx, sy);
        float bleed = (sCoc >= minSampleCoc) ? 1.0f : (0.20f + 0.80f * (sCoc / std::max(minSampleCoc, 1e-4f)));
        float kw = tap.weight * rimWeight(tap.radius, rimStrength) * bleed;
        int ix = static_cast<int>(std::lround(sx));
        int iy = static_cast<int>(std::lround(sy));
        WeightedPixel p = nv21PixelWeighted(srcY, srcUv, ix, iy, width, height, stride, luts, tuning);
        accumWeightedPixel(acc, p, kw);
    }
}

inline void resolveLinearRgb(const WeightedPixel &acc, float &rOut, float &gOut, float &bOut) {
    float invW = 1.0f / std::max(acc.w, 1e-6f);
    rOut = std::clamp(acc.rw * invW, 0.0f, 1.0f);
    gOut = std::clamp(acc.gw * invW, 0.0f, 1.0f);
    bOut = std::clamp(acc.bw * invW, 0.0f, 1.0f);
}

}  // namespace

int processTiltShiftBokeh(TiltShiftBokehParam *param, const TiltShiftTuning &tuning) {
    if (!param || !param->y || !param->uv || !param->yOut || !param->uvOut) return -1;
    int width = param->width;
    int height = param->height;
    int stride = param->stride;
    if (width <= 0 || height <= 0 || stride < width || (height & 1) != 0) return -2;

    int blurValue = param->params ? std::clamp(param->params->blurValue, 0, 100) : 70;
    float blurScale = std::clamp(tuning.blurScale, 0.1f, 3.0f);

    bool inPlaceY = (param->yOut == param->y);
    bool inPlaceUv = (param->uvOut == param->uv);
    int uvHeight = height / 2;

    if (blurValue <= 0) {
        if (!inPlaceY) {
            for (int r = 0; r < height; ++r) {
                std::memcpy(param->yOut + static_cast<size_t>(r) * stride,
                            param->y + static_cast<size_t>(r) * stride, static_cast<size_t>(width));
            }
        }
        if (!inPlaceUv) {
            int uvWidth = width & ~1;
            for (int r = 0; r < uvHeight; ++r) {
                std::memcpy(param->uvOut + static_cast<size_t>(r) * stride,
                            param->uv + static_cast<size_t>(r) * stride, static_cast<size_t>(uvWidth));
            }
        }
        return 0;
    }

    // Read-only NV21 snapshot when processing in-place (yOut == y or uvOut == uv).
    std::vector<uint8_t> snapY;
    std::vector<uint8_t> snapUv;
    const uint8_t *srcY = param->y;
    const uint8_t *srcUv = param->uv;

    if (inPlaceY) {
        snapY.resize(static_cast<size_t>(height) * stride);
        std::memcpy(snapY.data(), param->y, snapY.size());
        srcY = snapY.data();
    }
    if (inPlaceUv) {
        snapUv.resize(static_cast<size_t>(uvHeight) * stride);
        std::memcpy(snapUv.data(), param->uv, snapUv.size());
        srcUv = snapUv.data();
    }

    CocField cocField = buildCocField(width, height, param->params);
    float minDim = static_cast<float>(std::min(width, height));
    float maxRadiusPx = minDim * 0.022f * (static_cast<float>(blurValue) / 100.0f) * blurScale;
    maxRadiusPx = std::clamp(maxRadiusPx, 2.0f, minDim * 0.06f);

    PyramidLevel l1, l2, l3;
    buildWeightedPyramid(srcY, srcUv, width, height, stride, tuning, l1, l2, l3);

    const DiscKernelSet &kernels = discKernels();
    const ColorLuts &luts = colorLuts();

    // Pass 1: full-resolution luminance (Y) in parallel across horizontal strips.
    // Every focus pixel (coc < 0.015f) keeps its exact source byte (infinite PSNR).
    pool().parallelRows(height, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const uint8_t *inRow = srcY + static_cast<size_t>(y) * stride;
            const uint8_t *inUvRow = srcUv + static_cast<size_t>(y >> 1) * stride;
            uint8_t *outRow = param->yOut + static_cast<size_t>(y) * stride;

            for (int x = 0; x < width; ++x) {
                float coc = cocField.eval(static_cast<float>(x), static_cast<float>(y));
                if (coc < 0.015f) {
                    if (!inPlaceY) outRow[x] = inRow[x];
                    continue;
                }

                float radius = coc * maxRadiusPx;
                if (radius < 0.75f) {
                    if (!inPlaceY) outRow[x] = inRow[x];
                    continue;
                }

                WeightedPixel acc{0.0f, 0.0f, 0.0f, 0.0f};
                if (radius < 4.0f) {
                    sampleDiscFromNv21(srcY, srcUv, width, height, stride,
                                       kernels.tier0, static_cast<float>(x), static_cast<float>(y),
                                       radius, coc, cocField, tuning.rimStrength, luts, tuning, acc);
                } else if (radius < 9.5f) {
                    sampleDiscFromLevel(l1, 2.0f, kernels.tier1,
                                        static_cast<float>(x), static_cast<float>(y),
                                        radius, coc, cocField, tuning.rimStrength, acc);
                } else if (radius < 20.0f) {
                    sampleDiscFromLevel(l2, 4.0f, kernels.tier2,
                                        static_cast<float>(x), static_cast<float>(y),
                                        radius, coc, cocField, tuning.rimStrength, acc);
                } else {
                    sampleDiscFromLevel(l3, 8.0f, kernels.tier3,
                                        static_cast<float>(x), static_cast<float>(y),
                                        radius, coc, cocField, tuning.rimStrength, acc);
                }

                float rl, gl, bl;
                resolveLinearRgb(acc, rl, gl, bl);
                uint8_t r8 = luts.encodeSrgb(rl);
                uint8_t g8 = luts.encodeSrgb(gl);
                uint8_t b8 = luts.encodeSrgb(bl);

                uint8_t bokehY, bokehU, bokehV;
                srgbU8ToNv21(r8, g8, b8, bokehY, bokehU, bokehV);
                (void)bokehU;
                (void)bokehV;

                // Blend smoothly across the initial 0.015..0.08 CoC feather band into bokehY.
                float alpha = quinticSmootherstep(0.015f, 0.08f, coc);
                if (alpha >= 0.999f) {
                    outRow[x] = bokehY;
                } else {
                    float blended = (1.0f - alpha) * static_cast<float>(inRow[x]) + alpha * static_cast<float>(bokehY);
                    outRow[x] = static_cast<uint8_t>(std::clamp(static_cast<int>(std::lround(blended)), 0, 255));
                }
            }
            (void)inUvRow;
        }
    });

    // Pass 2: half-resolution NV21 chroma (V, U interleaved) respecting stride padding.
    int uvWidthPairs = width / 2;
    pool().parallelRows(uvHeight, [&](int hy0, int hy1) {
        for (int hy = hy0; hy < hy1; ++hy) {
            const uint8_t *inUvRow = srcUv + static_cast<size_t>(hy) * stride;
            uint8_t *outUvRow = param->uvOut + static_cast<size_t>(hy) * stride;
            float cy = static_cast<float>(hy * 2) + 0.5f;

            for (int hx = 0; hx < uvWidthPairs; ++hx) {
                float cx = static_cast<float>(hx * 2) + 0.5f;
                int xOff = hx * 2;
                float coc = cocField.eval(cx, cy);
                if (coc < 0.015f) {
                    if (!inPlaceUv) {
                        outUvRow[xOff] = inUvRow[xOff];
                        outUvRow[xOff + 1] = inUvRow[xOff + 1];
                    }
                    continue;
                }

                float radius = coc * maxRadiusPx;
                if (radius < 0.75f) {
                    if (!inPlaceUv) {
                        outUvRow[xOff] = inUvRow[xOff];
                        outUvRow[xOff + 1] = inUvRow[xOff + 1];
                    }
                    continue;
                }

                WeightedPixel acc{0.0f, 0.0f, 0.0f, 0.0f};
                if (radius < 4.0f) {
                    sampleDiscFromNv21(srcY, srcUv, width, height, stride,
                                       kernels.tier0, cx, cy, radius, coc, cocField,
                                       tuning.rimStrength, luts, tuning, acc);
                } else if (radius < 9.5f) {
                    sampleDiscFromLevel(l1, 2.0f, kernels.tier1, cx, cy, radius,
                                        coc, cocField, tuning.rimStrength, acc);
                } else if (radius < 20.0f) {
                    sampleDiscFromLevel(l2, 4.0f, kernels.tier2, cx, cy, radius,
                                        coc, cocField, tuning.rimStrength, acc);
                } else {
                    sampleDiscFromLevel(l3, 8.0f, kernels.tier3, cx, cy, radius,
                                        coc, cocField, tuning.rimStrength, acc);
                }

                float rl, gl, bl;
                resolveLinearRgb(acc, rl, gl, bl);
                uint8_t bokehY, bokehU, bokehV;
                srgbU8ToNv21(luts.encodeSrgb(rl), luts.encodeSrgb(gl), luts.encodeSrgb(bl),
                              bokehY, bokehU, bokehV);
                (void)bokehY;

                float alpha = quinticSmootherstep(0.015f, 0.08f, coc);
                if (alpha >= 0.999f) {
                    outUvRow[xOff] = bokehV;
                    outUvRow[xOff + 1] = bokehU;
                } else {
                    float bv = (1.0f - alpha) * static_cast<float>(inUvRow[xOff]) + alpha * static_cast<float>(bokehV);
                    float bu = (1.0f - alpha) * static_cast<float>(inUvRow[xOff + 1]) + alpha * static_cast<float>(bokehU);
                    outUvRow[xOff] = static_cast<uint8_t>(std::clamp(static_cast<int>(std::lround(bv)), 0, 255));
                    outUvRow[xOff + 1] = static_cast<uint8_t>(std::clamp(static_cast<int>(std::lround(bu)), 0, 255));
                }
            }
        }
    });

    return 0;
}

}  // namespace tiltshift
