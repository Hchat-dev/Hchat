package h.Hchat.ui.miuix

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.items.voicepanel.VoicePanelLibrary
import h.Hchat.hooks.items.voicepanel.VoicePanelSettings as Settings
import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.utils.HLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class VoiceTool(val title: String) {
    RECORD("录制语音"), TTS("文本转语音"), IMPORT("导入音频"), TRIM("音频裁剪");

    companion object {
        fun ordered(prefs: SharedPreferences): List<VoiceTool> {
            val names = prefs.getString(Settings.TOOLS, null).orEmpty().split(',')
            return (names.mapNotNull { name -> entries.find { it.name == name } } + entries).distinct()
        }
    }
}

@Composable
internal fun VoicePanelSettingsPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val prefs = remember { Settings.preferences(context) }
    var enabled by remember { mutableStateOf(Settings.enabled(context)) }
    var managing by remember { mutableStateOf(false) }
    val account = WeChatApis.account()?.selfWxId().orEmpty()
    val library = remember(account) { VoicePanelLibrary(context, account) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val tabs = rememberSettingsTabs("基础设置", "外观", "面板管理")
    val activity = context as? Activity
    SettingsRouteTransition(managing, label = "VoicePanelSettings", depthOf = { if (it) 1 else 0 }) { manager ->
        val scroll = MiuixScrollBehavior()
        val title = if (manager) "语音包管理" else provider.title()
        PageScaffold(
            title = title, largeTitle = title, scrollBehavior = scroll,
            bottomBar = { if (!manager) BottomActionBar("返回", onBack) }
        ) { padding ->
            if (manager && activity != null) {
                Box(Modifier.fillMaxSize().padding(padding).padding(horizontal = 14.dp)) {
                    VoicePackManager(activity, library) { managing = false }
                }
                return@PageScaffold
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
                state = if (enabled) tabs.listState else list,
                contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 84.dp)
            ) {
                item {
                    SettingsCard {
                        SwitchRow(enabled, "启用语音面板", "长按聊天输入框左侧的语音键打开面板") {
                            prefs.edit().putBoolean(Settings.ENABLE, it).apply()
                            enabled = it
                        }
                    }
                }
                if (!enabled) return@LazyColumn
                item { SettingsTabRow(tabs, Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) }
                when (tabs.selectedIndex) {
                    0 -> item { SettingsCard {
                        var hold by remember { mutableStateOf(Settings.holdMs(context).toString()) }
                        PopupChoiceRow("长按触发时间", "", listOf(300, 400, 500, 600, 800, 1000).map {
                            PopupChoice("$it 毫秒", it.toString())
                        }, hold, {
                            hold = it
                            prefs.edit().putInt(Settings.HOLD, it.toInt()).apply()
                        })
                        SwitchRow(prefs, Settings.HAPTIC, "触发震动", "", true)
                        var direct by remember { mutableStateOf(prefs.getBoolean(Settings.DIRECT, false)) }
                        PopupChoiceRow("发送方式", "用于语音列表，录音和合成仍需确认",
                            listOf(PopupChoice("试听后发送", "false"), PopupChoice("点击直接发送", "true")),
                            direct.toString(), {
                                direct = it.toBoolean()
                                prefs.edit().putBoolean(Settings.DIRECT, direct).apply()
                            })
                        SwitchRow(prefs, Settings.CLOSE, "发送后自动收起", "", false)
                        SwitchRow(prefs, Settings.REMEMBER, "记住上次打开的标签", "", true)
                    } }
                    1 -> item { SettingsCard {
                        var height by remember { mutableStateOf(prefs.getInt(Settings.HEIGHT, 0).toString()) }
                        PopupChoiceRow("面板高度", "", listOf(PopupChoice("自动", "0"), PopupChoice("紧凑", "1"),
                            PopupChoice("较高", "2")), height, {
                            height = it
                            prefs.edit().putInt(Settings.HEIGHT, it.toInt()).apply()
                        })
                        SwitchRow(prefs, Settings.GLASS, "液态玻璃效果", "", false)
                        SwitchRow(prefs, Settings.DURATION, "显示语音时长", "", true)
                        SwitchRow(prefs, Settings.WAVEFORM, "显示语音波形", "试听时显示短语音波形", true)
                    } }
                    else -> {
                        item { SettingsCard {
                            ActionRow("语音包管理", "新建、整理、批量导入或导出语音包") {
                                if (activity != null && account.isNotBlank()) managing = true
                                else Toast.makeText(context, "请先登录微信", Toast.LENGTH_SHORT).show()
                            }
                            ActionRow("清空最近使用", "仅清除面板中的最近发送记录") {
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { library.clearRecent() }
                                        Toast.makeText(context, "最近使用已清空", Toast.LENGTH_SHORT).show()
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Exception) {
                                        HLog.e("[Hchat:VoicePanel] 清空最近使用失败", error)
                                        Toast.makeText(context, "清空失败", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        } }
                        item { SmallTitle(text = "快捷工具排序与显示") }
                        item { VoiceToolSettings(prefs) }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceToolSettings(prefs: SharedPreferences) {
    var tools by remember { mutableStateOf(VoiceTool.ordered(prefs)) }
    var hidden by remember { mutableStateOf(prefs.getStringSet(Settings.HIDDEN, emptySet()).orEmpty()) }
    SettingsCard {
        tools.forEachIndexed { index, tool ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tool.title, modifier = Modifier.weight(1f))
                if (index > 0) {
                    Text("上移", color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.clickable {
                            tools = tools.toMutableList().apply { add(index - 1, removeAt(index)) }
                            prefs.edit().putString(Settings.TOOLS, tools.joinToString(",") { it.name }).apply()
                        }.padding(8.dp))
                }
                Switch(checked = tool.name !in hidden, onCheckedChange = { show ->
                    hidden = if (show) hidden - tool.name else hidden + tool.name
                    prefs.edit().putStringSet(Settings.HIDDEN, hidden).apply()
                })
            }
        }
    }
}
