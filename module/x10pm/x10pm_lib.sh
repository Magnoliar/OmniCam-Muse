#!/system/bin/sh
# Find X10 Pro Max (PMX110): per-switch mounts and camera / gallery overrides, and the clean restore to stock.
# Sourced by post-fs-data.sh, post-mount.sh, service.sh, action.sh, uninstall.sh and x10pm_apply.sh (only on X10PM;
# the X9U paths of those scripts do not use this file). Needs MODDIR (the module directory).
#
# Switches: $MODDIR/x10pm_switches.conf, one "key=1" line per switch that is on (written by the settings app with
# root, kept across module updates by customize.sh). A missing file or key = off, so a fresh install is stock:
# no bind mount, no camera override, no staged file. The same keys are module settings (ModuleSettings.X10_*)
# that the LSPosed hooks read; docs: /workspace/work/re/05_功能开关与干净卸载.md.
#
#   key               config variants (variants/<file>/<key>)       other root-side effects
#   x10_pop           pop  (unit, protobuf, oplus, algo, decision)  basictone/setting_Retro, meishe_lut (+ meishe_lut_pop), lib, app keys, POP staging
#   x10_tilt          tilt (unit, protobuf, oplus, algo)            app key, mode_data.db rebuilt when it changes, libjiege_native optical bokeh hook
#   x10_gr            gr   (unit, protobuf, oplus, algo)            meishe_lut (+ payload/meishe_lut_gr GR LUTs), app keys, GR LMT / gallery / watermark staging
#   x10_food          food (unit, protobuf, oplus)                  app key (+ fineFood HDR lists), mode_data.db rebuilt when it changes
#   x10_portrait6x    p6x  (oplus)                                  app keys (max zoom 6, 6(140); no 3rd/4th point)
#   x10_unlock25mp    -                                             staged 25MP config copies (files/jiege/unlock25mp)
#   x10_filters / x10_master_filter                                 meishe_lut (module LUTs, also for the gallery)
#   x10_master_grain                                                patched libAlgoInterface (grain gate)
#   x10_master_color                                                master colour engine data (files/jiege/mastercolor)
# Every other switch is Java / native only (LSPosed side).

X10_CONF=$MODDIR/x10pm_switches.conf
X10_STATE=$MODDIR/x10pm_state
X10_MOUNTS=$MODDIR/x10pm_mounts
X10_LOG=$MODDIR/x10pm.log
X10_PAYLOAD=$MODDIR/x10pm/payload
# Paths overridable only by the offline test (tools/x10pm/test_switches.sh).
X10_ODM=${X10_ODM:-/odm}
X10_MOUNTINFO=${X10_MOUNTINFO:-/proc/self/mountinfo}
X10_CFG=$X10_ODM/etc/camera/config
X10_CONFIGS="camera_unit_config camera_unit_feature_config.protobuf oplus_camera_config oplus_camera_algo_switch_config oplus_camera_preview_decision_config.json"
# Every path the X10PM module can bind (also cleaned when the mount list file is gone).
X10_TARGETS="$X10_ODM/lib64/libAlgoInterface.so $X10_ODM/etc/camera/meishe_lut $X10_ODM/etc/camera/basictone"
for X10_NAME in $X10_CONFIGS; do X10_TARGETS="$X10_TARGETS $X10_CFG/$X10_NAME"; done
X10_APP=${X10_APP:-/data/user/0/com.oplus.camera}
X10_GALLERY=${X10_GALLERY:-/data/user/0/com.coloros.gallery3d}
X10_PREF=$X10_APP/shared_prefs/override_config_data.xml
# Camera override keys the module may write (removed when their switch is off and by the restore). The two
# portrait_third / portrait_four keys are no longer written (they made 6x ask for the second tele, half_body_2nd)
# but stay listed so values from older versions are deleted on every apply / boot / restore.
X10_APP_KEYS='com.oplus.gr.mode.support com.oplus.camera.mode.data.db.version com.oplus.available.gr.mode.zoomvalues com.oplus.gr.mode.marked.zoomvalues com.oplus.camera.capture.hdr.cap.mode.value com.oplus.camera.preview.hdr.cap.mode.value com.oplus.feature.retro.camera.support com.oplus.flashlevel.configurable.support com.oplus.feature.tilt.shift.photo.support com.oplus.feature.fine.food.mode.support com.oplus.portrait.max.zoom.value com.oplus.portrait_third.zoom.point.specific.value com.oplus.portrait_four.zoom.point.specific.value com.oplus.available.none.sat.portrait.all.zoomvalues'
X10_STOCK_CAPTURE_HDR='common,portrait,professional,night,highPixel,xpan,underWater,telephoto,superText'
X10_STOCK_PREVIEW_HDR='common,professional,night,highPixel,xpan,underWater,telephoto'

