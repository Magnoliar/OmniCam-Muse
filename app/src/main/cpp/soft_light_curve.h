// The master pipeline's neutral tone curve per device (tools/softlight/gen_curve.py --device x9u | x10pm).
// The X9U tables are the former contents of this file, unchanged; the X10PM ones come from its stock
// LMTLut0-3 with the same built-in gamma. Unknown devices use the X9U tables (the pre-port behaviour).
#pragma once

#include "device.h"

constexpr int kSoftCurveN = 1024;

#include "soft_light_curve_x9u.h"
#include "soft_light_curve_x10pm.h"

struct SoftCurve {
    float sceneMax;      // sensor clip in scene light (18 % grey = 0.18)
    float log2SceneMin;
    float log2SceneMax;
    float hlgMax;        // HLG signal of the sensor clip
    const float *hlgToScene;  // HLG signal (uniform 0..1) -> scene light, kSoftCurveN entries
    const float *sceneToHlg;  // scene light (uniform in log2 between the limits) -> HLG signal
};

inline const SoftCurve &softCurve() {
    static const SoftCurve x9u{softcurve_x9u::kSoftSceneMax, softcurve_x9u::kSoftLog2SceneMin, softcurve_x9u::kSoftLog2SceneMax,
                               softcurve_x9u::kSoftHlgMax, softcurve_x9u::kSoftHlgToScene, softcurve_x9u::kSoftSceneToHlg};
    static const SoftCurve x10pm{softcurve_x10pm::kSoftSceneMax, softcurve_x10pm::kSoftLog2SceneMin, softcurve_x10pm::kSoftLog2SceneMax,
                                 softcurve_x10pm::kSoftHlgMax, softcurve_x10pm::kSoftHlgToScene, softcurve_x10pm::kSoftSceneToHlg};
    return device::isX10pm() ? x10pm : x9u;
}
