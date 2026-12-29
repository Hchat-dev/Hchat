package h.Hchat.ui.miuix

import android.app.Activity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.media.WeChatFavoriteItem
import h.Hchat.hooks.items.voicepanel.VoiceClip
import h.Hchat.hooks.items.voicepanel.VoicePack
import h.Hchat.hooks.items.voicepanel.VoicePanelSettings as Settings
import h.Hchat.media.AudioTransformBridge
import h.Hchat.ui.miuix.AudioTransformSettingsPage.formatAudioTransformTime
import h.Hchat.utils.HLog
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun VoiceBrowser(
    activity: Activity,
    tabs: SettingsTabsState,
    recent: List<VoiceClip>,
    packs: List<VoicePack>,
    local: VoiceClip?,
    playing: VoiceClip?,
    onPlay: (VoiceClip, Boolean) -> Unit,
    onFavorite: (WeChatFavoriteItem, Boolean) -> Unit,
    onTool: (VoiceTool) -> Unit,
    onManage: (String?, String?) -> Unit,
    onSave: (VoiceClip) -> Unit,
    onStop: () -> Unit
) {
    val prefs = remember { Settings.preferences(activity) }
    val direct = prefs.getBoolean(Settings.DIRECT, false)
    val duration = prefs.getBoolean(Settings.DURATION, true)
    val tools = remember {
        val hidden = prefs.getStringSet(Settings.HIDDEN, emptySet()).orEmpty()
        VoiceTool.ordered(prefs).filter { it.name !in hidden }
    }
    val tab = tabs.selectedIndex
    var packId by remember { mutableStateOf<String?>(null) }
    val pack = packs.find { it.id == packId } ?: packs.firstOrNull()
    var query by remember { mutableStateOf("") }
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsTabRow(tabs, Modifier.weight(1f))
            PanelAction("管理") { onManage(null, null) }
        }
        if (tab == 2) {
            FavoriteVoices(Modifier.weight(1f), direct, onFavorite)
        } else {
            val clips = when (tab) {
                0 -> recent
                1 -> pack?.clips.orEmpty().filter { it.name.contains(query.trim(), ignoreCase = true) }
                else -> listOfNotNull(local)
            }
            LazyColumn(Modifier.weight(1f), state = tabs.listState) {
                if (tab == 0 && tools.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                            tools.chunked(2).forEach { pair ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    pair.forEach { tool ->
                                        Text(tool.title, fontSize = 14.sp, color = colors.onSurface, modifier = Modifier.weight(1f)
                                            .clip(RoundedCornerShape(14.dp)).background(colors.onSurface.copy(alpha = 0.06f))
                                            .clickable { onTool(tool) }.padding(horizontal = 14.dp, vertical = 12.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                if (tab == 1) {
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(packs, key = { it.id }) { option ->
                                val selected = option.id == pack?.id
                                Row(Modifier.clip(RoundedCornerShape(16.dp))
                                    .background(if (selected) colors.primary.copy(alpha = 0.12f) else colors.onSurface.copy(alpha = 0.05f))
                                    .combinedClickable(onClick = {
                                        packId = option.id
                                        onStop()
                                    },
                                        onLongClick = { onManage(option.id, null) })
                                    .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                    option.cover?.let { VoicePackCover(it) }
                                    Text(option.name, fontSize = 14.sp, color = if (selected) colors.primary else colors.onSurface)
                                }
                            }
                        }
                        SearchBarSurface(query, "搜索当前语音包", Modifier.padding(vertical = 8.dp)) { query = it }
                    }
                }
                if (tab == 3) item { PanelAction("选择本地音频") { onTool(VoiceTool.IMPORT) } }
                if (clips.isEmpty()) item {
                    when (tab) {
                        0 -> Hint("通过面板发送的语音会显示在这里")
                        1 -> if (query.isNotBlank()) Hint("未找到语音")
                            else PanelAction("管理语音包与批量导入") { onManage(pack?.id, null) }
                    }
                }
                items(clips, key = { it.id }) { clip ->
                    val time = if (duration) formatAudioTransformTime(clip.durationMs) else ""
                    VoiceRow(clip.name, time, direct, playing?.file == clip.file,
                        onClick = { onPlay(clip, it) },
                        onLongClick = { if (tab == 1) onManage(pack?.id, clip.id) else onSave(clip) })
                }
            }
        }
        if (playing != null) key(playing.file) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                VoiceStudioPlayButton(activity, playing.file)
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(playing.name, maxLines = 1, fontSize = 13.sp, overflow = TextOverflow.Ellipsis)
                    if (prefs.getBoolean(Settings.WAVEFORM, true) && playing.durationMs in 1L..60000L) {
                        VoiceWaveform(activity, playing.file)
                    }
                }
                PanelAction("裁剪") { onTool(VoiceTool.TRIM) }
                if (tab != 1) PanelAction("存入") { onSave(playing) }
                PanelAction("发送") { onPlay(playing, true) }
                PanelAction("关闭", onStop)
            }
        }
    }
}

