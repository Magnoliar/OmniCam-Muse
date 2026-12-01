#!/system/bin/sh
# KernelSU action button. Find X10 Pro Max: switches between 还原原厂相机 (every bind released, camera overrides
# removed, camera restarted; also at boot) and the module's switches. Other devices: unchanged, nothing to do.
MODDIR=${0%/*}
. "$MODDIR/device.sh"
if [ "$MUSE_DEVICE" != x10pm ]; then
    echo "OmniCam Muse: 此按钮仅用于 Find X10 Pro Max"
    exit 0
fi
echo "OmniCam Muse X10PM：切换 原厂相机 / 模块功能"
/system/bin/sh "$MODDIR/x10pm/x10pm_apply.sh" toggle
