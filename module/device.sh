#!/system/bin/sh
# Device profile, the same decision as DeviceProfile.java:
#   x9u    Find X9 Ultra (PMA110/PMA120, Snapdragon): every feature, as upstream
#   x10pm  Find X10 Pro Max (PMX110 / CPH2913, MediaTek): X10PM configs (x10pm/payload) and library (x10pm/lib64)
#   none   anything else: the module does nothing
muse_device() {
    for VALUE in "$(getprop ro.product.model)" "$(getprop ro.product.device)" "$(getprop ro.product.name)" "$(getprop ro.product.vendor.model)"; do
        case "$(echo "$VALUE" | tr 'a-z' 'A-Z')" in
            PMX1*|CPH2913) echo x10pm; return ;;
            PMA1*|*LIGHTHOUSE*) echo x9u; return ;;
        esac
    done
    echo none
}
MUSE_DEVICE=$(muse_device)