@Composable
private fun FavoriteVoices(modifier: Modifier, direct: Boolean, onUse: (WeChatFavoriteItem, Boolean) -> Unit) {
    var voices by remember { mutableStateOf(emptyList<WeChatFavoriteItem>()) }
    var status by remember { mutableStateOf("正在读取收藏…") }
    LaunchedEffect(Unit) {
        try {
            val api = WeChatApis.media()?.favorites() ?: error("收藏未就绪")
            var page = withContext(Dispatchers.IO) {
                check(api.canList()) { "收藏列表未就绪" }
                api.openCachedList()
            }
            while (true) {
                voices = page.items.filter { it.type == 3 }
                if (!page.hasMore) break
                delay(20)
                val previous = page.items.size
                page = withContext(Dispatchers.IO) { api.loadNextPage() }
                if (page.items.size <= previous) break
            }
            status = if (voices.isEmpty()) "暂无收藏语音" else ""
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            HLog.e("[Hchat:VoicePanel] 收藏加载失败", error)
            status = "收藏加载失败，请重新打开收藏页"
        }
    }
    LazyColumn(modifier.fillMaxWidth()) {
        items(voices, key = { it.localId }) { item ->
            VoiceRow(item.displayTitle(), item.displaySummary(), direct, false,
                onClick = { onUse(item, it) }, onLongClick = { onUse(item, false) })
        }
        if (status.isNotEmpty()) item { Hint(status) }
    }
}

@Composable
private fun VoiceRow(
    name: String, subtitle: String, direct: Boolean, selected: Boolean,
    onClick: (Boolean) -> Unit, onLongClick: () -> Unit
) {
    val colors = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(colors.primary.copy(alpha = if (selected) 0.10f else 0f))
        .combinedClickable(onClick = { onClick(direct) }, onLongClick = onLongClick)
        .padding(start = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = colors.onSurfaceVariantSummary,
                maxLines = 1, fontSize = 12.sp, overflow = TextOverflow.Ellipsis)
        }
        PanelAction(if (direct) "试听" else "发送") { onClick(!direct) }
    }
}

@Composable
private fun PanelAction(label: String, action: () -> Unit) {
    Text(label, color = MiuixTheme.colorScheme.primary, fontSize = 14.sp,
        modifier = Modifier.clickable(onClick = action).padding(horizontal = 10.dp, vertical = 12.dp))
}

@Composable
private fun Hint(label: String) {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        Text(label, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
    }
}

@Composable
private fun VoiceWaveform(activity: Activity, file: File) {
    val peaks by produceState<FloatArray?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching { readVoicePeaks(activity, file) }.onFailure { HLog.e("[Hchat:VoicePanel] 读取波形失败", it) }.getOrNull()
        }
    }
    val samples = peaks ?: return
    val color = MiuixTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        val step = size.width / samples.size
        samples.forEachIndexed { i, sample ->
            val x = step * (i + 0.5f)
            val h = (0.05f + 0.4f * sample) * size.height
            drawLine(color, Offset(x, center.y - h), Offset(x, center.y + h), step * 0.55f, StrokeCap.Round)
        }
    }
}

private fun readVoicePeaks(activity: Activity, file: File): FloatArray? {
    val pcm = File.createTempFile("voice-wave-", ".pcm", activity.cacheDir)
    try {
        if (AudioTransformBridge().autoToMonoPcmWithInfo(file.path, pcm.path).code != 0) return null
        val peaks = FloatArray(32)
        val samples = pcm.length() / 2
        if (samples < peaks.size) return null
        val buffer = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
        var index = 0L
        pcm.inputStream().buffered().use { input ->
            while (index < samples) {
                val size = input.read(buffer.array())
                if (size <= 0) break
                buffer.rewind()
                repeat(size / 2) {
                    val bucket = (index++ * peaks.size / samples).toInt()
                    peaks[bucket] = maxOf(peaks[bucket], abs(buffer.short.toFloat()))
                }
            }
        }
        val max = peaks.maxOrNull()?.coerceAtLeast(1f) ?: return null
        return FloatArray(peaks.size) { peaks[it] / max }
    } finally {
        pcm.delete()
    }
}
