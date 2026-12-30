package h.Hchat.hooks.items.voicepanel

import android.content.Context
import android.util.Base64
import h.Hchat.preferences.HchatStorage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal data class OnlineTtsVoice(val id: String, val name: String)

/** 语音面板「在线语音合成」使用的悟声（voc.ink）配置，按模块配置持久化。 */
internal object OnlineVoiceSettings {
    private const val PREFS_NAME = "Hchat_voice_panel_online_tts"
    private const val KEY_TOKEN = "api_key"
    private const val KEY_VOICES = "voices"
    private const val KEY_VOICE_ID = "voice_id"
    private const val KEY_VOICE_NAME = "voice_name"

    private fun prefs(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    fun normalizeToken(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.startsWith("Bearer ", ignoreCase = true)) trimmed.substring(7).trim() else trimmed
    }

    fun token(context: Context): String = normalizeToken(prefs(context).getString(KEY_TOKEN, "").orEmpty())

    fun saveToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_TOKEN, normalizeToken(token)).apply()
    }

    fun cachedVoices(context: Context): List<OnlineTtsVoice> =
        parseOnlineTtsVoices(prefs(context).getString(KEY_VOICES, "").orEmpty())

    fun saveVoices(context: Context, voices: List<OnlineTtsVoice>) {
        val array = JSONArray()
        voices.forEach { voice ->
            array.put(JSONObject().apply {
                put("id", voice.id)
                put("name", voice.name)
            })
        }
        prefs(context).edit().putString(KEY_VOICES, array.toString()).apply()
    }

    fun voiceId(context: Context): String = prefs(context).getString(KEY_VOICE_ID, "").orEmpty()

    fun voiceName(context: Context): String = prefs(context).getString(KEY_VOICE_NAME, "").orEmpty()

    fun saveVoice(context: Context, voice: OnlineTtsVoice) {
        prefs(context).edit()
            .putString(KEY_VOICE_ID, voice.id)
            .putString(KEY_VOICE_NAME, voice.name)
            .apply()
    }
}

/**
 * 悟声在线语音合成客户端。
 *
 * 接口与 ImmX 的 WuSound 客户端保持一致：
 * - GET  /voice 返回可用角色列表；
 * - POST /tts/simple-generate 的 {voiceId,text} 返回 data.audio 音频 URL；
 * - 部分部署会直接返回音频字节或 base64，这里都做兼容。
 */
internal class OnlineVoiceSynthesisClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    fun refreshVoices(apiKey: String): Pair<List<OnlineTtsVoice>, String> {
        val token = OnlineVoiceSettings.normalizeToken(apiKey)
        if (token.isBlank()) return emptyList<OnlineTtsVoice>() to "未配置 API Key"
        var lastError = "无可用接口"
        for (path in VOICE_PATHS) {
            val result = runCatching { request("GET", BASE + path, token, null) }
                .getOrElse { lastError = it.message ?: it.javaClass.simpleName; continue }
            if (result.code !in 200..299) {
                lastError = "获取角色失败 HTTP ${result.code}${result.errorMessage()}"
                continue
            }
            val voices = parseOnlineTtsVoices(result.text)
            if (voices.isNotEmpty()) return voices to ""
            lastError = "接口没有返回可用角色"
        }
        return emptyList<OnlineTtsVoice>() to lastError
    }

    fun synthesize(text: String, voiceId: String, apiKey: String, target: File) {
        val normalizedText = text.trim()
        require(normalizedText.isNotEmpty()) { "文字不能为空" }
        val token = OnlineVoiceSettings.normalizeToken(apiKey)
        require(token.isNotEmpty()) { "请先配置悟声 API Key" }
        require(voiceId.isNotBlank()) { "请先选择一个语音角色" }
        val payload = JSONObject().apply {
            put("voiceId", voiceId.trim())
            put("text", normalizedText)
        }.toString()
        val result = request("POST", "$BASE/tts/simple-generate", token, payload)
        if (result.code !in 200..299) error("悟声合成失败：${result.errorMessage()}")

        val bytes = result.bytes
        if (bytes.size > MIN_AUDIO_BYTES && !looksJson(bytes)) {
            target.writeBytes(bytes)
            return
        }
        val json = runCatching { JSONObject(result.text) }.getOrNull()
            ?: error("悟声返回无法识别：${result.text.take(120)}")
        val audio = findAudioSource(json) ?: error("悟声返回中没有音频地址")
        if (audio.startsWith("http", ignoreCase = true)) {
            download(audio, target)
            return
        }
        val decoded = runCatching { Base64.decode(audio, Base64.DEFAULT) }.getOrNull()
            ?: error("悟声返回的 base64 音频无法解码")
        if (decoded.size <= MIN_AUDIO_BYTES) error("悟声返回的音频内容为空")
        target.writeBytes(decoded)
    }

    fun cancelAll() {
        client.dispatcher.cancelAll()
    }

    private fun request(method: String, url: String, token: String, body: String?): HttpResponse {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, audio/*, */*")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Hchat")
        if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
        if (body != null) builder.post(body.toRequestBody(JSON_MEDIA_TYPE))
        client.newCall(builder.build()).execute().use { response ->
            val bytes = response.body?.byteStream()?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (output.size() + read > MAX_RESPONSE_BYTES) error("语音服务返回内容过大")
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            } ?: ByteArray(0)
            return HttpResponse(response.code, bytes)
        }
    }

    private fun download(url: String, target: File) {
        val parsed = url.toHttpUrlOrNull() ?: error("悟声音频地址无效")
        require(parsed.isHttps) { "悟声音频地址不是 HTTPS" }
        val request = Request.Builder().url(parsed).header("Accept", "audio/*, */*").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("下载悟声音频失败：HTTP ${response.code}")
            val body = response.body ?: error("下载悟声音频失败：返回内容为空")
            if (body.contentLength() > MAX_AUDIO_BYTES) error("悟声音频超过 32 MiB")
            target.parentFile?.let { dir -> if (!dir.isDirectory && !dir.mkdirs()) error("无法创建语音缓存目录") }
            var total = 0L
            body.byteStream().use { input ->
                FileOutputStream(target, false).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_AUDIO_BYTES) error("悟声音频超过 32 MiB")
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (total <= MIN_AUDIO_BYTES) error("悟声返回的音频内容为空")
        }
    }

    private fun findAudioSource(root: JSONObject): String? {
        shallowString(root, AUDIO_KEYS)?.let { return it }
        for (key in listOf("data", "result")) {
            root.optJSONObject(key)?.let { nested ->
                shallowString(nested, AUDIO_KEYS)?.let { return it }
            }
        }
        return null
    }

    private fun HttpResponse.errorMessage(): String {
        val json = runCatching { JSONObject(text) }.getOrNull()
        val message = json?.let { shallowString(it, arrayOf("message", "msg", "error", "detail")) }
            ?: text.take(120).ifBlank { "HTTP ${code}" }
        return " $message"
    }

    private class HttpResponse(val code: Int, val bytes: ByteArray) {
        val text: String get() = String(bytes, Charsets.UTF_8)
    }

    private companion object {
        const val BASE = "https://v1.wusound.cn/api"
        const val MIN_AUDIO_BYTES = 1024
        const val MAX_AUDIO_BYTES = 32L * 1024 * 1024
        const val MAX_RESPONSE_BYTES = 32L * 1024 * 1024
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val VOICE_PATHS = listOf(
            "/voice", "/tts/voice", "/tts/voices", "/tts/voice/list",
            "/voice/list", "/user/voices", "/voices"
        )
        val AUDIO_KEYS = arrayOf("audio", "url", "audioUrl", "audio_url", "fileUrl", "src")
        val VOICE_STATUS_BAD = setOf("rejected", "deleted", "banned", "removed", "hidden")
    }

    fun voiceStatusBad(status: String?): Boolean = status.orEmpty().lowercase() in VOICE_STATUS_BAD

    private fun looksJson(bytes: ByteArray): Boolean {
        val first = bytes.firstOrNull { it != 0.toByte() && !it.toInt().toChar().isWhitespace() } ?: return false
        return first == '{'.code.toByte() || first == '['.code.toByte()
    }

    // 让 JSON 解析函数可复用且便于离线测试。
    internal fun voicesFromJson(text: String): List<OnlineTtsVoice> = parseOnlineTtsVoices(text)
}

private fun shallowString(obj: JSONObject, keys: Array<String>): String? {
    for (key in keys) {
        if (!obj.has(key) || obj.isNull(key)) continue
        val value = obj.opt(key)
        if (value is String && value.isNotBlank()) return value
        if (value != null && value !is JSONObject && value !is JSONArray) {
            val text = value.toString().trim()
            if (text.isNotEmpty()) return text
        }
    }
    return null
}

internal fun parseOnlineTtsVoices(text: String): List<OnlineTtsVoice> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()
    val array = if (trimmed.startsWith("[")) {
        runCatching { JSONArray(trimmed) }.getOrNull()
    } else {
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
        listOf("data", "voices", "list", "items", "result")
            .firstNotNullOfOrNull { key -> root.optJSONArray(key) }
    } ?: return emptyList()
    val bad = setOf("rejected", "deleted", "banned", "removed", "hidden")
    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val status = shallowString(item, arrayOf("status", "state"))?.lowercase()
            if (status != null && status in bad) continue
            val id = shallowString(item, arrayOf("id", "voiceId", "voice_id", "voiceUuid", "idForGenerate"))
                ?.trim().orEmpty()
            if (id.isEmpty()) continue
            val name = shallowString(item, arrayOf("name", "title", "displayName", "voiceName", "nickName"))
                ?.ifBlank { id } ?: id
            add(OnlineTtsVoice(id, name))
        }
    }.distinctBy { it.id }
}
