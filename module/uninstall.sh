#!/system/bin/sh
# KernelSU runs this when the module is removed. Find X10 Pro Max: release every bind of the module and remove the
# camera / gallery overrides and staged files, so the camera is stock even before the next reboot. Other devices:
# unchanged (nothing).
MODDIR=${0%/*}
. "$MODDIR/device.sh"
[ "$MUSE_DEVICE" = x10pm ] || exit 0
[ -f "$MODDIR/x10pm/x10pm_lib.sh" ] || exit 0
. "$MODDIR/x10pm/x10pm_lib.sh"
x10_global_ns "$0" "$@"
if [ "$(getprop sys.boot_completed)" = 1 ]; then
    x10_restore 1
    exit 0
fi
# Early boot (KernelSU removes the module before the user data is unlocked): nothing is bound yet, but the camera
# and gallery overrides can only be cleaned once the data is unlocked, after KernelSU has deleted this directory.
# A small copy of what the restore needs runs from /data/local/tmp once the boot completes, then deletes itself.
x10_umount_all
TMP=/data/local/tmp/omnicam_x10pm_cleanup
rm -rf "$TMP"
mkdir -p "$TMP/x10pm" "$TMP/payload/pld_watermark"
cp "$MODDIR/x10pm/x10pm_lib.sh" "$TMP/x10pm/"
cp "$MODDIR/module.prop" "$TMP/"
for NAME in $(ls "$MODDIR/payload/pld_watermark" 2>/dev/null); do : > "$TMP/payload/pld_watermark/$NAME"; done
cat > "$TMP/run.sh" <<'EOF'
#!/system/bin/sh
MODDIR=/data/local/tmp/omnicam_x10pm_cleanup
until [ "$(getprop sys.boot_completed)" = 1 ] && [ -d /data/user/0/com.oplus.camera/shared_prefs ]; do sleep 2; done
sleep 5
. "$MODDIR/x10pm/x10pm_lib.sh"
x10_restore 1
cp -f "$X10_LOG" /data/local/tmp/omnicam_x10pm_uninstall.log 2>/dev/null
rm -rf "$MODDIR"
EOF
setsid nohup /system/bin/sh "$TMP/run.sh" >/dev/null 2>&1 &
exit 0