x10_log() {
    echo "$(date '+%m-%d %H:%M:%S') $1" >> "$X10_LOG"
}

# True when the switch is on (exact "key=1" line).
x10_on() {
    [ -f "$X10_CONF" ] && grep -q "^$1=1\$" "$X10_CONF"
}

# KernelSU marks a disabled module with a 'disable' file and one to be removed with 'remove'; x10pm_stock is the
# module's own "还原原厂相机" flag (settings app / action button). With any of them nothing is mounted or staged
# (restore only), whatever the switches say.
x10_module_off() {
    [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] || [ -f "$MODDIR/x10pm_stock" ]
}

# Variant key of one config file: its switches that are on, in the generator's order (tools/x10pm/build_payload.py
# FILE_FEATURES / FEATURES). Empty = the file stays stock (not bound).
x10_key() {
    KEY=
    case "$1" in
        camera_unit_config|camera_unit_feature_config.protobuf) DEPS="pop tilt gr food" ;;
        oplus_camera_config) DEPS="pop tilt gr food p6x" ;;
        oplus_camera_algo_switch_config) DEPS="pop tilt gr" ;;
        oplus_camera_preview_decision_config.json) DEPS="pop" ;;
        *) DEPS= ;;
    esac
    for DEP in $DEPS; do
        case "$DEP" in p6x) SW=x10_portrait6x ;; *) SW=x10_$DEP ;; esac
        if x10_on "$SW"; then
            if [ -z "$KEY" ]; then KEY=$DEP; else KEY="$KEY+$DEP"; fi
        fi
    done
    echo "$KEY"
}

# The SHA-256 the generator recorded for a payload file (relative path), or nothing.
x10_expected_sha() {
    tr -d '\r' < "$X10_PAYLOAD/SHA256SUMS" 2>/dev/null | awk -v f="$1" '$2 == f { print $1 }'
}

x10_mounted() {
    awk -v t="$1" '$5 == t { found = 1 } END { exit found ? 0 : 1 }' "$X10_MOUNTINFO"
}

# Binds SOURCE over TARGET and records TARGET for the cleanup.
x10_bind() {
    SOURCE=$1
    TARGET=$2
    LABEL=$3
    chown root:root "$SOURCE"
    if [ -d "$SOURCE" ]; then chmod 0755 "$SOURCE"; else chmod 0644 "$SOURCE"; fi
    chcon "$LABEL" "$SOURCE" 2>/dev/null || true
    if mount --bind "$SOURCE" "$TARGET" >> "$X10_LOG" 2>&1; then
        echo "$TARGET" >> "$X10_MOUNTS"
        x10_log "bind ok $TARGET <- ${SOURCE#$MODDIR/}"
    else
        x10_log "bind FAIL $TARGET"
    fi
}

# Unmounts every bind of this module: the recorded targets, every known target and any mount whose source lies
# in the module directory (lazy umount, repeated while stacked binds remain). Safe to run any number of times.
x10_umount_all() {
    LIST=$X10_TARGETS
    [ -f "$X10_MOUNTS" ] && LIST="$LIST $(cat "$X10_MOUNTS")"
    LIST="$LIST $(awk -v root="${MODDIR#/data}/" 'index($4, root) == 1 { print $5 }' "$X10_MOUNTINFO")"
    for TARGET in $(echo "$LIST" | tr ' ' '\n' | grep '^/' | sort -ru); do
        N=0
        while x10_mounted "$TARGET" && [ "$N" -lt 8 ]; do
            # Only our own binds: a target is ours when it is a known X10PM target or its source is in the module.
            umount -l "$TARGET" >> "$X10_LOG" 2>&1 || break
            N=$((N + 1))
        done
        [ "$N" -gt 0 ] && x10_log "umount $TARGET ($N)"
        x10_mounted "$TARGET" && x10_log "STILL MOUNTED $TARGET"
    done
    rm -f "$X10_MOUNTS"
}

x10_label_tree() {
    chown -R root:root "$1"
    find "$1" -type d -exec chmod 0755 {} \;
    find "$1" -type f -exec chmod 0644 {} \;
    find "$1" -exec chcon u:object_r:vendor_configs_file:s0 {} \; 2>>"$X10_LOG" || true
}

# Live directory + the module's extra files, bound over the live directory. Any remaining arguments are ADD_ONLY
# extra directories whose files are only added, never replacing a file of the same name already there.
x10_bind_merged_dir() {
    LIVE=$1
    EXTRA=$2
    DEST=$3
    shift 3
    [ -d "$LIVE" ] || { x10_log "missing live $LIVE"; return 0; }
    rm -rf "$DEST"
    mkdir -p "$DEST"
    cp -a "$LIVE"/. "$DEST"/
    [ -d "$EXTRA" ] && cp -a "$EXTRA"/. "$DEST"/
    for ADD_ONLY in "$@"; do
        [ -n "$ADD_ONLY" ] && [ -d "$ADD_ONLY" ] || continue
        for FILE in "$ADD_ONLY"/*; do
            [ -f "$FILE" ] || continue
            if [ -e "$DEST/${FILE##*/}" ]; then
                x10_log "kept existing ${FILE##*/} in ${LIVE##*/}"
            else
                cp -a "$FILE" "$DEST/"
            fi
        done
    done
    x10_label_tree "$DEST"
    LABEL=$(ls -dZ "$LIVE" 2>/dev/null | awk '{print $1}')
    case "$LABEL" in u:object_r:*) ;; *) LABEL=u:object_r:vendor_configs_file:s0 ;; esac
    x10_bind "$DEST" "$LIVE" "$LABEL"
}

