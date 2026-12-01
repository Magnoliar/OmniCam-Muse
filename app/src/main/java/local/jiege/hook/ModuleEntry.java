package local.jiege.hook;

import android.os.Build;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.List;
import local.jiege.hook.capture.CaptureDumps;
import local.jiege.hook.common.CameraLogMirror;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;
import local.jiege.hook.common.X10Gates;
import local.jiege.hook.filterpanel.LegacyFilterPanel;
import local.jiege.hook.filters.FilterGroupInjector;
import local.jiege.hook.filters.PresetSelection;
import local.jiege.hook.food.FoodHalModeFix;
import local.jiege.hook.gallery.AddressNavigation;
import local.jiege.hook.gallery.BatchWatermark;
import local.jiege.hook.gallery.WatermarkSeriesUnlock;
import local.jiege.hook.gr.GrLutGuard;
import local.jiege.hook.gr.GrPort;
import local.jiege.hook.guard.UnmountedGuard;
import local.jiege.hook.highpixel.HighPixel200mFace;
import local.jiege.hook.highpixel.HighPixelEffects;
import local.jiege.hook.launch.KeyLaunchMode;
import local.jiege.hook.mastercolor.MasterColor;
import local.jiege.hook.masterfilter.MasterFilterCompletion;
import local.jiege.hook.masterlut.MasterContrast;
import local.jiege.hook.masterlut.MasterLutSlots;
import local.jiege.hook.modestate.ModeStateSplit;
import local.jiege.hook.natural.NaturalMode;
import local.jiege.hook.palette.GalleryColorPalette;
import local.jiege.hook.pop.PopAssetGuard;
import local.jiege.hook.pop.PopHalModeName;
import local.jiege.hook.pop.PopPort;
import local.jiege.hook.seamless.SeamlessBlurGuard;
import local.jiege.hook.shutter.CameraSoundForced;
import local.jiege.hook.shutter.ShutterSound;
import local.jiege.hook.softlight.SoftLight;
import local.jiege.hook.tilt.TiltShiftCapture;
import local.jiege.hook.tilt.TiltShiftNative;
import local.jiege.hook.unlock25mp.Unlock25mp;
import local.jiege.hook.video.VideoFilterHighSpec;
import local.jiege.hook.watermark.ModelSpoof;
import local.jiege.hook.watermark.VideoWatermarkGuard;
import local.jiege.hook.watermark.XpanWatermarkIsolation;
import local.jiege.hook.x10.X10FilterPort;
import local.jiege.hook.xpan.XpanLivePhoto;
import local.jiege.hook.xpan.XpanViewfinderClean;
import local.jiege.settings.DeviceProfile;

/**
 * LSPosed entry (assets/xposed_init). The native part is libjiege_native.so, declared in
 * assets/native_init.
 */
