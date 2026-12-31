package h.Hchat.hooks.items.secretfriend

import android.content.Context
import android.content.ContextWrapper
import android.app.Activity
import android.app.AlertDialog
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import android.graphics.Typeface
import h.Hchat.hooks.core.MethodHook
import h.Hchat.utils.KavaReflector
import java.lang.ref.WeakReference

/**
 * 密友顶部标题手势，适配 8.0.81：
 *  - Hook `com.tencent.mm.ui.HomeUI#A(Z)V`
 *  - 读取标题字段 `e` 的 TextView
 *  - 长按 2 秒 / 500ms 内双击标题，切换密友的临时显示与隐藏
 *
 * 长按监听返回 true，吃掉微信标题栏自己的长按菜单；触摸监听返回 false，不改变微信原始点击。
 */
object SecretFriendGesture {
    private const val TAG = "sf-gesture"
    private const val HOME_UI = "com.tencent.mm.ui.HomeUI"
    private const val TITLE_METHOD = "A"
    private const val TITLE_FIELD = "e"
    private const val CLICK_SEQUENCE_WINDOW_MS = 800L

    private val main = Handler(Looper.getMainLooper())
    private val mainTitles = setOf("微信", "WeChat")

    @Volatile
    private var installed = false

    @Volatile
    private var classLoader: ClassLoader? = null