x10_needs_lut_dir() {
    x10_on x10_pop || x10_on x10_gr || x10_on x10_filters || x10_on x10_master_filter
}

x10_needs_lib() {
    x10_on x10_pop || x10_on x10_master_grain
}

# post-fs-data part: the /odm/etc binds (configs, meishe_lut, basictone). Callers unmount first.
x10_mount_etc() {
    if x10_module_off; then
        x10_log "module disabled in KernelSU: no mounts"
        return 0
    fi
    for NAME in $X10_CONFIGS; do
        KEY=$(x10_key "$NAME")
        [ -n "$KEY" ] || continue
        REL="variants/$NAME/$KEY"
        SOURCE=$X10_PAYLOAD/$REL
        if [ ! -f "$SOURCE" ]; then
            x10_log "missing $REL: $NAME stays stock"
            continue
        fi
        WANT=$(x10_expected_sha "$REL")
        HAVE=$(sha256sum "$SOURCE" 2>/dev/null | cut -d ' ' -f 1)
        if [ -z "$WANT" ] || [ "$WANT" != "$HAVE" ]; then
            x10_log "hash mismatch $REL: $NAME stays stock"
            continue
        fi
        # Same SELinux label as the stock file (MTK policy may differ from the Qualcomm one).
        LABEL=$(ls -Z "$X10_CFG/$NAME" 2>/dev/null | awk '{print $1}')
        case "$LABEL" in u:object_r:*) ;; *) LABEL=u:object_r:vendor_configs_file:s0 ;; esac
        x10_bind "$SOURCE" "$X10_CFG/$NAME" "$LABEL"
    done
    if x10_needs_lut_dir; then
        # GR filter LUTs (gr.{bw,hi.bw,nega,posi}.rgba.bin) with GR on; POP fisheye mask (fisheyelayer.rgba.bin) with POP on.
        GR_LUTS=
        POP_LUTS=
        if x10_on x10_gr; then
            GR_LUTS=$X10_PAYLOAD/meishe_lut_gr
            for FILE in "$GR_LUTS"/*; do
                [ -f "$FILE" ] || continue
                WANT=$(x10_expected_sha "meishe_lut_gr/${FILE##*/}")
                HAVE=$(sha256sum "$FILE" 2>/dev/null | cut -d ' ' -f 1)
                if [ -z "$WANT" ] || [ "$WANT" != "$HAVE" ]; then
                    x10_log "hash mismatch meishe_lut_gr/${FILE##*/}: GR LUTs not added"
                    GR_LUTS=
                    break
                fi
            done
        fi
        if x10_on x10_pop; then
            POP_LUTS=$X10_PAYLOAD/meishe_lut_pop
            for FILE in "$POP_LUTS"/*; do
                [ -f "$FILE" ] || continue
                WANT=$(x10_expected_sha "meishe_lut_pop/${FILE##*/}")
                HAVE=$(sha256sum "$FILE" 2>/dev/null | cut -d ' ' -f 1)
                if [ -z "$WANT" ] || [ "$WANT" != "$HAVE" ]; then
                    x10_log "hash mismatch meishe_lut_pop/${FILE##*/}: POP LUTs not added"
                    POP_LUTS=
                    break
                fi
            done
        fi
        x10_bind_merged_dir $X10_ODM/etc/camera/meishe_lut "$MODDIR/payload/meishe_lut" "$MODDIR/merged/meishe_lut" "$GR_LUTS" "$POP_LUTS"
    fi
    if x10_on x10_pop; then
        BT_EXTRA=$MODDIR/merged/basictone_extra
        rm -rf "$BT_EXTRA"
        mkdir -p "$BT_EXTRA/setting_Retro"
        cp -a "$X10_PAYLOAD/setting_Retro"/. "$BT_EXTRA/setting_Retro"/
        x10_bind_merged_dir $X10_ODM/etc/camera/basictone "$BT_EXTRA" "$MODDIR/merged/basictone"
    fi
}

