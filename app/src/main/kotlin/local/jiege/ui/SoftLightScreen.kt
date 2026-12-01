package local.jiege.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import local.jiege.settings.ModuleSettings
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

private val LEVELS = listOf(
    Triple(ModuleSettings.SOFT_LIGHT_WEAK_HDF, "弱", "HDF"),
    Triple(ModuleSettings.SOFT_LIGHT_MEDIUM_BLACK_MIST, "中", "1/4 黑柔"),
    Triple(ModuleSettings.SOFT_LIGHT_STRONG_WHITE_MIST, "强", "白柔"),
)

private val XPAN_CLEAN = listOf(
    ModuleSettings.XPAN_CLEAN_SMALL_MASK to "关闭小取景框的遮罩",
    ModuleSettings.XPAN_CLEAN_LARGE_MASK to "关闭大取景框的遮罩",
    ModuleSettings.XPAN_CLEAN_ANIMATION to "关闭显影动画",
)

private val FILTER_PANEL_MODES = listOf(
    ModuleSettings.FILTER_PANEL_TAP_STRIP to "单击直出滤镜条",
    ModuleSettings.FILTER_PANEL_SWIPE_UP to "上滑",
    ModuleSettings.FILTER_PANEL_LONG_PRESS to "长按",
    ModuleSettings.FILTER_PANEL_NONE to "无",
)

/** 拍摄 tab section: filter strip gesture, physical soft light, and physical Portra 400 emulation. */
internal fun LazyListScope.softLightItems(store: SettingsStore, cardModifier: Modifier, onOpen: () -> Unit) {
    item(key = "filter_optics") {
        val replaced = LEVELS.filter { store.get(it.first) }.joinToString("，") { "${it.second}挡为${it.third}" }
        var trigger by remember { mutableStateOf(store.getInt(ModuleSettings.FILTER_PANEL_TRIGGER)) }
        val selectedIndex = FILTER_PANEL_MODES.indexOfFirst { it.first == trigger }.let { if (it >= 0) it else 0 }
        SmallTitle(text = "滤镜与光学模拟")
        Card(modifier = cardModifier) {
            WindowDropdownPreference(
                items = FILTER_PANEL_MODES.map { it.second },
                selectedIndex = selectedIndex,
                title = "快速滤镜条触发方式",
                summary = if (trigger == ModuleSettings.FILTER_PANEL_TAP_STRIP) "单击滤镜入口直接出横条，长按可直达调色盘或大师调参" else null,
            ) { index ->
                val mode = FILTER_PANEL_MODES[index].first
                trigger = mode
                store.setInt(ModuleSettings.FILTER_PANEL_TRIGGER, mode)
            }
            SettingSwitch(
                store = store,
                key = ModuleSettings.FILTER_STRIP_CATEGORIES,
                title = "滤镜条分组快跳栏",
                summary = "在实时滤镜条上方显示分类快捷跳转胶囊",
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.FILTER_STRIP_TAP_CENTER_TUNE,
                title = "再点居中缩略图进调参",
                summary = "在实时滤镜条中再次点击当前滤镜直达调色盘或大师调参",
            )
            BasicComponent(
                title = "大师物理柔光",
                summary = replaced.ifEmpty { "未启用" },
                endActions = { Icon(imageVector = MiuixIcons.Basic.ArrowRight, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) },
                onClick = onOpen,
            )
            SettingSwitch(store = store, key = ModuleSettings.MASTER_PORTRA_PHYSICAL, title = "和光物理胶片",
                summary = "按柯达实测锐度模拟 Portra 400 的散射、光晕和边缘，仅成片")
        }
    }
}

/** 拍摄 tab section: XPAN viewfinder / developing photo and 4K/60fps video filter. */
internal fun LazyListScope.xpanAndVideoItems(store: SettingsStore, cardModifier: Modifier, onOpenXpanClean: () -> Unit) {
    item(key = "xpan_video") {
        val cleaned = XPAN_CLEAN.filter { store.get(it.first) }.joinToString("，") { it.second.removePrefix("关闭") }
        SmallTitle(text = "XPAN 与视频")
        Card(modifier = cardModifier) {
            SettingSwitch(store = store, key = ModuleSettings.XPAN_DEVELOPING_LIVE, title = "XPAN 显影实况",
                summary = "XPAN 照片存为实况，播放负片显影动画")
            BasicComponent(
                title = "XPan 取景净化",
                summary = if (cleaned.isEmpty()) "未启用" else "已关闭$cleaned",
                endActions = { Icon(imageVector = MiuixIcons.Basic.ArrowRight, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) },
                onClick = onOpenXpanClean,
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.VIDEO_FILTER_HIGH_SPEC,
                title = "4K / 60fps 视频滤镜",
                summary = "普通视频在 4K、60fps 下保留滤镜，不回退到 1080p30",
            )
        }
    }
}

/** The physical soft light page: each stock soft light level can be replaced on its own. */
@Composable
internal fun SoftLightScreen(padding: PaddingValues, nestedScroll: NestedScrollConnection, store: SettingsStore) {
    val cardModifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)
    LazyColumn(
        modifier = Modifier.fillMaxSize().overScrollVertical().nestedScroll(nestedScroll),
        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
    ) {
        item(key = "levels") {
            Card(modifier = cardModifier) {
                for ((key, level, filter) in LEVELS) {
                    SettingSwitch(store = store, key = key, title = "${level}挡换成${filter}模拟")
                }
            }
        }
        item(key = "fusion") {
            Card(modifier = cardModifier) {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.SOFT_LIGHT_NO_LOCAL_CONTRAST,
                    title = "关闭对比度增强",
                    summary = "获得更贴近物理的效果，但丢失部分通透度",
                )
            }
        }
    }
}

/** XPan 取景净化: the small (framed) and large (full screen) viewfinder masks and the developing animation. */
@Composable
internal fun XpanCleanScreen(padding: PaddingValues, nestedScroll: NestedScrollConnection, store: SettingsStore) {
    val cardModifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)
    LazyColumn(
        modifier = Modifier.fillMaxSize().overScrollVertical().nestedScroll(nestedScroll),
        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
    ) {
        item(key = "parts") {
            Card(modifier = cardModifier) {
                for ((key, title) in XPAN_CLEAN) {
                    SettingSwitch(store = store, key = key, title = title)
                }
            }
        }
    }
}
