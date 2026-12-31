package h.Hchat.hooks.items.groupmanage

import android.content.Context
import h.Hchat.event.Events
import h.Hchat.hooks.api.contact.WeChatAccountApi
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.SimpleFeatureSettingsProvider

internal class GroupManagementFeature : BaseFeature() {
    override fun featureId() = "group_management"

    override fun name() = "群聊管理"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(DeleteInvalidGroupsProvider)
        registerSettingsProvider(SaveGroupsProvider)
        registerSettingsProvider(AutoJoinGroupProvider)
    }

    override fun onFeatureInstall(context: FeatureContext) {
        SaveGroups.init(context)
        subscribe(Events.DexReady::class.java) { AutoJoinRuntime.install(context) }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        AutoJoinRuntime.destroy()
        GroupBatch.cancel()
        SaveGroups.destroy()
    }
}

internal object DeleteInvalidGroupsProvider : SimpleFeatureSettingsProvider(
    "delete_invalid_groups", "批量删除无效群", "清理已解散或自己已不在群里的会话和通讯录条目，保留聊天记录"
)

internal object SaveGroupsProvider : SimpleFeatureSettingsProvider(
    "save_groups", "批量保存到通讯录", "选择尚未保存到通讯录的群聊"
)

internal object AutoJoinGroupProvider : SimpleFeatureSettingsProvider(
    "auto_join_group", "自动同意入群", "开启后，在后台自动接受私聊发来的微信群邀请"
)

internal object GroupManagementSettings {
    const val PREFS_NAME = "Hchat_group_management"
    const val KEY_AUTO_JOIN_SINCE = "auto_join_since"

    fun enabledSince(context: Context): Long =
        HchatStorage.preferences(context, PREFS_NAME).getLong(KEY_AUTO_JOIN_SINCE, 0L)

    fun setAutoJoinEnabled(context: Context, enabled: Boolean) {
        val since = if (enabled) System.currentTimeMillis() else 0L
        HchatStorage.preferences(context, PREFS_NAME).edit().putLong(KEY_AUTO_JOIN_SINCE, since).apply()
        AutoJoinRuntime.onSettingChanged()
    }
}

// 从当前登录数据库读取，避免沿用切号前的缓存。
internal fun currentGroupAccount(): String =
    WeChatApis.account()?.getSelfProfileField(WeChatAccountApi.FIELD_WXID).orEmpty().trim()
