package local.jiege.hook.pop;

import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * POP port: keeps the shutter's drawing geometry centred when the shutter changes size.
 * Supports both camera 7.006 (X9U) and 7.013 (X10PM) MainShutterButton field layouts.
 */
final class PopShutterGeometry {
    private static final class Layout {
        final String[] rects;
        final String[] gradients;
        final String ring;
        final String ringPaint;
        final String colorStart;
        final String colorEnd;

        Layout(String[] rects, String[] gradients, String ring, String ringPaint, String colorStart, String colorEnd) {
            this.rects = rects;
            this.gradients = gradients;
            this.ring = ring;
            this.ringPaint = ringPaint;
            this.colorStart = colorStart;
            this.colorEnd = colorEnd;
        }
    }

    private static final Layout X9U = new Layout(
        new String[]{"b3", "c3", "d3", "e3", "g3", "h3", "l3"},
        new String[]{"t4", "H4", "I4"}, "c3", "s3", "j1", "k1");
    private static final Layout X10PM = new Layout(
        new String[]{"c3", "d3", "e3", "f3", "h3", "i3", "m3"},
        new String[]{"v4", "J4", "K4"}, "d3", "t3", "k1", "l1");

    private static volatile Layout layout;

    private PopShutterGeometry() {}

    private static boolean hasType(Class<?> cls, String name, Class<?> type) {
        try {
            return cls.getDeclaredField(name).getType() == type;
        } catch (NoSuchFieldException unused) {
            return false;
        }
    }

    private static boolean matches(Class<?> cls, Layout candidate) {
        try {
            for (String f : candidate.rects) {
                if (cls.getDeclaredField(f).getType() != RectF.class) return false;
            }
            for (String f : candidate.gradients) {
                if (!Shader.class.isAssignableFrom(cls.getDeclaredField(f).getType())) return false;
            }
            if (cls.getDeclaredField(candidate.ringPaint).getType() != Paint.class) return false;
            return cls.getDeclaredField(candidate.colorStart).getType() == Integer.TYPE
                && cls.getDeclaredField(candidate.colorEnd).getType() == Integer.TYPE;
        } catch (NoSuchFieldException unused) {
            return false;
        }
    }

    static void install(ClassLoader classLoader) {
        Class<?> cls = XposedHelpers.findClass("com.oplus.camera.control.MainShutterButton", classLoader);
        if (matches(cls, X9U) && hasType(cls, "t4", SweepGradient.class)) {
            layout = X9U;
        } else if (matches(cls, X10PM) && hasType(cls, "v4", SweepGradient.class)) {
            layout = X10PM;
        }
        if (layout == null) {
            Log.i("PopPort", "shutter recentre: unknown MainShutterButton layout, left out");
            return;
        }
        XposedHelpers.findAndHookMethod(cls, "onSizeChanged",
            Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    int width = (Integer) param.args[0], height = (Integer) param.args[1];
                    int oldWidth = (Integer) param.args[2], oldHeight = (Integer) param.args[3];
                    if (oldWidth == 0 || oldHeight == 0 || (width == oldWidth && height == oldHeight)) return;
                    try {
                        recentre(param.thisObject, (width - oldWidth) / 2f, (height - oldHeight) / 2f);
                    } catch (Throwable error) {
                        Log.e("PopPort", "shutter recentre failed", error);
                    }
                }
            });
    }

    private static void recentre(Object button, float dx, float dy) {
        Layout active = layout;
        for (String name : active.rects) {
            Object rect = XposedHelpers.getObjectField(button, name);
            if (rect instanceof RectF) ((RectF) rect).offset(dx, dy);
        }
        for (String name : active.gradients) XposedHelpers.setObjectField(button, name, null);
        Object ring = XposedHelpers.getObjectField(button, active.ring);
        Object paint = XposedHelpers.getObjectField(button, active.ringPaint);
        if (ring instanceof RectF && paint != null) {
            XposedHelpers.callMethod(paint, "setShader", new SweepGradient(
                ((RectF) ring).centerX(), ((RectF) ring).centerY(),
                XposedHelpers.getIntField(button, active.colorStart),
                XposedHelpers.getIntField(button, active.colorEnd)));
        }
        ((android.view.View) button).invalidate();
    }
}
