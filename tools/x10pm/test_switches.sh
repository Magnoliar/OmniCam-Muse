#!/bin/bash
# Offline test of module/x10pm/x10pm_lib.sh (the X10PM switches, binds and the restore to stock) on a fake /odm,
# fake camera / gallery data and a fake mount table (mount / umount / am / chcon ... are shims).
# Usage: bash tools/x10pm/test_switches.sh        (exit 0 = all checks passed)
set -u
REPO=$(cd "$(dirname "$0")/../.." && pwd)
T=$(mktemp -d -t x10sw.XXXX)
trap 'rm -rf "$T"' EXIT
FAIL=0
ok() { echo "  ok  $1"; }
bad() { echo "  FAIL $1"; FAIL=1; }
check() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }

# ---- shims
BIN=$T/bin; mkdir -p "$BIN"
cat > "$BIN/mount" <<'EOF'
#!/bin/bash
[ "$1" = --bind ] || exit 1
[ -e "$2" ] && [ -e "$3" ] || exit 1
echo "1 1 0:0 $2 $3 rw - x x rw" >> "$X10_MOUNTINFO"
EOF
cat > "$BIN/umount" <<'EOF'
#!/bin/bash
[ "$1" = -l ] && shift
awk -v t="$1" '{ l[NR] = $0; if ($5 == t) last = NR } END { for (i = 1; i <= NR; i++) if (i != last) print l[i]; exit last ? 0 : 1 }' "$X10_MOUNTINFO" > "$X10_MOUNTINFO.n"
rc=$?; mv "$X10_MOUNTINFO.n" "$X10_MOUNTINFO"; exit $rc
EOF
for c in chcon restorecon chown am killall pkill nsenter; do printf '#!/bin/sh\necho "%s $*" >> "$SHIM_LOG"\nexit 0\n' "$c" > "$BIN/$c"; done
chmod +x "$BIN"/*
export PATH="$BIN:$PATH" SHIM_LOG=$T/shim.log

# ---- fake module dir, /odm, apps
M=$T/data/adb/modules/ricoh_pop_x9u
mkdir -p "$M/x10pm/lib64"
ln -s "$REPO/module/x10pm/payload" "$M/x10pm/payload"
ln -s "$REPO/module/payload" "$M/payload"
cp "$REPO/module/module.prop" "$M/"
ODM=$T/odm
mkdir -p "$ODM/etc/camera/config" "$ODM/etc/camera/meishe_lut" "$ODM/etc/camera/basictone/lmt" "$ODM/lib64"
for n in camera_unit_config camera_unit_feature_config.protobuf oplus_camera_config oplus_camera_algo_switch_config oplus_camera_preview_decision_config.json; do
    echo stock > "$ODM/etc/camera/config/$n"
done
echo lut > "$ODM/etc/camera/meishe_lut/stock.bin"
echo lmt > "$ODM/etc/camera/basictone/lmt/LMTPhotoLut0"
echo stocklib > "$ODM/lib64/libAlgoInterface.so"
echo patched > "$M/x10pm/lib64/libAlgoInterface.so"
md5sum "$ODM/lib64/libAlgoInterface.so" | cut -c1-32 > "$M/x10pm/lib64/libAlgoInterface.so.stock_md5"
APP=$T/app; GAL=$T/gallery
mkdir -p "$APP/shared_prefs" "$APP/databases" "$APP/files" "$GAL/shared_prefs"
printf '%s\n' '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>' '<map>' '    <string name="cloud.key">7</string>' '</map>' > "$APP/shared_prefs/override_config_data.xml"
printf '%s\n' '<map>' '    <boolean name="other" value="true" />' '</map>' > "$GAL/shared_prefs/business_featureSwitch_config.xml"
echo "photo common" > "$APP/databases/mode_data.db"
export X10_ODM=$ODM X10_MOUNTINFO=$T/mountinfo X10_APP=$APP X10_GALLERY=$GAL
: > "$X10_MOUNTINFO"

run() {  # run lib functions in a subshell with MODDIR set
    (MODDIR=$M; . "$REPO/module/x10pm/x10pm_lib.sh"; eval "$1")
}
conf() { : > "$M/x10pm_switches.conf"; for k in "$@"; do echo "$k=1" >> "$M/x10pm_switches.conf"; done; }
mounted() { awk -v t="$1" '$5 == t { f = 1 } END { exit f ? 0 : 1 }' "$X10_MOUNTINFO"; }
src_of() { awk -v t="$1" '$5 == t { s = $4 } END { print s }' "$X10_MOUNTINFO"; }
PREF=$APP/shared_prefs/override_config_data.xml
CFG=$ODM/etc/camera/config

echo "1. every variant key the scripts can build exists and matches SHA256SUMS"
miss=0
for mask in $(seq 0 31); do
    keys=(); i=0
    for k in x10_pop x10_tilt x10_gr x10_food x10_portrait6x; do [ $(( (mask >> i) & 1 )) = 1 ] && keys+=("$k"); i=$((i + 1)); done
    conf "${keys[@]}"
    for n in camera_unit_config camera_unit_feature_config.protobuf oplus_camera_config oplus_camera_algo_switch_config oplus_camera_preview_decision_config.json; do
        key=$(run "x10_key $n")
        [ -z "$key" ] && continue
        f=$M/x10pm/payload/variants/$n/$key
        want=$(awk -v f="variants/$n/$key" '$2 == f { print $1 }' "$M/x10pm/payload/SHA256SUMS")
        [ -f "$f" ] && [ "$(sha256sum "$f" | cut -c1-64)" = "$want" ] || { echo "    missing/mismatch $n/$key"; miss=1; }
    done
done
check "32 switch combinations x 5 files" '[ $miss = 0 ]'
check "no variant carries portrait_third / portrait_four (6x = half_body, no second tele)" '! grep -rlq "portrait_third\|portrait_four" "$M/x10pm/payload/variants"'
check "p6x variants keep max zoom 6 and 6(140)" 'grep -q "1(24),1.47(35),2(47),3(70),3.64(85),6(140)" "$M/x10pm/payload/variants/oplus_camera_config/p6x" && ! grep -q "\"1(24),1.47(35),2(47),3(70),3.64(85),6(140)\"" "$M/x10pm/payload/variants/oplus_camera_config/gr"'
check "GR LUTs in the payload and SHA256SUMS" 'for n in gr.bw gr.hi.bw gr.nega gr.posi; do f=$M/x10pm/payload/meishe_lut_gr/$n.rgba.bin; [ "$(head -c 8 "$f")" = ".MS-LUT " ] && [ "$(sha256sum "$f" | cut -c1-64)" = "$(awk -v f="meishe_lut_gr/$n.rgba.bin" "\$2 == f { print \$1 }" "$M/x10pm/payload/SHA256SUMS")" ] || exit 1; done'

echo "2. all switches off: nothing bound, no override written, no staged file"
rm -f "$M/x10pm_switches.conf"
run "x10_umount_all; x10_mount_etc; x10_mount_lib; x10_mode_db; x10_app_prefs; x10_app_files; x10_gallery_files 0"
check "mount table empty" '[ ! -s "$X10_MOUNTINFO" ]'
check "override file untouched (only the camera key)" '[ "$(grep -c "<string" "$PREF")" = 1 ] && grep -q cloud.key "$PREF"'
check "no staged files" '[ ! -e "$APP/files/pop_port" ] && [ ! -e "$APP/files/ricoh_gr" ] && [ ! -e "$APP/files/jiege/unlock25mp" ]'
check "mode_data.db kept" '[ -f "$APP/databases/mode_data.db" ]'

echo "3. GR only"
conf x10_gr
sed -i '/<\/map>/i\    <string name="com.oplus.portrait_four.zoom.point.specific.value">6</string>' "$PREF"
run "x10_umount_all; x10_mount_etc; x10_mount_lib; x10_mode_db; x10_app_prefs; x10_app_files; x10_gallery_files 0"
check "unit/proto/oplus/algo bound to gr" '[ "$(src_of $CFG/camera_unit_config)" = "$M/x10pm/payload/variants/camera_unit_config/gr" ] && [ "$(src_of $CFG/oplus_camera_algo_switch_config)" = "$M/x10pm/payload/variants/oplus_camera_algo_switch_config/gr" ] && mounted $CFG/camera_unit_feature_config.protobuf && mounted $CFG/oplus_camera_config'
check "decision not bound (POP off)" '! mounted $CFG/oplus_camera_preview_decision_config.json'
check "meishe_lut bound, basictone not, lib not" 'mounted $ODM/etc/camera/meishe_lut && ! mounted $ODM/etc/camera/basictone && ! mounted $ODM/lib64/libAlgoInterface.so'
check "gr keys + HDR lists" 'grep -q "com.oplus.gr.mode.support\">1" "$PREF" && grep -q "telephoto,superText,gr<" "$PREF" && ! grep -q retroCamera "$PREF"'
check "GR LUTs merged into meishe_lut and staged for the native remap" 'for n in gr.bw gr.hi.bw gr.nega gr.posi; do cmp -s "$M/merged/meishe_lut/$n.rgba.bin" "$M/x10pm/payload/meishe_lut_gr/$n.rgba.bin" && cmp -s "$APP/files/pop_port/meishe_lut/$n.rgba.bin" "$M/x10pm/payload/meishe_lut_gr/$n.rgba.bin" || exit 1; done && [ -f "$M/merged/meishe_lut/stock.bin" ]'
check "old portrait_four override deleted" '! grep -q portrait_four "$PREF"'
check "GR LMT staged, gallery flag on" '[ -f "$APP/files/ricoh_gr/lmt/LMTPhotoLut0" ] && grep -q "camera_gr_supported\" value=\"true\"" "$GAL/shared_prefs/business_featureSwitch_config.xml"'

echo "4. POP + tilt + portrait 6x + 25MP"
conf x10_pop x10_tilt x10_portrait6x x10_unlock25mp
echo "photo common" > "$APP/databases/mode_data.db"
run "x10_umount_all; x10_mount_etc; x10_mount_lib; x10_mode_db; x10_app_prefs; x10_app_files; x10_gallery_files 0"
check "oplus config pop+tilt+p6x" '[ "$(src_of $CFG/oplus_camera_config)" = "$M/x10pm/payload/variants/oplus_camera_config/pop+tilt+p6x" ]'
check "decision pop, basictone + lib bound" 'mounted $CFG/oplus_camera_preview_decision_config.json && mounted $ODM/etc/camera/basictone && [ "$(src_of $ODM/lib64/libAlgoInterface.so)" = "$M/x10pm/lib64/libAlgoInterface.so" ]'
check "GR gone: no GR keys, gallery flag line removed, LMT removed" '! grep -q gr.mode "$PREF" && ! grep -q camera_gr_supported "$GAL/shared_prefs/business_featureSwitch_config.xml" && [ ! -e "$APP/files/ricoh_gr" ]'
check "db dropped for the tilt switch" '[ ! -f "$APP/databases/mode_data.db" ]'
check "25MP copy with the POP edits" 'cmp -s "$APP/files/jiege/unlock25mp/oplus_camera_preview_decision_config.json" "$M/x10pm/payload/unlock25mp/oplus_camera_preview_decision_config.json.pop"'
check "no GR LUTs without GR (merged dir and staged copy)" '[ ! -e "$M/merged/meishe_lut/gr.bw.rgba.bin" ] && [ ! -e "$APP/files/pop_port/meishe_lut/gr.bw.rgba.bin" ] && [ -f "$M/merged/meishe_lut/stock.bin" ]'
check "portrait 6x: max 6 + 6(140), no third / fourth point" 'grep -q "portrait.all.zoomvalues\">1(24),1.47(35),2(47),3(70),3.64(85),6(140)<" "$PREF" && ! grep -q "portrait_third\|portrait_four" "$PREF"'
check "portrait / retro / tilt keys" 'grep -q "portrait.max.zoom.value\">6" "$PREF" && grep -q "retro.camera.support\">1" "$PREF" && grep -q "tilt.shift.photo.support\">1" "$PREF"'

echo "4b. a stock LUT of the same name is never replaced"
conf x10_gr
echo stockgr > "$ODM/etc/camera/meishe_lut/gr.bw.rgba.bin"
run "x10_umount_all; x10_mount_etc"
check "stock gr.bw kept, missing ones added" '[ "$(cat "$M/merged/meishe_lut/gr.bw.rgba.bin")" = stockgr ] && [ -f "$M/merged/meishe_lut/gr.posi.rgba.bin" ]'
rm -f "$ODM/etc/camera/meishe_lut/gr.bw.rgba.bin"
run "x10_umount_all"
conf x10_pop x10_tilt x10_portrait6x x10_unlock25mp

echo "5. stacked binds are all released"
run "x10_mount_etc"   # second stack on top of the first
run "x10_umount_all"
check "mount table empty after umount_all" '[ ! -s "$X10_MOUNTINFO" ]'

echo "6. restore to stock"
run "x10_mount_etc; x10_mount_lib"
echo "photo common tiltShift" > "$APP/databases/mode_data.db"
printf '%s\n' '<map>' '    <string name="pref_camera_mode_key">gr</string>' '</map>' > "$APP/shared_prefs/camera_pref.xml"
run "x10_restore 0"
check "remembered GR mode reopens as photo" 'grep -q "pref_camera_mode_key\">common<" "$APP/shared_prefs/camera_pref.xml"'
check "nothing mounted" '[ ! -s "$X10_MOUNTINFO" ]'
check "only the camera's own override key left" '[ "$(grep -c "<string" "$PREF")" = 1 ] && grep -q cloud.key "$PREF"'
check "staged files removed" '[ ! -e "$APP/files/pop_port" ] && [ ! -e "$APP/files/jiege/unlock25mp" ]'
check "db with module rows dropped" '[ ! -f "$APP/databases/mode_data.db" ]'
check "stock flag set, switches kept" '[ -f "$M/x10pm_stock" ] && grep -q x10_pop=1 "$M/x10pm_switches.conf"'
check "camera + HAL restarted" 'grep -q "killall camerahalserver com.oplus.camera" "$SHIM_LOG"'
run "x10_mount_etc; x10_mount_lib"
check "boot with the stock flag binds nothing" '[ ! -s "$X10_MOUNTINFO" ]'
run "x10_apply"
check "apply clears the flag and binds again" '[ ! -f "$M/x10pm_stock" ] && mounted $CFG/oplus_camera_config'

echo "7. KernelSU disable file"
touch "$M/disable"
run "x10_umount_all; x10_mount_etc; x10_mount_lib; x10_app_prefs"
check "disabled module binds nothing and writes no key" '[ ! -s "$X10_MOUNTINFO" ] && [ "$(grep -c "<string" "$PREF")" = 1 ]'
rm -f "$M/disable"

echo "8. uninstall clears the switches"
run "x10_apply; x10_restore 1"
check "no mounts, no switches file" '[ ! -s "$X10_MOUNTINFO" ] && [ ! -f "$M/x10pm_switches.conf" ]'

[ $FAIL = 0 ] && echo "x10pm switch tests passed" || { echo "x10pm switch tests FAILED"; exit 1; }
