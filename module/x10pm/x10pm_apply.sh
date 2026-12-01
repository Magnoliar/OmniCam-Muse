#!/system/bin/sh
# Root entry for the settings app and the action button (Find X10 Pro Max only).
#   x10pm_apply.sh apply     mount / stage what the switches in x10pm_switches.conf ask for, restart the camera
#   x10pm_apply.sh restore   back to the stock camera now (and at boot) without a reboot; switches kept
#   x10pm_apply.sh toggle    restore when the module is active, apply when it is restored (action button)
#   x10pm_apply.sh status    what is bound now
MODDIR=$(cd "${0%/*}/.." && pwd)
. "$MODDIR/device.sh"
[ "$MUSE_DEVICE" = x10pm ] || { echo "仅 Find X10 Pro Max (PMX110) 使用此脚本"; exit 0; }
. "$MODDIR/x10pm/x10pm_lib.sh"
x10_global_ns "$0" "$@"
status() {
    if x10_module_off; then echo "当前：原厂相机（模块已还原/停用）"; else echo "当前：模块功能按开关生效"; fi
    echo "已开启开关：$(grep '=1$' "$X10_CONF" 2>/dev/null | cut -d= -f1 | tr '\n' ' ')"
    N=0
    for T in $X10_TARGETS; do
        if x10_mounted "$T"; then echo "已挂载 $T"; N=$((N + 1)); fi
    done
    echo "挂载数：$N"
}
case "$1" in
    apply)
        if [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
            echo "模块已在 KernelSU 中停用/卸载，只还原不挂载"
            x10_restore 0
        else
            x10_apply
        fi
        ;;
    restore) x10_restore 0 ;;
    toggle)
        if x10_module_off; then
            if [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then x10_restore 0; else x10_apply; fi
        else
            x10_restore 0
        fi
        ;;
    status) ;;
    *) echo "用法: x10pm_apply.sh apply|restore|toggle|status"; exit 2 ;;
esac
status
