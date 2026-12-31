package h.Hchat.hooks.items.secretfriend

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.ui.WeChatChatPageApi
import java.lang.ref.WeakReference

/**
 * 密友聊天记录隐私遮罩：
 * 进入密友单聊时用一层与聊天内容无关的 Hchat 风格遮罩盖住聊天记录，连续点击屏幕达到配置次数后
 * 仅对当前聊天页临时显示，退出或重新进入其它聊天后恢复隐藏。遮罩不修改消息、不删除消息。
 */
internal object SecretFriendChatHistory {
    private const val TAG = "sf-chat-history"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var overlayRef: WeakReference<View>? = null
    @Volatile private var overlayActivityRef: WeakReference<Activity>? = null
    @Volatile private var revealedActivityRef: WeakReference<Activity>? = null
    @Volatile private var pendingTalker: String = ""
    @Volatile private var attachGeneration = 0L

    fun onChatPageChanged(event: WeChatChatPageApi.ChatPageEvent?) {
        if (event == null) return
        if (event.isEnter) {
            pendingTalker = event.talker
            val generation = ++attachGeneration
            // ChatPageApi 的 enter 可能早于 Activity currentActivity 更新，等一帧再挂载。
            main.postDelayed({ attachIfNeeded(event.talker, generation, 0) }, 80L)
        } else {
            attachGeneration++
            pendingTalker = ""
            revealedActivityRef = null
            removeOverlay()
        }
    }

    fun refresh() {
        val talker = pendingTalker
        if (talker.isNotBlank()) attachIfNeeded(talker, attachGeneration, 0)
    }

    /** 输入框 #hide：立即重新隐藏当前聊天页。 */
    fun hideCurrentChat() {
        val activity = WeChatApis.currentActivity()?.currentActivity() ?: return
        val talker = WeChatApis.chatPage()?.currentTalker().orEmpty()
        if (!isChatActivity(activity, talker) || talker.isBlank()) return
        revealedActivityRef = null
        pendingTalker = talker
        attachGeneration++
        attachIfNeeded(talker, attachGeneration, 0)
    }

    /** 输入框 #show：仅解除当前聊天页的遮罩。 */
    fun showCurrentChat() {
        val activity = WeChatApis.currentActivity()?.currentActivity() ?: return
        revealedActivityRef = WeakReference(activity)
        removeOverlay()
    }

    fun destroy() {
        attachGeneration++
        pendingTalker = ""
        revealedActivityRef = null
        removeOverlay()
    }

    private fun attachIfNeeded(talker: String, generation: Long, attempt: Int) {
        if (generation != attachGeneration) return
        if (!SecretFriendState.surfaceOn(SecretFriendState.Surface.CHAT_HISTORY) ||
            !SecretFriendState.isInHiddenList(talker)
        ) {
            removeOverlay()
            return
        }
        val activity = WeChatApis.currentActivity()?.currentActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed || !isChatActivity(activity, talker)) {
            // ChatPageApi 的 enter 与 currentActivity 的更新顺序不固定，短暂重试几次等待 ChattingUI 就绪。
            if (attempt < 8) {
                main.postDelayed({ attachIfNeeded(talker, generation, attempt + 1) }, 100L)
            }
            return
        }
        if (revealedActivityRef?.get() === activity) return
        if (overlayActivityRef?.get() === activity && overlayRef?.get()?.parent != null) return
        removeOverlay()
        val decor = activity.window?.decorView as? ViewGroup ?: return
        val context = activity
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val clickCount = SecretFriendPrefs.getInt(
            SecretFriendKeys.SF_CHAT_HISTORY_CLICK_COUNT,
            SecretFriendKeys.DEFAULT_CHAT_HISTORY_CLICK_COUNT
        ).coerceIn(2, 8)
        val windowMs = SecretFriendPrefs.getInt(
            SecretFriendKeys.SF_CHAT_HISTORY_WINDOW_MS,
            SecretFriendKeys.DEFAULT_CHAT_HISTORY_WINDOW_MS
        ).coerceIn(300, 5000)
        val overlay = FrameLayout(context).apply {
            setBackgroundColor(if (dark) 0xFF111111.toInt() else 0xFFF5F5F5.toInt())
            isClickable = true
            contentDescription = "聊天记录已隐藏"
        }
        val card = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, 18f).toFloat()
            setColor(if (dark) 0xFF252525.toInt() else Color.WHITE)
        }
        val hint = TextView(context).apply {
            text = "聊天记录已隐藏\n\n连续点击屏幕 $clickCount 次查看"
            gravity = Gravity.CENTER
            setTextColor(if (dark) 0xFFE8E8E8.toInt() else 0xFF333333.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT
            setLineSpacing(dp(context, 3f).toFloat(), 1f)
            background = card
            setPadding(dp(context, 22f), dp(context, 18f), dp(context, 22f), dp(context, 18f))
        }
        overlay.addView(
            hint,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        var taps = 0
        var lastTapAt = 0L
        overlay.setOnTouchListener { _, event: MotionEvent ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                // 使用 uptime 防止用户手动改系统时间影响计数窗口。
                val now = SystemClock.uptimeMillis()
                if (lastTapAt > 0L && now - lastTapAt <= windowMs) taps++ else taps = 1
                lastTapAt = now
                if (taps >= clickCount) {
                    taps = 0
                    lastTapAt = 0L
                    revealedActivityRef = WeakReference(context)
                    removeOverlay()
                }
            }
            true
        }
        runCatching {
            decor.addView(
                overlay,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            overlayRef = WeakReference(overlay)
            overlayActivityRef = WeakReference(context)
            SecretFriendLog.i("$TAG: 已挂载聊天记录遮罩")
        }.onFailure {
            SecretFriendLog.w("$TAG: 挂载聊天记录遮罩失败 ${it.message}")
        }
    }

    private fun removeOverlay() {
        val overlay = overlayRef?.get()
        overlayRef = null
        overlayActivityRef = null
        val parent = overlay?.parent as? ViewGroup
        if (parent != null) {
            // 只移除本模块创建的遮罩，避免影响宿主 RecyclerView 的 addView/removeView 配对。
            main.post {
                runCatching { parent.removeView(overlay) }
            }
        }
    }

    private fun isChatActivity(activity: Activity, talker: String): Boolean {
        val name = activity.javaClass.name
        if (name.contains("ChattingUI") || name.contains(".ui.chatting.")) return true
        // 微信 8.0.81 从首页进入单聊时 ChattingUILayout 嵌在 LauncherUI 内，不一定新建 ChattingUI Activity。
        if (name.endsWith(".ui.LauncherUI")) {
            val page = WeChatApis.chatPage() ?: return false
            return page.isInChatPage() && page.currentTalker().orEmpty() == talker
        }
        return false
    }

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()
}
