#!/system/bin/sh
set -eu
MODDIR=${0%/*}
. "$MODDIR/device.sh"

if [ "$MUSE_DEVICE" = x10pm ]; then
    # Find X10 Pro Max: the patched libAlgoInterface.so (x10pm/lib64, tools/x10pm/patch_algointerface.py), only while
    # a switch needs it (POP, master grain) and only over the exact stock library it was patched from; after an OTA
    # (different stock md5) nothing is bound. See x10pm/x10pm_lib.sh.
    set +eu
    . "$MODDIR/x10pm/x10pm_lib.sh"
    x10_mount_lib
    exit 0
fi
# Unknown devices: nothing (see device.sh).
[ "$MUSE_DEVICE" = x9u ] || exit 0
[ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] && exit 0

bind_library() {
    NAME=$1
    SOURCE="$MODDIR/system/odm/lib64/$NAME"
    TARGET="/odm/lib64/$NAME"
    test -f "$SOURCE"
    test -f "$TARGET"
    chown root:root "$SOURCE"
    chmod 0644 "$SOURCE"
    chcon u:object_r:same_process_hal_file:s0 "$SOURCE"
    mount --bind "$SOURCE" "$TARGET"
}

# Hybrid Mount creates the two new backend paths before this phase.
bind_library libBasicTonePhotoX9.so
bind_library libBasicTonePhotoX10.so
bind_library libBasicTonePhoto.so
bind_library libAlgoInterface.so
