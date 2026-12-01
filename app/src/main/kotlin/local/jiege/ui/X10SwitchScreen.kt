package local.jiege.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.jiege.settings.X10Switches
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

/**
 * Find X10 Pro Max: the KSU side of the feature switches. The switches are module settings (the hooks read them
 * through LSPosed) and are mirrored to /data/adb/modules/<id>/x10pm_switches.conf for the KSU scripts
 * (module/x10pm/x10pm_lib.sh), which bind only the files the switches need.
 */
internal object X10Root {
    private const val MODULE_ID = "ricoh_pop_x9u"

    /** The installed module directory (the one with the X10PM scripts), or null without root / module. */
    fun moduleDir(): String? {
        val out = rootCommand("for d in /data/adb/modules/$MODULE_ID /data/adb/modules/*; do [ -f \"\$d/x10pm/x10pm_apply.sh\" ] && { echo \"\$d\"; break; }; done")
        return out?.trim()?.lineSequence()?.firstOrNull()?.takeIf { it.startsWith("/data/adb/modules/") }
    }

    /** Writes the switches that are on to the module (and to a pending module update). False without root. */
    fun writeConf(store: SettingsStore): Boolean {
        val dir = moduleDir() ?: return false
        val text = X10Switches.ALL.filter { store.get(it.key) }.joinToString("") { "${it.key}=1\\n" }
        val update = dir.replace("/data/adb/modules/", "/data/adb/modules_update/")
        return rootCommand("printf '$text' > '$dir/x10pm_switches.conf' && chmod 0644 '$dir/x10pm_switches.conf'" +
            " && { [ -d '$update/x10pm' ] && cp -f '$dir/x10pm_switches.conf' '$update/'; true; }") != null
    }

    private fun run(action: String): String? {
        val dir = moduleDir() ?: return null
        return rootCommand("/system/bin/sh '$dir/x10pm/x10pm_apply.sh' $action 2>&1", 60)
    }

    /** Re-binds what the switches need and restarts camerahalserver and the camera; the script's status lines. */
    fun apply(store: SettingsStore): String? = if (writeConf(store)) run("apply") else null

    /** 还原原厂相机: releases every bind, removes the camera overrides, restarts the camera (stays stock at boot). */
    fun restore(): String? = run("restore")

    fun status(): String? = run("status")
}

/** 主页 entry on the Find X10 Pro Max. */
internal fun LazyListScope.x10SwitchEntry(store: SettingsStore, cardModifier: Modifier, onOpen: () -> Unit) {
    item(key = "x10_switches") {
        val count = X10Switches.ALL.count { store.get(it.key) }
        SmallTitle(text = "Find X10 Pro Max")
        Card(modifier = cardModifier) {
            BasicComponent(
                title = "功能开关",
                summary = if (count == 0) "全部关闭（原厂相机）" else "已开启 $count 项",
                endActions = { Icon(imageVector = MiuixIcons.Basic.ArrowRight, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) },
                onClick = onOpen,
            )
        }
    }
}

/** Every X10PM switch by group, with 应用 (root re-bind + restart) and 还原原厂相机. */
@Composable
internal fun X10SwitchScreen(padding: PaddingValues, nestedScroll: NestedScrollConnection, store: SettingsStore) {
    val cardModifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("正在读取模块状态") }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision) {
        status = withContext(Dispatchers.IO) { X10Root.status() } ?: "无法读取：需要 Root 授权，且已安装本模块"
    }
    fun runRoot(label: String, block: () -> String?) {
        busy = true
        scope.launch {
            val out = withContext(Dispatchers.IO) { block() }
            busy = false
            if (out == null) {
                Toast.makeText(context, "${label}失败：需要 Root 授权（KernelSU 中给本应用授权）", Toast.LENGTH_LONG).show()
            } else {
                pending = false
                Toast.makeText(context, "${label}完成，相机已重启", Toast.LENGTH_SHORT).show()
            }
            revision++
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().overScrollVertical().nestedScroll(nestedScroll),
        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
    ) {
        item(key = "actions") {
            Card(modifier = cardModifier) {
                BasicComponent(
                    title = if (pending) "有改动需要应用" else "模块状态",
                    summary = (if (pending) "带“需应用”的开关改动后，点“应用”重新挂载并重启相机，无需重启手机。\n" else "") + status,
                )
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    TextButton(
                        text = "应用",
                        enabled = !busy,
                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                        onClick = { runRoot("应用") { X10Root.apply(store) } },
                    )
                    TextButton(
                        text = "还原原厂相机",
                        enabled = !busy,
                        modifier = Modifier.weight(1f).padding(start = 6.dp),
                        onClick = { runRoot("还原") { X10Root.restore() } },
                    )
                }
            }
        }
        item(key = "note") {
            Card(modifier = cardModifier) {
                BasicComponent(
                    title = "说明",
                    summary = "所有开关默认关闭，全部关闭即保持原厂相机。重启或刷机覆盖后开关记忆仍保留；点“还原原厂相机”可一键卸下全部挂载并恢复原厂。",
                )
            }
        }
        for (group in X10Switches.ALL.map { it.group }.distinct()) {
            val groupSwitches = X10Switches.ALL.filter { it.group == group }
            val groupOn = groupSwitches.count { store.get(it.key) }
            item(key = "group_$group") {
                SmallTitle(text = "$group（已开 $groupOn/${groupSwitches.size}）")
                Card(modifier = cardModifier) {
                    Column {
                        for (sw in groupSwitches) {
                            var checked by remember(revision) { mutableStateOf(store.get(sw.key)) }
                            val lines = listOfNotNull(sw.summary, if (sw.root) "需应用" else "相机重启后生效", sw.warning)
                            SwitchPreference(
                                title = sw.title,
                                summary = lines.joinToString("\n"),
                                checked = checked,
                                onCheckedChange = {
                                    checked = it
                                    store.set(sw.key, it)
                                    if (sw.root) pending = true
                                    // The KSU scripts read the file at boot, so it is kept current on every change.
                                    scope.launch(Dispatchers.IO) { X10Root.writeConf(store) }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
