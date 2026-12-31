package h.Hchat.hooks.items.quickrestart

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean
import h.Hchat.BuildConfig
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog

internal const val WECHAT_PACKAGE = "com.tencent.mm"
internal const val EXTRA_WECHAT_PROCESS = "h.Hchat.extra.WECHAT_RESTART_PROCESS"
internal const val STOP_DESCRIPTOR = "h.Hchat.quickrestart.StopWeChat"
internal const val TRANSACTION_STOP = IBinder.FIRST_CALL_TRANSACTION
internal const val QUICK_RESTART_LOG_TAG = "[Hchat:QuickRestart]"

class QuickRestartFeature : BaseFeature() {
    override fun featureId(): String = ID

    override fun name(): String = "快捷重启"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(QuickRestartSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) = Unit

    companion object {
        // Keep existing feature and preference identifiers for upgrades.
        const val ID = "quick_terminate"
    }
}

object QuickRestartRuntime {
    @JvmStatic
    fun isEnabled(context: Context?): Boolean {
        if (context == null) return false
        return HchatStorage.preferences(context, QuickRestartSettings.PREFS_NAME)
            .getBoolean(QuickRestartSettings.KEY_ENABLE, QuickRestartSettings.DEFAULT_ENABLE)
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    fun restart(context: Context) {
        if (!isEnabled(context)) return
        try {
            var activityContext = context
            while (activityContext is ContextWrapper && activityContext !is Activity) {
                activityContext = activityContext.baseContext
            }
            val activity = (activityContext as? Activity) ?: WeChatApis.currentActivity()?.currentActivity()
            check(activity != null && !activity.isFinishing && !activity.isDestroyed) {
                "找不到微信前台页面"
            }

            val launchRestart = Intent().apply {
                setClassName(BuildConfig.APPLICATION_ID, WeChatRestartActivity::class.java.name)
                putExtras(Bundle().apply { putBinder(EXTRA_WECHAT_PROCESS, StopWeChatBinder()) })
            }
            activity.startActivityForResult(launchRestart, RESTART_REQUEST_CODE)
        } catch (e: Exception) {
            HLog.e(QUICK_RESTART_LOG_TAG + " 无法启动重启页面", e)
            Toast.makeText(context, "快捷重启失败：无法启动重启页面", Toast.LENGTH_SHORT).show()
        }
    }

    // This capability is shared only with the explicit Hchat activity for this click.
    private class StopWeChatBinder : Binder() {
        private val stopRequested = AtomicBoolean()

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != TRANSACTION_STOP) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(STOP_DESCRIPTOR)
            if (stopRequested.compareAndSet(false, true)) {
                Process.killProcess(Process.myPid())
            }
            return true
        }
    }

    private const val RESTART_REQUEST_CODE = 0x4852
}