# post-mount part: the patched libAlgoInterface, only over the exact stock library it was patched from.
x10_mount_lib() {
    x10_module_off && return 0
    x10_needs_lib || return 0
    SOURCE=$MODDIR/x10pm/lib64/libAlgoInterface.so
    TARGET=$X10_ODM/lib64/libAlgoInterface.so
    STOCK_MD5=bf6e4895134819d1513ca28ce9dad15d  # PMX110_17.0.1.204(CN01); x10pm/lib64/libAlgoInterface.so.stock_md5 overrides
    [ -f "$SOURCE.stock_md5" ] && STOCK_MD5=$(head -c 32 "$SOURCE.stock_md5")
    if [ -f "$MODDIR/disable_x10pm_lib" ]; then x10_log "libAlgoInterface disabled (disable_x10pm_lib)"; return 0; fi
    if [ ! -f "$SOURCE" ] || [ ! -f "$TARGET" ]; then x10_log "libAlgoInterface not shipped or no target"; return 0; fi
    if x10_mounted "$TARGET"; then umount -l "$TARGET" >> "$X10_LOG" 2>&1 || true; fi
    HAVE=$(md5sum "$TARGET" | cut -d ' ' -f 1)
    if [ "$HAVE" != "$STOCK_MD5" ]; then
        x10_log "stock libAlgoInterface md5 $HAVE != $STOCK_MD5: not bound"
        return 0
    fi
    CONTEXT=$(ls -Z "$TARGET" | awk '{print $1}')
    case "$CONTEXT" in u:object_r:*) ;; *) CONTEXT=u:object_r:same_process_hal_file:s0 ;; esac
    x10_bind "$SOURCE" "$TARGET" "$CONTEXT"
}

# ---------------------------------------------------------------- camera / gallery side (service.sh, apply)
x10_pref_set() {
    if grep -q "name=\"$1\"" "$X10_PREF"; then
        sed -i "s#<string name=\"$1\">[^<]*</string>#<string name=\"$1\">$2</string>#" "$X10_PREF"
    else
        sed -i "/<\/map>/i\    <string name=\"$1\">$2</string>" "$X10_PREF"
    fi
}

x10_pref_del() {
    [ -f "$X10_PREF" ] && sed -i "/<string name=\"$1\">/d" "$X10_PREF"
}

# Camera override keys for the switches that are on; every other module key removed. Creates the override file
# only when there is something to write.
x10_app_prefs() {
    [ -d "$X10_APP" ] || return 0
    APP_UID=$(stat -c %u "$X10_APP")
    WANT=
    if ! x10_module_off; then
        x10_on x10_gr && WANT="$WANT gr"
        x10_on x10_pop && WANT="$WANT pop"
        x10_on x10_tilt && WANT="$WANT tilt"
        x10_on x10_food && WANT="$WANT food"
        x10_on x10_portrait6x && WANT="$WANT p6x"
    fi
    if [ ! -f "$X10_PREF" ]; then
        [ -n "$WANT" ] || return 0
        mkdir -p "${X10_PREF%/*}"
        chown "$APP_UID:$APP_UID" "${X10_PREF%/*}"
        chmod 0770 "${X10_PREF%/*}"
        printf '%s\n' '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>' '<map>' '</map>' > "$X10_PREF"
    fi
    for KEY in $X10_APP_KEYS; do x10_pref_del "$KEY"; done
    case " $WANT " in *" gr "*)
        x10_pref_set com.oplus.gr.mode.support 1
        x10_pref_set com.oplus.available.gr.mode.zoomvalues '0.6(13),1(24),2(47),3(70),6(140)'
        x10_pref_set com.oplus.gr.mode.marked.zoomvalues '1.1666667(28),1.6666667(40)'
        ;;
    esac
    CAPTURE=$X10_STOCK_CAPTURE_HDR
    PREVIEW=$X10_STOCK_PREVIEW_HDR
    case " $WANT " in *" gr "*) CAPTURE="$CAPTURE,gr"; PREVIEW="$PREVIEW,gr" ;; esac
    case " $WANT " in *" pop "*) CAPTURE="$CAPTURE,retroCamera" ;; esac
    case " $WANT " in *" food "*) CAPTURE="$CAPTURE,fineFood"; PREVIEW="$PREVIEW,fineFood" ;; esac
    [ "$CAPTURE" != "$X10_STOCK_CAPTURE_HDR" ] && x10_pref_set com.oplus.camera.capture.hdr.cap.mode.value "$CAPTURE"
    [ "$PREVIEW" != "$X10_STOCK_PREVIEW_HDR" ] && x10_pref_set com.oplus.camera.preview.hdr.cap.mode.value "$PREVIEW"
    case " $WANT " in *" pop "*) x10_pref_set com.oplus.feature.retro.camera.support 1 ;; esac
    case " $WANT " in *" tilt "*) x10_pref_set com.oplus.feature.tilt.shift.photo.support 1 ;; esac
    case " $WANT " in *" food "*) x10_pref_set com.oplus.feature.fine.food.mode.support 1 ;; esac
    case " $WANT " in *" p6x "*)
        x10_pref_set com.oplus.portrait.max.zoom.value 6
        x10_pref_set com.oplus.available.none.sat.portrait.all.zoomvalues '1(24),1.47(35),2(47),3(70),3.64(85),6(140)'
        ;;
    esac
    chown "$APP_UID:$APP_UID" "$X10_PREF"
    chmod 0660 "$X10_PREF"
    restorecon "$X10_PREF" 2>/dev/null || true
    x10_log "camera overrides:${WANT:- none}"
}

