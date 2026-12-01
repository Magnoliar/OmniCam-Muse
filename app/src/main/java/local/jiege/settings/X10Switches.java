package local.jiege.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Find X10 Pro Max feature switches: the catalog the settings app shows (Chinese labels) and the hooks / KSU scripts
 * follow. Every switch is off by default; with all of them off the camera, the gallery and system_server get no hook
 * and the KSU module binds nothing (stock camera). Ignored on the Find X9 Ultra.
 *
 * root = true: the switch also changes what the KSU module binds or stages (module/x10pm/x10pm_lib.sh). The app
 * writes it to /data/adb/modules/<id>/x10pm_switches.conf and runs x10pm_apply.sh apply (re-bind, restart
 * camerahalserver and the camera), so no reboot is needed. The other switches apply when the camera (or the
 * gallery / the phone for system_server) restarts.
 */
public final class X10Switches {
    public static final class Switch {
        public final String key;
        public final String group;
        public final String title;
        public final String summary;
        public final boolean root;
        /** Known open problem on X10PM, shown in the app; null when none. */
        public final String warning;

        Switch(String key, String group, String title, String summary, boolean root, String warning) {
            this.key = key;
            this.group = group;
            this.title = title;
            this.summary = summary;
            this.root = root;
            this.warning = warning;
        }
    }

    public static final String GROUP_MODES = "新增模式（改相机配置）";
    public static final String GROUP_PHOTO = "拍照与画质";
    public static final String GROUP_FILTERS = "滤镜与大师模式";
    public static final String GROUP_MISC = "交互、声音与水印";
    public static final String GROUP_GALLERY = "相册";
    public static final String GROUP_DIAG = "诊断";

    public static final List<Switch> ALL;

    static {
        List<Switch> l = new ArrayList<>();
        l.add(new Switch(ModuleSettings.X10_GR, GROUP_MODES, "理光 GR 模式",
            "GR 模式配置、GR 色调与水印、GR 滤镜 LUT、相册 GR 标识", true,
            "已补 GR 黑白/硬调黑白/正片/负片 LUT（待上机验证）；RAW 开着时只存 DNG"));
        l.add(new Switch(ModuleSettings.X10_POP, GROUP_MODES, "POP 复古相机",
            "复古模式配置、POP 色调与 LUT、补丁算法库", true,
            "已改为向 HAL 报 photo_mode 以避开崩溃（待上机验证）；若进入仍崩溃请关闭并提交日志"));
        l.add(new Switch(ModuleSettings.X10_TILT, GROUP_MODES, "移轴模式",
            "移轴模式配置与拍照算法；改动后会重建相机模式列表", true,
            "请保持关闭：X10PM 没有移轴成片算法库 libCaptureBokeh.so，拍照必定崩溃（只有预览可用）"));
        l.add(new Switch(ModuleSettings.X10_FOOD, GROUP_MODES, "美食模式",
            "更多模式中的美食；改动后会重建相机模式列表", true, null));
        l.add(new Switch(ModuleSettings.X10_PORTRAIT6X, GROUP_MODES, "人像 6x（140mm）",
            "人像最大变焦 6x，焦段列表加 6(140)；6x 在长焦半身会话内裁切", true,
            "已修 6x 停流（不再请求第二颗长焦，待上机验证）"));
        l.add(new Switch(ModuleSettings.X10_UNLOCK25MP, GROUP_PHOTO, "普通拍照 25MP 放宽",
            "放宽 25MP 照度/ISO/温度门限（细项在“拍摄”页）", true, null));
        l.add(new Switch(ModuleSettings.X10_NATURAL, GROUP_PHOTO, "拍照模式自然化",
            "关闭 AI 细节/LCE、柔化（细项在“拍摄”页）", false, null));
        l.add(new Switch(ModuleSettings.X10_HIGH_PIXEL, GROUP_PHOTO, "哈苏超清滤镜与调色盘", null, false, null));
        l.add(new Switch(ModuleSettings.X10_SOFT_LIGHT, GROUP_PHOTO, "大师物理柔光", null, false, null));
        l.add(new Switch(ModuleSettings.X10_VIDEO_FILTER, GROUP_PHOTO, "4K / 60fps 视频滤镜", null, false, null));
        l.add(new Switch(ModuleSettings.X10_FILTERS, GROUP_FILTERS, "滤镜扩展与分组",
            "徕卡/富士/胶片等模块滤镜、滤镜分组、清透琥珀", true, null));
        l.add(new Switch(ModuleSettings.X10_FILTER_PANEL, GROUP_FILTERS, "快速滤镜面板", "上滑/长按拉起", false, null));
        l.add(new Switch(ModuleSettings.X10_MASTER_FILTER, GROUP_FILTERS, "大师滤镜补全",
            "胶片 LUT、霓虹、Portra 光晕、预设同步", true, null));
        l.add(new Switch(ModuleSettings.X10_MASTER_GRAIN, GROUP_FILTERS, "大师滤镜颗粒",
            "使用补丁算法库的颗粒开关", true, null));
        l.add(new Switch(ModuleSettings.X10_MASTER_COLOR, GROUP_FILTERS, "大师色彩", "大师模式色彩风格（HNCS/Lumix/胶片…）", true, null));
        l.add(new Switch(ModuleSettings.X10_MASTER_LUT, GROUP_FILTERS, "大师对比度与色彩槽", "对比度、Fx 蓝等", false, null));
        l.add(new Switch(ModuleSettings.X10_SHUTTER, GROUP_MISC, "快门声增强", "静音/震动出声、独立音量（含系统框架）", false, null));
        l.add(new Switch(ModuleSettings.X10_MODE_STATE, GROUP_MISC, "闪光灯/实况按模式记忆", null, false, null));
        l.add(new Switch(ModuleSettings.X10_KEY_LAUNCH, GROUP_MISC, "快捷键启动模式", null, false, null));
        l.add(new Switch(ModuleSettings.X10_WATERMARK, GROUP_MISC, "水印与机型伪装",
            "机型伪装、XPan 水印隔离、视频水印保护", false, null));
        l.add(new Switch(ModuleSettings.X10_XPAN, GROUP_MISC, "XPan 实况与取景净化", null, false, null));
        l.add(new Switch(ModuleSettings.X10_GALLERY_PALETTE, GROUP_GALLERY, "相册调色盘编辑", null, false, null));
        l.add(new Switch(ModuleSettings.X10_GALLERY_WATERMARK, GROUP_GALLERY, "相册水印系列解锁与批量水印", "含系统框架部分", false, null));
        l.add(new Switch(ModuleSettings.X10_GALLERY_ADDRESS, GROUP_GALLERY, "照片地址跳转地图", null, false, null));
        l.add(new Switch(ModuleSettings.X10_DIAG, GROUP_DIAG, "相机日志镜像与采集导出",
            "排查问题时开启；RAW/CCM/HDRT 导出细项见日志页", false, null));
        ALL = Collections.unmodifiableList(l);
    }

    private X10Switches() {}

    public static Switch find(String key) {
        for (Switch s : ALL) if (s.key.equals(key)) return s;
        return null;
    }
}