public final class ModuleEntry implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    private static final String CAMERA = "com.oplus.camera";
    private static final String GALLERY = "com.coloros.gallery3d";
    private static final String SYSTEM = "android";

    @Override public void initZygote(StartupParam param) {
        Symbols.setModulePath(param.modulePath);
    }

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam param) {
        DeviceProfile.Kind kind = DeviceProfile.detect();
        if (kind == DeviceProfile.Kind.UNSUPPORTED) {
            Log.i("ModuleEntry", "unsupported device " + Build.MODEL + ", nothing installed");
            return;
        }
        if (kind == DeviceProfile.Kind.X10PM) {
            installX10pm(param);
        } else {
            installFeatures(param, false);
        }
    }

    private static void installFeatures(XC_LoadPackage.LoadPackageParam param, boolean x10pm) {
        ClassLoader classLoader = param.classLoader;
        if (SYSTEM.equals(param.packageName)) {
            CameraSoundForced.installSystem(classLoader);
            BatchWatermark.installSystem(classLoader);
        } else if (GALLERY.equals(param.packageName)) {
            Symbols.install("gallery", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
            AddressNavigation.installGallery(classLoader);
            if (!UnmountedGuard.filesMounted()) {
                UnmountedGuard.installGallery();
                return;
            }
            if (x10pm) {
                GalleryColorPalette.installGalleryX10pm(classLoader);
            } else {
                GalleryColorPalette.installGallery(classLoader);
            }
            GrPort.installGallery(classLoader);
            WatermarkSeriesUnlock.installGallery(classLoader);
            BatchWatermark.installGallery(classLoader);
        } else if (CAMERA.equals(param.packageName)) {
            if (!UnmountedGuard.filesMounted()) {
                Symbols.install("camera", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
                UnmountedGuard.installCamera(classLoader);
                return;
            }
            System.loadLibrary("jiege_native");
            CaptureDumps.installCamera();
            Symbols.install("camera", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
            PopPort.installCamera(classLoader, CAMERA.equals(param.processName));
            FilterGroupInjector.installCamera(classLoader);
            if (x10pm) {
                X10FilterPort.installX10pm(classLoader);
            } else {
                X10FilterPort.installCamera(classLoader);
            }
            HighPixelEffects.installCamera(classLoader);
            TiltShiftCapture.installCamera(classLoader);
            SeamlessBlurGuard.installCamera(classLoader);
            KeyLaunchMode.installCamera(classLoader);
            Log.guard("CameraLog", "camera log mirror", () -> CameraLogMirror.install(classLoader));
            MasterFilterCompletion.installCamera(classLoader);
            LegacyFilterPanel.installCamera(classLoader);
            GrPort.installCamera(classLoader);
            MasterColor.installCamera(classLoader);
            ShutterSound.installCamera(classLoader);
            ModeStateSplit.installCamera(classLoader);
            VideoFilterHighSpec.installCamera(classLoader);
            NaturalMode.installCamera(classLoader);
            Unlock25mp.installCamera(classLoader);
            if (x10pm) {
                HighPixel200mFace.installX10pm();
            } else {
                HighPixel200mFace.installCamera(classLoader);
            }
            ModelSpoof.installCamera(classLoader);
            XpanWatermarkIsolation.installCamera(classLoader);
            XpanLivePhoto.installCamera(classLoader);
            XpanViewfinderClean.installCamera(classLoader);
            VideoWatermarkGuard.installCamera(classLoader);
            SoftLight.installCamera(classLoader);
            MasterLutSlots.installCamera(classLoader);
            MasterContrast.installCamera(classLoader);
        }
    }

    private static void installX10pm(XC_LoadPackage.LoadPackageParam param) {
        ClassLoader classLoader = param.classLoader;
        if (SYSTEM.equals(param.packageName)) {
            if (X10Gates.on("x10_shutter")) CameraSoundForced.installSystem(classLoader);
            if (X10Gates.on("x10_gallery_watermark")) BatchWatermark.installSystem(classLoader);
            return;
        }
        if (GALLERY.equals(param.packageName)) {
            boolean palette = X10Gates.on("x10_gallery_palette");
            boolean watermark = X10Gates.on("x10_gallery_watermark");
            boolean address = X10Gates.on("x10_gallery_address");
            boolean gr = X10Gates.on("x10_gr") && UnmountedGuard.filesMounted();
            if (!palette && !watermark && !address && !gr) {
                Log.i("ModuleEntry", "X10PM gallery: no switch on, nothing installed");
                return;
            }
            Symbols.install("gallery", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
            if (address) AddressNavigation.installGallery(classLoader);
            if (palette) GalleryColorPalette.installGalleryX10pm(classLoader);
            if (gr) GrPort.installGallery(classLoader);
            if (watermark) {
                WatermarkSeriesUnlock.installGallery(classLoader);
                BatchWatermark.installGallery(classLoader);
            }
            return;
        }
        if (CAMERA.equals(param.packageName)) {
            installX10pmCamera(param);
        }
    }

    private static void installX10pmCamera(XC_LoadPackage.LoadPackageParam param) {
        ClassLoader classLoader = param.classLoader;
        List<String> on = X10Gates.enabled();
        boolean mounted = UnmountedGuard.filesMounted();
        boolean pop = on.contains("x10_pop") && mounted;
        boolean gr = on.contains("x10_gr") && mounted;
        boolean tilt = on.contains("x10_tilt") && mounted;
        Log.i("ModuleEntry", "X10PM switches on: " + on + (mounted ? PresetSelection.STANDARD_KEY : " (module configs not bound)"));
        X10Gates.writeNativeGates(param.appInfo.dataDir, on);
        if (on.isEmpty()) {
            Log.i("ModuleEntry", "X10PM camera: no switch on, stock camera (nothing installed)");
            return;
        }
        if (pop || gr || tilt || on.contains("x10_unlock25mp") || on.contains("x10_filters")
                || on.contains("x10_master_filter") || on.contains("x10_master_color")
                || on.contains("x10_master_lut") || on.contains("x10_natural")
                || on.contains("x10_soft_light") || on.contains("x10_diag")) {
            System.loadLibrary("jiege_native");
        }
        Symbols.install("camera", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
        UnmountedGuard.installCameraX10pm(classLoader, gr, pop);
        if (on.contains("x10_diag")) {
            CaptureDumps.installCamera();
            Log.guard("CameraLog", "camera log mirror", () -> CameraLogMirror.install(classLoader));
        }
        if (pop) {
            PopPort.installCamera(classLoader, CAMERA.equals(param.processName));
            SeamlessBlurGuard.installCamera(classLoader);
            Log.guard("PopPort", "POP HAL mode name", () -> PopHalModeName.installCamera(classLoader));
            Log.guard("PopPort", "POP asset guard", () -> PopAssetGuard.installCamera(classLoader, param.appInfo.dataDir));
        }
        if (on.contains("x10_filters")) {
            FilterGroupInjector.installCamera(classLoader);
            X10FilterPort.installX10pm(classLoader);
        }
        if (on.contains("x10_food") && mounted) {
            Log.guard("FoodPort", "FineFood HAL mode fix", () -> FoodHalModeFix.installCamera(classLoader));
        }
        if (on.contains("x10_high_pixel")) {
            HighPixelEffects.installCamera(classLoader);
        }
        if (tilt) {
            TiltShiftCapture.installCamera(classLoader);
            Log.guard("TiltShift", "native tuning", TiltShiftNative::syncFromPrefs);
        }
        if (on.contains("x10_key_launch")) {
            KeyLaunchMode.installCamera(classLoader);
        }
        boolean mf = on.contains("x10_master_filter");
        boolean mg = on.contains("x10_master_grain");
        if (mf || mg) {
            MasterFilterCompletion.installCamera(classLoader, mf, mg);
        }
        if (on.contains("x10_filter_panel")) {
            LegacyFilterPanel.installCamera(classLoader);
        }
        if (gr) {
            GrPort.installCamera(classLoader);
            Log.guard("GrPort", "GR LUT guard", () -> GrLutGuard.installCamera(classLoader, param.appInfo.dataDir));
        }
        if (on.contains("x10_master_color")) MasterColor.installCamera(classLoader);
        if (on.contains("x10_shutter")) ShutterSound.installCamera(classLoader);
        if (on.contains("x10_mode_state") || gr) ModeStateSplit.installCamera(classLoader, gr);
        if (on.contains("x10_video_filter")) VideoFilterHighSpec.installCamera(classLoader);
        if (on.contains("x10_natural")) NaturalMode.installCamera(classLoader);
        if (on.contains("x10_unlock25mp")) Unlock25mp.installCamera(classLoader);
        HighPixel200mFace.installX10pm();
        if (on.contains("x10_watermark")) {
            ModelSpoof.installCamera(classLoader);
            XpanWatermarkIsolation.installCamera(classLoader);
            VideoWatermarkGuard.installCamera(classLoader);
        }
        if (on.contains("x10_xpan")) {
            XpanLivePhoto.installCamera(classLoader);
            XpanViewfinderClean.installCamera(classLoader);
        }
        if (on.contains("x10_soft_light")) SoftLight.installCamera(classLoader);
        if (on.contains("x10_master_lut")) {
            MasterLutSlots.installCamera(classLoader);
            MasterContrast.installCamera(classLoader);
        }
    }
}
