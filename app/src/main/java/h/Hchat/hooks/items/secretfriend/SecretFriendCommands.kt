package h.Hchat.hooks.items.secretfriend

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.items.script.ScriptSendButtonHook

/**
 * 聊天输入框口令：复用 Hchat 已定位的发送按钮拦截入口，命令原文不会发到聊天。
 * 仅处理当前聊天对象，识别失败时一律放行原始发送。
 */
internal object SecretFriendCommands {
    private const val HANDLER_ID = "secret_friend_commands"
    @Volatile private var subscription: ScriptSendButtonHook.Subscription? = null

    fun install(context: FeatureContext) {
        runCatching { ScriptSendButtonHook.install(context) }
            .onFailure { SecretFriendLog.w("口令发送入口安装失败 ${it.message}") }
        if (subscription == null) {
            subscription = ScriptSendButtonHook.registerHandler(HANDLER_ID, ::onSendButton)
        }
    }

    fun destroy() {
        subscription?.unsubscribe()
        subscription = null
    }

    private fun onSendButton(text: String): Boolean {
        if (!SecretFriendPrefs.getBool(SecretFriendKeys.SF_ENABLE_CHAT_COMMANDS, false)) return false
        val command = text.trim()
        val addCommand = commandValue(SecretFriendKeys.SF_COMMAND_ADD, SecretFriendKeys.DEFAULT_COMMAND_ADD)
        val delCommand = commandValue(SecretFriendKeys.SF_COMMAND_DEL, SecretFriendKeys.DEFAULT_COMMAND_DEL)
        val hideCommand = commandValue(SecretFriendKeys.SF_COMMAND_HIDE, SecretFriendKeys.DEFAULT_COMMAND_HIDE)
        val showCommand = commandValue(SecretFriendKeys.SF_COMMAND_SHOW, SecretFriendKeys.DEFAULT_COMMAND_SHOW)
        val copyIdCommand = commandValue(
            SecretFriendKeys.SF_COMMAND_COPY_ID,
            SecretFriendKeys.DEFAULT_COMMAND_COPY_ID
        )
        if (command != addCommand && command != delCommand && command != hideCommand &&
            command != showCommand && command != copyIdCommand
        ) return false
        val talker = WeChatApis.chatPage()?.currentTalker().orEmpty().trim()
        if (talker.isBlank()) return false
        val wasHidden = talker in SecretFriendState.hidden()
        when (command) {
            addCommand -> {
                if (wasHidden) {
                    toast("当前会话已在密友名单中")
                } else {
                    SecretFriendState.add(talker)
                    refresh()
                    toast("已加入密友名单")
                }
            }
            delCommand -> {
                if (!wasHidden) {
                    toast("当前会话不在密友名单中")
                } else {
                    SecretFriendState.remove(talker)
                    refresh()
                    toast("已移出密友名单")
                }
            }
            hideCommand -> {
                SecretFriendPrefs.putBool(
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.CHAT_HISTORY),
                    true
                )
                SecretFriendChatHistory.hideCurrentChat()
                toast("已隐藏当前聊天记录")
            }
            showCommand -> {
                SecretFriendChatHistory.showCurrentChat()
                toast("已临时显示当前聊天记录")
            }
            copyIdCommand -> {
                val context = SecretFriendRuntime.context()
                val clipboard = context?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (clipboard == null) {
                    toast("复制失败：剪贴板不可用")
                } else {
                    runCatching {
                        clipboard.setPrimaryClip(ClipData.newPlainText("微信 ID", talker))
                    }.onSuccess { toast("已复制当前微信 ID") }
                        .onFailure { toast("复制失败") }
                }
            }
        }
        return true
    }

    private fun commandValue(key: String, default: String): String =
        SecretFriendPrefs.getString(key, default).orEmpty().trim().ifBlank { default }

    private fun refresh() {
        SecretFriendRuntime.refreshHome(null)
        SecretFriendChatHistory.refresh()
    }

    private fun toast(message: String) {
        val context = SecretFriendRuntime.context() ?: return
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
