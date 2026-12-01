# Settings app and hooks: install the APK this module ships while the module is flashed, so LSPosed
# points at it before the reboot that activates the module. A failed install (e.g. a different
# signing key) is left as it is and logged to install.log; the installed app is never uninstalled.
. "$MODPATH/device.sh"
ui_print "- Device profile: $MUSE_DEVICE ($(getprop ro.product.model))"
case "$MUSE_DEVICE" in
    x9u)
        rm -rf "$MODPATH/x10pm"
        ;;
    x10pm)
        # The X9U (Snapdragon) camera libraries, ISP tuning and /odm configs must never reach this phone: only the
        # device-independent assets stay in payload/ (LUTs, watermarks, POP resources, master colour data, GR
        # adjustment tables); the X10PM configs and library come from x10pm/ (see post-fs-data.sh, post-mount.sh).
        rm -rf "$MODPATH/system"
        for NAME in isp face200m unlock25mp gamma ipu x10_basictone setting_Retro audio_policy_volumes.xml \
            camera_unit_config camera_unit_feature_config.protobuf oplus_camera_config oplus_camera_algo_switch_config \
            oplus_camera_aps_config oplus_camera_preview_decision_config.json; do
            rm -rf "$MODPATH/payload/$NAME"
        done
        # The switches (all off on a fresh install = stock camera), the mode state and the 还原原厂 flag survive updates.
        OLD=/data/adb/modules/${MODPATH##*/}
        for KEEP in x10pm_switches.conf x10pm_state x10pm_stock; do
            [ -f "$OLD/$KEEP" ] && cp -f "$OLD/$KEEP" "$MODPATH/$KEEP"
        done
        if [ -f "$MODPATH/x10pm_switches.conf" ]; then
            ui_print "- X10PM switches kept: $(grep -c '=1$' "$MODPATH/x10pm_switches.conf") on"
        else
            ui_print "- X10PM: every feature switch is off (stock camera); turn them on in the OmniCam Muse app"
        fi
        if [ -f "$MODPATH/x10pm/lib64/libAlgoInterface.so" ]; then
            ui_print "- Find X10 Pro Max: per-switch X10PM configs + patched libAlgoInterface (bound only when a switch needs it)"
        else
            ui_print "- Find X10 Pro Max: X10PM configs; no patched libAlgoInterface in this build (engine patches off)"
        fi
        ;;
    *) abort "! Unsupported device $(getprop ro.product.model): only PMA110 (Find X9 Ultra) and PMX110 (Find X10 Pro Max)" ;;
esac
PACKAGE=local.jiege.camera
APK=$(ls "$MODPATH"/omnicam-muse-*.apk 2>/dev/null | head -n 1)
STAGED=/data/local/tmp/omnicam-muse-module.apk
HAVE=$(dumpsys package "$PACKAGE" 2>/dev/null | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -n 1)
WANT=$(sed -n 's/^versionCode=//p' "$MODPATH/module.prop")
if [ -n "$APK" ] && cp "$APK" "$STAGED" && chmod 0644 "$STAGED"; then
    RESULT=$(pm install -r -d "$STAGED" 2>&1)
    rm -f "$STAGED"
else
    RESULT="APK missing or not staged"
fi
printf 'installed %s -> %s: %s\n' "${HAVE:-none}" "$WANT" "$RESULT" > "$MODPATH/install.log"
ui_print "- Settings app: $RESULT"
