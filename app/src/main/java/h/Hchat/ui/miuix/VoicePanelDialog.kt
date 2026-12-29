package h.Hchat.ui.miuix

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup.LayoutParams
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.items.voicepanel.VoicePanelSettings
import h.Hchat.ui.miuix.liquid.LiquidGlassBackdropCapturer
import h.Hchat.ui.miuix.liquid.LiquidGlassDrawable
import h.Hchat.ui.miuix.liquid.LiquidGlassDrawableStyle
import h.Hchat.utils.HLog
import java.io.File
import java.lang.ref.WeakReference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal object VoicePanelDialog {
    private var active = WeakReference<Dialog>(null)

    fun show(activity: Activity, source: File? = null): Boolean {
        if (activity.isFinishing || activity.isDestroyed || !VoicePanelSettings.enabled(activity)) return false
        if (active.get()?.isShowing == true) return true
        val account = WeChatApis.account()?.selfWxId().orEmpty()
        val talker = WeChatApis.chatPage()?.currentTalker().orEmpty()
        if (account.isBlank() || (source == null && talker.isBlank())) {
            Toast.makeText(activity, "当前账号或会话尚未就绪", Toast.LENGTH_SHORT).show()
            return false
        }
        return runCatching {
            PanelWindow(activity).open(account, talker, source)
        }.getOrElse {
            HLog.e("[Hchat:VoicePanel] 语音面板打开失败", it)
            false
        }
    }

    fun close() {
        val panel = active.get() ?: return
        Handler(Looper.getMainLooper()).post { panel.dismiss() }
    }

    private class PanelWindow(private val host: Activity) : Dialog(host, android.R.style.Theme_Material_Dialog_NoActionBar) {
        private val owner = EmbeddedComposeOwner()
        private val back = SettingsBackHandlerRegistry()
        private val compose = ComposeView(host)
        private val prefs = VoicePanelSettings.preferences(host)
        private val glass = prefs.getBoolean(VoicePanelSettings.GLASS, false)

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onBackPressed() {
            if (!back.handle()) dismiss()
        }

        fun open(account: String, talker: String, source: File?): Boolean {
            val panelWindow = window ?: return false
            setOwnerActivity(host)
            setCanceledOnTouchOutside(true)
            panelWindow.setGravity(Gravity.BOTTOM)
            panelWindow.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            panelWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            panelWindow.setDimAmount(0.22f)
            panelWindow.setWindowAnimations(android.R.style.Animation_InputMethod)
            val events = WeChatApis.lifecycle()?.subscribe { event ->
                if (event.activity === host && event.isDestroy) dismiss()
            }
            fun release() {
                events?.unsubscribe()
                back.clear()
                compose.disposeComposition()
                owner.clear(compose)
                owner.clear(panelWindow.decorView)
                owner.destroy()
                if (active.get() === this) active.clear()
            }
            try {
                owner.attach()
                owner.install(panelWindow.decorView)
                owner.install(compose)
                owner.installComposition(compose)
                compose.setContent {
                    CompositionLocalProvider(
                        LocalNavigationEventDispatcherOwner provides owner,
                        LocalSettingsBackHandlerRegistry provides back
                    ) {
                        HchatMiuixTheme(host) {
                            val screen = LocalConfiguration.current.screenHeightDp.dp
                            val height = when (prefs.getInt(VoicePanelSettings.HEIGHT, 0)) {
                                1 -> 320.dp
                                2 -> 480.dp
                                else -> (screen * 0.45f).coerceIn(340.dp, 420.dp)
                            }.coerceAtMost(screen * 0.9f)
                            val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
                            val surface = if (glass) Modifier else Modifier.background(MiuixTheme.colorScheme.background)
                            Column(Modifier.fillMaxWidth().clip(shape).then(surface).navigationBarsPadding()
                                .height(height).padding(horizontal = 14.dp).padding(bottom = 8.dp)) {
                                Box(Modifier.fillMaxWidth().height(26.dp).pointerInput(Unit) {
                                    var distance = 0f
                                    detectVerticalDragGestures(
                                        onDragStart = { distance = 0f },
                                        onDragEnd = { if (distance > 40.dp.toPx()) dismiss() }
                                    ) { change, delta ->
                                        change.consume()
                                        distance += delta
                                    }
                                }, contentAlignment = Alignment.Center) {
                                    Box(Modifier.size(38.dp, 4.dp).background(
                                        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.23f), RoundedCornerShape(2.dp)
                                    ))
                                }
                                VoicePanel(host, account, talker, source, { isShowing }, ::dismiss)
                            }
                        }
                    }
                }
                if (glass) {
                    val radius = 24f * compose.resources.displayMetrics.density
                    compose.background = GradientDrawable().apply {
                        setColor(if (isDarkMode(host)) 0xff1c1e24.toInt() else 0xfff4f7fc.toInt())
                        cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
                    }
                }
                setContentView(compose, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                setOnDismissListener { release() }
                show()
                panelWindow.setLayout(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                active = WeakReference(this)
                if (glass) compose.post { applyGlass() }
                return true
            } catch (error: Throwable) {
                setOnDismissListener(null)
                if (isShowing) dismiss()
                release()
                throw error
            }
        }

        private fun applyGlass() {
            if (!isShowing || !compose.isAttachedToWindow) return
            val dark = isDarkMode(host)
            val location = IntArray(2)
            compose.getLocationOnScreen(location)
            val bounds = Rect(0, 0, compose.width, compose.height).apply { offset(location[0], location[1]) }
            LiquidGlassBackdropCapturer.captureAsync(host.window, host.window.decorView, bounds, 14, dark) { image ->
                if (image == null || !isShowing || !compose.isAttachedToWindow) return@captureAsync
                val style = LiquidGlassDrawableStyle(
                    glassEnabled = true, isDark = dark, blurRadiusDp = 14, glassAlpha = 70,
                    refractionDp = 10, dispersion = true, topLeftRadiusDp = 24f, topRightRadiusDp = 24f,
                    bottomLeftRadiusDp = 0f, bottomRightRadiusDp = 0f,
                    topSurfaceColor = if (dark) 0xde24262c.toInt() else 0xe0ffffff.toInt(),
                    bottomSurfaceColor = if (dark) 0xc81c1e24.toInt() else 0xcbf4f7fc.toInt()
                )
                compose.background = LiquidGlassDrawable(null, style, compose.resources.displayMetrics.density, image)
            }
        }
    }
}
