package h.Hchat.ui.miuix

import android.app.Activity
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.media.WeChatFavoriteItem
import h.Hchat.hooks.items.voicepanel.VoiceClip
import h.Hchat.hooks.items.voicepanel.VoicePack
import h.Hchat.hooks.items.voicepanel.VoicePanelLibrary
import h.Hchat.hooks.items.voicepanel.VoicePanelSettings as Settings
import h.Hchat.hooks.items.voicepanel.copyVoiceDocument
import h.Hchat.hooks.items.voicepanel.voiceFileDurationMs
import h.Hchat.utils.HLog
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class Studio(val mode: VoiceStudioMode, val input: File? = null)
private data class Manage(val packId: String?, val clipId: String?)
private data class Save(val file: File, val title: String)

@Composable
internal fun VoicePanel(
    activity: Activity,
    account: String,
    talker: String,
    source: File?,
    showing: () -> Boolean,
    close: () -> Unit
) {
    val prefs = remember { Settings.preferences(activity) }
    val panel = LocalView.current
    val scope = rememberCoroutineScope()
    val library = remember { VoicePanelLibrary(activity, account) }
    val tabs = remember {
        val initial = if (prefs.getBoolean(Settings.REMEMBER, true)) prefs.getInt(Settings.TAB, 0) else 0
        SettingsTabsState(listOf("最近", "语音包", "收藏", "本地"), initial.coerceIn(0, 3))
    }
    val temp = remember { File(activity.cacheDir, "voice-panel-" + UUID.randomUUID()) }
    var recent by remember { mutableStateOf(emptyList<VoiceClip>()) }
    var packs by remember { mutableStateOf(emptyList<VoicePack>()) }
    var local by remember { mutableStateOf<VoiceClip?>(null) }
    var playing by remember { mutableStateOf<VoiceClip?>(null) }
    var studio by remember { mutableStateOf<Studio?>(null) }
    var manager by remember { mutableStateOf<Manage?>(null) }
    var save by remember { mutableStateOf(source?.let { Save(it, "聊天语音") }) }
    var pending by remember { mutableStateOf("") }
    val busy = pending.isNotEmpty()
    fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    fun ready() = showing() && !activity.isDestroyed && !activity.isFinishing &&
        Settings.enabled(activity) && account == WeChatApis.account()?.selfWxId()

    fun runTask(label: String, action: suspend () -> Unit) {
        if (pending.isNotEmpty()) return
        if (!ready()) return close()
        pending = label
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                HLog.e("[Hchat:VoicePanel] $label 失败", error)
                if (showing()) toast(if (error is IllegalArgumentException || error is IllegalStateException)
                    error.message ?: "操作失败" else "操作失败，请检查音频或文件权限")
            } finally {
                pending = ""
            }
        }
    }

    fun refresh() = runTask("读取语音包") {
        val snapshot = withContext(Dispatchers.IO) { library.packs() to library.recent() }
        packs = snapshot.first
        recent = snapshot.second
    }

    suspend fun send(file: File, name: String) {
        playing = null
        val job = currentCoroutineContext()
        val recorded = withContext(Dispatchers.IO) {
            val duration = voiceFileDurationMs(file)
            require(duration in 1..Int.MAX_VALUE.toLong()) { "无法读取语音时长" }
            job.ensureActive()
            val sent = WeChatApis.media()?.voices()?.sendIf(talker, file.path, duration.toInt()) {
                job.isActive && ready() && panel.hasWindowFocus() &&
                    WeChatApis.currentActivity()?.currentActivity() === activity &&
                    talker.isNotBlank() && talker == WeChatApis.chatPage()?.currentTalker()
            }
            check(sent == true) { "语音发送失败，请检查当前会话和音频格式" }
            // 微信已接受发送，历史写入失败时不可再次提交。
            runCatching {
                library.recordRecent(file, name)
                library.recent()
            }.onFailure { HLog.e("[Hchat:VoicePanel] 保存最近使用失败", it) }.getOrNull()
        }
        if (recorded != null) recent = recorded
        toast(if (recorded != null) "语音已发送" else "语音已发送，保存最近使用失败")
        if (prefs.getBoolean(Settings.CLOSE, false)) close() else studio = null
    }

    fun useClip(clip: VoiceClip, submit: Boolean) {
        if (submit) runTask("发送语音") { send(clip.file, clip.name) }
        else playing = clip
    }

    fun useFavorite(item: WeChatFavoriteItem, submit: Boolean) {
        playing = null
        runTask("读取收藏语音") {
            val clip = withContext(Dispatchers.IO) {
                val file = WeChatApis.media()?.favorites()?.voiceFile(item.localId)
                    ?: error("收藏语音尚未下载，请稍后重试")
                VoiceClip(item.localId.toString(), item.displayTitle(), file, voiceFileDurationMs(file))
            }
            if (submit) send(clip.file, clip.name)
            else if (ready() && panel.hasWindowFocus()) playing = clip
        }
    }

    fun importAudio(trim: Boolean) {
        playing = null
        runTask("读取本地音频") {
            val uri = pickVoiceDocuments(activity, "*/*").firstOrNull() ?: return@runTask
            var staged: File? = null
            try {
                val clip = withContext(Dispatchers.IO) {
                    val name = queryDisplayName(activity, uri) ?: "本地语音"
                    val file = copyVoiceDocument(activity, uri, temp, name)
                    staged = file
                    val duration = voiceFileDurationMs(file)
                    require(duration > 0) { "请选择可播放的音频文件" }
                    VoiceClip(file.name, name, file, duration)
                }
                local?.file?.delete()
                local = clip
                staged = null
                tabs.selectedIndex = 3
                if (trim) studio = Studio(VoiceStudioMode.TRIM, clip.file)
            } finally {
                staged?.delete()
                temp.delete()
            }
        }
    }

    fun tool(selected: VoiceTool) {
        val current = playing
        playing = null
        when (selected) {
            VoiceTool.RECORD -> studio = Studio(VoiceStudioMode.RECORD)
            VoiceTool.TTS -> studio = Studio(VoiceStudioMode.TTS)
            VoiceTool.IMPORT -> importAudio(false)
            VoiceTool.TRIM -> if (current != null) studio = Studio(VoiceStudioMode.TRIM, current.file) else importAudio(true)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            local?.file?.delete()
            temp.delete()
        }
    }
    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(tabs.selectedIndex) {
        playing = null
        if (source == null && prefs.getBoolean(Settings.REMEMBER, true)) {
            prefs.edit().putInt(Settings.TAB, tabs.selectedIndex).apply()
        }
    }
    fun back() {
        when {
            save != null && source == null -> save = null
            studio != null && !busy -> studio = null
            else -> close()
        }
    }
    RegisterSettingsBackHandler(if (manager == null) ::back else null)

    Box(Modifier.fillMaxSize()) {
        val editor = studio
        val manage = manager
        val saving = save
        when {
            manage != null -> VoicePackManager(activity, library, manage.packId, manage.clipId) {
                manager = null
                refresh()
            }
            editor != null -> VoiceStudioPage(activity, editor.mode, editor.input, busy || saving != null,
                onSend = { file, name -> runTask("发送语音") { send(file, name) } },
                onSave = { file, name -> save = Save(file, name) }, onBack = ::back)
            saving == null -> VoiceBrowser(activity, tabs, recent, packs, local, playing,
                onPlay = ::useClip, onFavorite = ::useFavorite, onTool = ::tool,
                onManage = { pack, clip ->
                    playing = null
                    manager = Manage(pack, clip)
                },
                onSave = { clip ->
                    playing = null
                    save = Save(clip.file, clip.name)
                },
                onStop = { playing = null })
        }
        if (saving != null) {
            SaveVoice(packs, saving.title, ::back) { pack, name ->
                runTask("保存语音") {
                    packs = withContext(Dispatchers.IO) {
                        library.add(pack.id, saving.file, name)
                        library.packs()
                    }
                    toast("已添加到" + pack.name)
                    if (source != null) close() else save = null
                }
            }
        }
        if (busy) {
            Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background.copy(alpha = 0.82f))
                .pointerInput(Unit) { detectTapGestures {} }, contentAlignment = Alignment.Center) {
                Text("$pending…", color = MiuixTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun SaveVoice(packs: List<VoicePack>, title: String, onBack: () -> Unit, save: (VoicePack, String) -> Unit) {
    var name by remember { mutableStateOf(title.take(80)) }
    var selected by remember { mutableStateOf<String?>(null) }
    val target = packs.find { it.id == selected } ?: packs.firstOrNull()
    Column(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background)
        .pointerInput(Unit) { detectTapGestures {} }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("取消", modifier = Modifier.clickable(onClick = onBack).padding(10.dp))
            Text("添加到语音包")
            TextButton(text = "保存", enabled = target != null && name.isNotBlank(),
                onClick = { target?.let { save(it, name.trim()) } })
        }
        LazyColumn {
            item { InputRow("语音名称", "", name) { name = it.take(80) } }
            items(packs, key = { it.id }) { pack ->
                Row(Modifier.fillMaxWidth().clickable { selected = pack.id }.padding(14.dp)) {
                    Text(pack.name, modifier = Modifier.weight(1f))
                    if (target == pack) Text("已选", color = MiuixTheme.colorScheme.primary)
                }
            }
        }
    }
}
