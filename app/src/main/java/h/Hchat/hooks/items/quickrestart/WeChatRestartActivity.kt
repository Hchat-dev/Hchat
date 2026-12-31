package h.Hchat.hooks.items.quickrestart

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import h.Hchat.utils.HLog

/** Runs in the module app so it can reopen WeChat after the old process exits. */
class WeChatRestartActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { fail("等待微信进程退出超时") }
    private val processDeath = IBinder.DeathRecipient { handler.post { onWeChatStopped() } }
    private var weChatProcess: IBinder? = null
    private var launchIntent: Intent? = null
    private var resumed = false
    private var stopRequested = false
    private var weChatStopped = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (callingPackage != WECHAT_PACKAGE) {
            finish()
            return
        }

        try {
            val process = intent.extras?.getBinder(EXTRA_WECHAT_PROCESS)
                ?: error("缺少当前微信进程")
            val launcher = packageManager.getLaunchIntentForPackage(WECHAT_PACKAGE)
                ?: error("找不到微信启动入口")
            launchIntent = launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            setContentView(TextView(this).apply {
                gravity = Gravity.CENTER
                text = "正在重启微信…"
            })

            try {
                process.linkToDeath(processDeath, 0)
                weChatProcess = process
            } catch (_: DeadObjectException) {
                onWeChatStopped()
            }
        } catch (e: Exception) {
            fail("准备重启失败", e)
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        resumed = true
        restartWhenFocused()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) restartWhenFocused()
    }

    private fun restartWhenFocused() {
        if (!resumed || !hasWindowFocus() || isFinishing || isDestroyed) return
        val launcher = launchIntent ?: return
        if (weChatStopped) {
            try {
                startActivity(launcher)
                finish()
            } catch (e: Exception) {
                fail("打开微信失败", e)
            }
            return
        }

        val process = weChatProcess ?: return
        if (stopRequested) return
        stopRequested = true
        val request = Parcel.obtain()
        try {
            request.writeInterfaceToken(STOP_DESCRIPTOR)
            handler.postDelayed(timeout, STOP_TIMEOUT_MS)
            check(process.transact(TRANSACTION_STOP, request, null, IBinder.FLAG_ONEWAY)) {
                "微信进程未接受重启请求"
            }
        } catch (_: DeadObjectException) {
            onWeChatStopped()
        } catch (e: Exception) {
            fail("停止微信失败", e)
        } finally {
            request.recycle()
        }
    }

    private fun onWeChatStopped() {
        handler.removeCallbacks(timeout)
        weChatStopped = true
        restartWhenFocused()
    }

    private fun fail(message: String, error: Throwable? = null) {
        HLog.e(QUICK_RESTART_LOG_TAG + " " + message, error)
        Toast.makeText(this, "快捷重启失败：" + message, Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        weChatProcess?.let { runCatching { it.unlinkToDeath(processDeath, 0) } }
        super.onDestroy()
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