# The camera reopens its last mode: a module mode whose switch is now off reopens as the photo mode ("common"),
# otherwise the stock camera would start in a mode it has no configuration for.
x10_mode_pref() {
    for FILE in "$X10_APP"/shared_prefs/*.xml; do
        [ -f "$FILE" ] && grep -q 'name="pref_camera_mode_key"' "$FILE" || continue
        for PAIR in gr:x10_gr retroCamera:x10_pop tiltShift:x10_tilt fineFood:x10_food; do
            MODE=${PAIR%%:*}
            if x10_module_off || ! x10_on "${PAIR#*:}"; then
                if grep -q "<string name=\"pref_camera_mode_key\">$MODE</string>" "$FILE"; then
                    sed -i "s#<string name=\"pref_camera_mode_key\">$MODE</string>#<string name=\"pref_camera_mode_key\">common</string>#" "$FILE"
                    x10_log "remembered camera mode $MODE -> common ($FILE)"
                fi
            fi
        done
    done
}

# mode_data.db is built once from the support flags: drop it when the tilt-shift / food modes change (and when a
# restore leaves rows of them behind), so the camera rebuilds it. The camera must not run meanwhile.
x10_mode_db() {
    DB=$X10_APP/databases/mode_data.db
    STATE=
    if ! x10_module_off; then
        x10_on x10_tilt && STATE="${STATE}tilt+"
        x10_on x10_food && STATE="${STATE}food+"
    fi
    STATE=${STATE:-none}
    LAST=$(cat "$X10_STATE" 2>/dev/null)
    DROP=0
    if [ -f "$DB" ] && [ "$STATE" != "$LAST" ]; then
        if [ -n "$LAST" ]; then
            DROP=1
        else
            # First run of this version (no state yet): drop only when the db disagrees with the switches, e.g.
            # rows of the stage-2 module (it always added both modes) or a switch on with no row.
            for MODE in tilt:tiltShift food:fineFood; do
                HAS=0
                grep -aq "${MODE#*:}" "$DB" && HAS=1
                WANTED=0
                case "$STATE" in *"${MODE%%:*}+"*) WANTED=1 ;; esac
                [ "$HAS" != "$WANTED" ] && DROP=1
            done
        fi
    fi
    if [ "$DROP" = 1 ]; then
        am force-stop com.oplus.camera
        rm -f "$DB" "$DB-journal" "$DB-wal" "$DB-shm"
        x10_log "mode_data.db dropped (modes '${LAST:-unknown}' -> '$STATE')"
    fi
    echo "$STATE" > "$X10_STATE"
    rm -f "$MODDIR/tilt_db_reset" "$MODDIR/food_db_reset"
}

x10_fix_owner() {
    chown -R "$2:$2" "$1"
    find "$1" -type d -exec chmod 0771 {} \;
    find "$1" -type f -exec chmod 0644 {} \;
    restorecon -R "$1" 2>/dev/null || true
}

# Files staged into the camera / gallery data for the switches that are on; the others' files removed.
x10_app_files() {
    [ -d "$X10_APP" ] || return 0
    APP_UID=$(stat -c %u "$X10_APP")
    OFF=0
    x10_module_off && OFF=1
    on() { [ "$OFF" = 0 ] && x10_on "$1"; }
    # POP: retro settings, Meishe LUTs (also the module filter LUTs the native remap serves), POP resources.
    POP_DIR=$X10_APP/files/pop_port
    PLD_APP=$X10_APP/files/odm/etc/camera/pld_watermark
    if on x10_pop || on x10_gr || on x10_filters || on x10_master_filter; then
        mkdir -p "$POP_DIR/meishe_lut"
        cp -f "$MODDIR/payload/meishe_lut/"* "$POP_DIR/meishe_lut/"
        # GR filter LUTs (the native LUT remap serves /odm/etc/camera/meishe_lut reads from this copy).
        for NAME in $(ls "$X10_PAYLOAD/meishe_lut_gr" 2>/dev/null); do
            if on x10_gr; then cp -f "$X10_PAYLOAD/meishe_lut_gr/$NAME" "$POP_DIR/meishe_lut/$NAME"; else rm -f "$POP_DIR/meishe_lut/$NAME"; fi
        done
        # POP fisheye mask asset (fisheyelayer.rgba.bin).
        for NAME in $(ls "$X10_PAYLOAD/meishe_lut_pop" 2>/dev/null); do
            if on x10_pop; then cp -f "$X10_PAYLOAD/meishe_lut_pop/$NAME" "$POP_DIR/meishe_lut/$NAME"; else rm -f "$POP_DIR/meishe_lut/$NAME"; fi
        done
    else
        rm -rf "$POP_DIR/meishe_lut"
    fi
    if on x10_pop; then
        mkdir -p "$POP_DIR/setting_Retro" "$POP_DIR/pld_watermark" "$POP_DIR/apk_resources" "$PLD_APP"
        cp -f "$X10_PAYLOAD/setting_Retro/"* "$POP_DIR/setting_Retro/"
        cp -a "$MODDIR/payload/pld_watermark/." "$POP_DIR/pld_watermark/"
        cp -a "$MODDIR/payload/pld_watermark/." "$PLD_APP/"
        cp -a "$MODDIR/payload/apk_resources/." "$POP_DIR/apk_resources/"
        x10_fix_owner "$X10_APP/files/odm" "$APP_UID"
    else
        rm -rf "$POP_DIR/setting_Retro" "$POP_DIR/pld_watermark" "$POP_DIR/apk_resources"
        for NAME in $(ls "$MODDIR/payload/pld_watermark" 2>/dev/null); do rm -rf "$PLD_APP/$NAME"; done
    fi
    if [ -d "$POP_DIR" ]; then
        rmdir "$POP_DIR" 2>/dev/null || x10_fix_owner "$POP_DIR" "$APP_UID"
    fi
    # GR: its LMT tree (stock LMT names + the GR SC / CWCM tables), watermark styles in the camera.
    OUT=$X10_APP/files/ricoh_gr
    CAM_ML=$X10_APP/files/mode_limit_watermark
    if on x10_gr; then
        mkdir -p "$OUT/lmt"
        for ORIGINAL in $X10_ODM/etc/camera/basictone/lmt/*; do
            NAME=${ORIGINAL##*/}
            case "$NAME" in
                LMTPhotoLut*)
                    # X10PM captures read LMTPhotoLut0..3 (LMTLutNum 4) from the LMT directory GR redirects to.
                    [ -L "$OUT/lmt/$NAME" ] && rm "$OUT/lmt/$NAME"
                    cp "$ORIGINAL" "$OUT/lmt/$NAME"
                    ;;
                SCLut*) ;;
                SC16*|SC32*|CWCM*) cp "$MODDIR/payload/gr_adjustment_lmt/$NAME" "$OUT/lmt/$NAME" 2>/dev/null ;;
                *)
                    [ -L "$OUT/lmt/$NAME" ] && rm "$OUT/lmt/$NAME"
                    if [ -d "$ORIGINAL" ]; then
                        mkdir -p "$OUT/lmt/$NAME"
                        cp -R "$ORIGINAL/." "$OUT/lmt/$NAME/"
                    else
                        cp "$ORIGINAL" "$OUT/lmt/$NAME"
                    fi
                    ;;
            esac
        done
        x10_fix_owner "$OUT" "$APP_UID"
        mkdir -p "$CAM_ML"
        for i in 1 2 3 4 5; do
            JSON="$MODDIR/payload/watermark_master_styles/gr_style_$i.json"
            [ -f "$JSON" ] || continue
            mkdir -p "$CAM_ML/gr_style_$i"
            cp -f "$JSON" "$CAM_ML/gr_style_$i/gr_style_$i.json"
            cp -f "$JSON" "$CAM_ML/gr_style_$i.json"
            [ -d "$MODDIR/payload/watermark_drawables" ] && cp -f "$MODDIR/payload/watermark_drawables/"*.webp "$CAM_ML/gr_style_$i/" 2>/dev/null
        done
        chown -R "$APP_UID:$APP_UID" "$CAM_ML"
        find "$CAM_ML" -type f -exec chmod 0644 {} \;
        find "$CAM_ML" -type d -exec chmod 0755 {} \;
        restorecon -R "$CAM_ML" 2>/dev/null || true
        # GR watermark fonts the gallery already downloaded (see service.sh on X9U).
        GALLERY_FONTS=$X10_GALLERY/files/watermark_master/materia
        mkdir -p "$X10_APP/files/jiege/fonts"
        for FONT in GilroySemiBold.otf FZLTZCHK.TTF; do
            [ -f "$GALLERY_FONTS/$FONT" ] && ! cmp -s "$GALLERY_FONTS/$FONT" "$X10_APP/files/jiege/fonts/$FONT" && cp "$GALLERY_FONTS/$FONT" "$X10_APP/files/jiege/fonts/$FONT"
        done
    else
        rm -rf "$OUT"
        rm -rf "$CAM_ML"/gr_style_*
    fi
    # Master colour engine data; the baked tables are dropped when the module changes, the selected look stays.
    MASTER_COLOR=$X10_APP/files/jiege/mastercolor
    if on x10_master_color; then
        STAMP=$(grep '^versionCode=' "$MODDIR/module.prop")
        if [ "$(cat "$MASTER_COLOR/stamp" 2>/dev/null)" != "$STAMP" ] || ! cmp -s "$MODDIR/payload/master_color/hncs_engine.bin" "$MASTER_COLOR/hncs_engine.bin" || ! cmp -s "$MODDIR/payload/master_color/scene.bin" "$MASTER_COLOR/scene.bin" || ! diff -rq "$MODDIR/payload/master_color/looks" "$MASTER_COLOR/looks" >/dev/null 2>&1; then
            LOOK=$(cat "$MASTER_COLOR/look" 2>/dev/null)
            rm -rf "$MASTER_COLOR"
            mkdir -p "$MASTER_COLOR"
            cp "$MODDIR/payload/master_color/hncs_engine.bin" "$MODDIR/payload/master_color/scene.bin" "$MASTER_COLOR/"
            cp -r "$MODDIR/payload/master_color/looks" "$MASTER_COLOR/looks"
            echo "$STAMP" > "$MASTER_COLOR/stamp"
            [ -n "$LOOK" ] && echo "$LOOK" > "$MASTER_COLOR/look"
        fi
        mkdir -p "$MASTER_COLOR/live"
    fi
    # 25MP: the relaxed config copies (the hook adds the "enabled" marker while its setting is on).
    UNLOCK_DIR=$X10_APP/files/jiege/unlock25mp
    if on x10_unlock25mp; then
        mkdir -p "$UNLOCK_DIR"
        rm -f "$UNLOCK_DIR"/live50* "$UNLOCK_DIR"/lighthouse*
        cp -f "$X10_PAYLOAD/unlock25mp/oplus_camera_aps_config" "$UNLOCK_DIR/"
        # The decision copy replaces the bound decision file, so it carries the POP edits only with POP on.
        if on x10_pop; then
            cp -f "$X10_PAYLOAD/unlock25mp/oplus_camera_preview_decision_config.json.pop" "$UNLOCK_DIR/oplus_camera_preview_decision_config.json"
        else
            cp -f "$X10_PAYLOAD/unlock25mp/oplus_camera_preview_decision_config.json" "$UNLOCK_DIR/oplus_camera_preview_decision_config.json"
        fi
    else
        rm -rf "$UNLOCK_DIR"
    fi
    # 200MP face gate: not ported to X10PM.
    rm -rf "$X10_APP/files/jiege/face200m"
    [ -d "$X10_APP/files/jiege" ] && x10_fix_owner "$X10_APP/files/jiege" "$APP_UID"
    chown "$APP_UID:$APP_UID" "$X10_APP/files" 2>/dev/null
    chmod 0770 "$X10_APP/files" 2>/dev/null
}