    private var titleRef: WeakReference<TextView>? = null
    private var longTask: Runnable? = null
    private var pressed = false
    private var tapCount = 0
    private var lastTapAt = 0L
    private var lastEventTime = -1L
    private var lastShakeAt = 0L
    private var shakeManager: SensorManager? = null
    private var shakeRegistered = false
    private var boldTitleRef: WeakReference<TextView>? = null
    private var boldOriginalTypeface: Typeface? = null
    private var boldToken = 0L

    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!SecretFriendState.masterOn() || !SecretFriendState.isTemporarilyShown()) {
                setShakeListener(false)
                return
            }
            if (!SecretFriendPrefs.getBool(SecretFriendKeys.SF_SHAKE_HIDE, false)) return
            val x = event.values.getOrNull(0) ?: 0f
            val y = event.values.getOrNull(1) ?: 0f
            val z = event.values.getOrNull(2) ?: 0f
            val g = kotlin.math.sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
            if (g < 2.2f) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastShakeAt < 800L) return
            lastShakeAt = now
            SecretFriendState.hideNow()
            setShakeListener(false)
            SecretFriendRuntime.refreshHome(classLoader)
            SecretFriendChatHistory.refresh()
            SecretFriendLog.i("$TAG: 摇一摇恢复隐藏")
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    @Synchronized
    fun install(cl: ClassLoader): String {
        if (installed) return "已安装"
        classLoader = cl
        val homeUi = SecretFriendHooks.loadClass(cl, HOME_UI)
            ?: throw IllegalStateException("HomeUI 未找到")
        val method = KavaReflector.findMethodRecursive(homeUi, TITLE_METHOD, Boolean::class.javaPrimitiveType!!)
            ?: throw IllegalStateException("HomeUI#$TITLE_METHOD(boolean) 未找到")
        if (!SecretFriendHooks.hook(method, object : MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val title = KavaReflector.readField(param.thisObject, TITLE_FIELD) as? TextView
                            ?: return
                        val text = title.text?.toString().orEmpty()
                        if (text.isBlank()) return
                        val lower = text.lowercase()
                        if (!lower.startsWith("微信") && !lower.startsWith("wechat")) return
                        attachTitle(title)
                    }.onFailure { SecretFriendLog.w("$TAG: 标题挂载失败 ${it.message}") }
                }
            })
        ) {
            throw IllegalStateException("HomeUI#$TITLE_METHOD 挂载失败")
        }
        installed = true
        SecretFriendLog.i("$TAG: 挂载 HomeUI#$TITLE_METHOD（长按 2s / 双击切换密友显隐）")
        return "HomeUI#$TITLE_METHOD"
    }

    @JvmStatic
    fun installEarly(context: Context, cl: ClassLoader) {
        SecretFriendRuntime.init(context)
        runCatching { install(cl) }
            .onFailure { SecretFriendLog.w("$TAG: 早期安装失败 ${it.message}") }
    }

    private fun attachTitle(title: TextView) {
        if (titleRef?.get() === title) return
        titleRef = WeakReference(title)
        cancelLong()
        pressed = false
        tapCount = 0
        lastTapAt = 0L
        title.setOnLongClickListener { true }
        title.setOnTouchListener { view, event ->
            runCatching { onTouch(view, event) }
            false
        }
        SecretFriendLog.i("$TAG: 标题 TextView 已挂载: ${title.text}")
    }

    private fun onTouch(view: View, event: MotionEvent) {
        if (!SecretFriendPrefs.getBool(SecretFriendKeys.SF_TRIPLE_TAP, SecretFriendKeys.DEFAULT_TRIPLE_TAP)) {
            return
        }
        if (event.eventTime == lastEventTime) return
        lastEventTime = event.eventTime
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                longTask?.let { main.removeCallbacks(it) }
                val longPressMs = SecretFriendPrefs.getInt(
                    SecretFriendKeys.SF_QUICK_LONG_PRESS_MS,
                    SecretFriendKeys.DEFAULT_QUICK_LONG_PRESS_MS
                ).coerceIn(500, 3000).toLong()
                val task = Runnable {
                    if (!pressed) return@Runnable
                    pressed = false
                    tapCount = 0
                    lastTapAt = 0L
                    SecretFriendLog.i("$TAG: 长按 $longPressMs ms 触发")
                    toggleVisibility(view)
                }
                longTask = task
                main.postDelayed(task, longPressMs)

                val now = SystemClock.uptimeMillis()
                if (lastTapAt > 0L && now - lastTapAt <= CLICK_SEQUENCE_WINDOW_MS) {
                    tapCount++
                } else {
                    tapCount = 1
                }
                lastTapAt = now
                val clickCount = SecretFriendPrefs.getInt(
                    SecretFriendKeys.SF_QUICK_CLICK_COUNT,
                    SecretFriendKeys.DEFAULT_QUICK_CLICK_COUNT
                ).coerceIn(2, 8)
                if (tapCount >= clickCount) {
                    tapCount = 0
                    lastTapAt = 0L
                    pressed = false
                    cancelLong()
                    SecretFriendLog.i("$TAG: 连续点击 $clickCount 次触发")
                    toggleVisibility(view)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed = false
                cancelLong()
            }
        }
    }

    private fun cancelLong() {
        longTask?.let { main.removeCallbacks(it) }
        longTask = null
    }

    private fun toggleVisibility(anchor: View?) {
        if (!SecretFriendState.masterOn()) return
        if (SecretFriendState.hidden().isEmpty()) {
            SecretFriendLog.i("$TAG: 名单为空，忽略切换")
            return
        }
        if (SecretFriendState.isTemporarilyShown()) {
            SecretFriendState.hideNow()
            setShakeListener(false)
            SecretFriendLog.i("$TAG: 恢复隐藏")
        } else {
            val showAction = {
                val minutes = SecretFriendPrefs.getInt(SecretFriendKeys.SF_SHOW_MINUTES, 10).coerceIn(1, 24 * 60)
                SecretFriendState.showFor(minutes)
                setShakeListener(true)
                SecretFriendLog.i("$TAG: 临时显示 $minutes 分钟")
                SecretFriendRuntime.refreshHome(classLoader)
                SecretFriendChatHistory.refresh()
            }
            val password = SecretFriendPrefs.getString(SecretFriendKeys.SF_QUICK_PASSWORD, "").orEmpty()
            if (password.isBlank()) {
                showAction()
            } else if (!promptPassword(anchor, password, showAction)) {
                return
            }
        }
        SecretFriendRuntime.refreshHome(classLoader)
        SecretFriendChatHistory.refresh()
    }

    private fun promptPassword(anchor: View?, expected: String, onSuccess: () -> Unit): Boolean {
        val activity = findActivity(anchor?.context) ?: return false
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "请输入解除密码"
            setSingleLine(true)
        }
        AlertDialog.Builder(activity)
            .setTitle("临时显示密友")
            .setMessage("输入解除密码后临时显示隐藏的联系人")
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                if (input.text.toString() == expected) {
                    onSuccess()
                } else {
                    Toast.makeText(activity, "密码不正确", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
        return true
    }

    private fun findActivity(context: Context?): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun setShakeListener(active: Boolean) {
        if (!active) {
            if (shakeRegistered) {
                runCatching { shakeManager?.unregisterListener(shakeListener) }
            }
            shakeRegistered = false
            return
        }
        if (shakeRegistered) return
        val context = SecretFriendRuntime.context() ?: return
        val manager = runCatching {
            context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        }.getOrNull() ?: return
        val sensor = runCatching { manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }.getOrNull() ?: return
        shakeRegistered = runCatching {
            manager.registerListener(shakeListener, sensor, SensorManager.SENSOR_DELAY_UI)
        }.getOrDefault(false)
        if (shakeRegistered) shakeManager = manager
    }

    fun flashBoldTitle(durationMs: Long = 6000L) {
        main.post {
            val title = titleRef?.get() ?: return@post
            if (boldTitleRef?.get() !== title) {
                boldTitleRef = WeakReference(title)
                boldOriginalTypeface = title.typeface
            }
            title.typeface = Typeface.DEFAULT_BOLD
            val token = ++boldToken
            main.postDelayed({
                if (token != boldToken) return@postDelayed
                boldTitleRef?.get()?.typeface = boldOriginalTypeface
                boldTitleRef = null
                boldOriginalTypeface = null
            }, durationMs)
        }
    }
}