# Gallery: GR support flag and GR watermark styles. WAIT=1 waits for the gallery's preferences (boot).
x10_gallery_files() {
    [ -d "$X10_GALLERY" ] || return 0
    GALLERY_UID=$(stat -c %u "$X10_GALLERY")
    PREF=$X10_GALLERY/shared_prefs/business_featureSwitch_config.xml
    STYLE_OUT=$X10_GALLERY/files/ricoh_gr_styles
    if x10_on x10_gr && ! x10_module_off; then
        N=0
        while [ "${1:-0}" = 1 ] && [ ! -f "$PREF" ] && [ "$N" -lt 120 ]; do sleep 1; N=$((N + 1)); done
        if [ -f "$PREF" ]; then
            if grep -q 'name="business_featureSwitch_is_camera_gr_supported"' "$PREF"; then
                sed -i 's/name="business_featureSwitch_is_camera_gr_supported" value="false"/name="business_featureSwitch_is_camera_gr_supported" value="true"/' "$PREF"
            else
                sed -i '/<\/map>/i\    <boolean name="business_featureSwitch_is_camera_gr_supported" value="true" />' "$PREF"
            fi
            chown "$GALLERY_UID:$GALLERY_UID" "$PREF"
            chmod 0660 "$PREF"
            restorecon "$PREF" 2>/dev/null || true
        fi
        mkdir -p "$STYLE_OUT"
        cp "$MODDIR/payload/watermark_master_styles/"*.json "$STYLE_OUT/"
        [ -d "$MODDIR/payload/watermark_drawables" ] && cp "$MODDIR/payload/watermark_drawables/"*.webp "$STYLE_OUT/" 2>/dev/null
        chown -R "$GALLERY_UID:$GALLERY_UID" "$STYLE_OUT"
        chmod 0644 "$STYLE_OUT"/*
        restorecon -R "$STYLE_OUT" 2>/dev/null || true
    else
        # The stock X10PM gallery has no GR flag: the module's line goes (the gallery falls back to its default).
        [ -f "$PREF" ] && sed -i '/name="business_featureSwitch_is_camera_gr_supported"/d' "$PREF"
        rm -rf "$STYLE_OUT"
    fi
    rm -rf "$X10_GALLERY/files/jiege_ipu"  # X9U palette SDK copy; never used on X10PM
}

# Runs the rest in the init (global) mount namespace, where camerahalserver lives and our binds belong.
# Usage: x10_global_ns "$0" "$@" at the top of an entry script; returns when already there.
x10_global_ns() {
    SELF=$1
    shift
    if [ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ] && [ -z "$X10_IN_GLOBAL_NS" ]; then
        export X10_IN_GLOBAL_NS=1
        exec nsenter -t 1 -m -- /system/bin/sh "$SELF" "$@"
    fi
}

x10_restart_camera() {
    am force-stop com.oplus.camera 2>/dev/null
    killall camerahalserver com.oplus.camera 2>/dev/null || {
        pkill -f camerahalserver 2>/dev/null
        pkill -f com.oplus.camera 2>/dev/null
    }
    x10_log "camera and camerahalserver restarted"
}

# Applies the switches now (settings app 应用, action button): unmount, mount what is on, sync the camera and
# gallery files, restart the camera HAL and app.
x10_apply() {
    x10_stock_flag 0
    x10_log "apply: $(tr '\n' ' ' < "$X10_CONF" 2>/dev/null)"
    am force-stop com.oplus.camera 2>/dev/null
    x10_umount_all
    x10_mount_etc
    x10_mount_lib
    x10_mode_db
    x10_app_prefs
    x10_mode_pref
    x10_app_files
    x10_gallery_files 0
    am force-stop com.coloros.gallery3d 2>/dev/null
    x10_restart_camera
}

# Back to the stock camera without a reboot: every bind released, every camera / gallery override and staged
# file of the module removed (user content such as imported LUTs and the chosen looks stays). Sets the
# x10pm_stock flag, so boots stay stock too until 应用 (x10_apply) or the action button clears it; the switches
# are kept for that. CLEAR=1 (uninstall) also drops the switches.
x10_restore() {
    x10_log "restore stock (clear=${1:-0})"
    x10_stock_flag 1
    am force-stop com.oplus.camera 2>/dev/null
    x10_umount_all
    x10_mode_db
    x10_app_prefs
    x10_mode_pref
    x10_app_files
    x10_gallery_files 0
    rm -rf "$MODDIR/merged"
    rm -f "$X10_APP/files/jiege/x10pm_gates"
    [ "${1:-0}" = 1 ] && rm -f "$X10_CONF" "$X10_STATE"
    am force-stop com.coloros.gallery3d 2>/dev/null
    x10_restart_camera
}

# Writes the restore flag the boot scripts honour: with it, nothing is mounted or staged at boot.
x10_stock_flag() {
    if [ "$1" = 1 ]; then touch "$MODDIR/x10pm_stock"; else rm -f "$MODDIR/x10pm_stock"; fi
}
