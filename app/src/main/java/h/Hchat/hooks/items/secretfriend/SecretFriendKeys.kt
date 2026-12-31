package h.Hchat.hooks.items.secretfriend

object SecretFriendKeys {
    const val MASTER = "secret_friend_enabled"
    const val SF_DEBUG_SQL = "debug_sf_sql"
    const val SF_SHOW_MINUTES = "sf_show_minutes"
    const val SF_TRIPLE_TAP = "sf_triple_tap"
    const val DEFAULT_TRIPLE_TAP = true
    const val SF_QUICK_CLICK_COUNT = "sf_quick_click_count"
    const val DEFAULT_QUICK_CLICK_COUNT = 2
    const val SF_QUICK_LONG_PRESS_MS = "sf_quick_long_press_ms"
    const val DEFAULT_QUICK_LONG_PRESS_MS = 2000
    const val SF_QUICK_PASSWORD = "sf_quick_password"
    const val SF_CHAT_HISTORY_CLICK_COUNT = "sf_chat_history_click_count"
    const val DEFAULT_CHAT_HISTORY_CLICK_COUNT = 3
    const val SF_CHAT_HISTORY_WINDOW_MS = "sf_chat_history_window_ms"
    const val DEFAULT_CHAT_HISTORY_WINDOW_MS = 1500
    const val SF_HIDDEN_VIBRATE = "sf_hidden_vibrate"
    const val SF_ENABLE_CHAT_COMMANDS = "sf_enable_chat_commands"
    const val SF_SHAKE_HIDE = "sf_shake_hide"
    const val SF_BOLD_TITLE = "sf_bold_title"
    const val SF_COMMAND_ADD = "sf_command_add"
    const val SF_COMMAND_DEL = "sf_command_del"
    const val SF_COMMAND_HIDE = "sf_command_hide"
    const val SF_COMMAND_SHOW = "sf_command_show"
    const val SF_COMMAND_COPY_ID = "sf_command_copy_id"
    const val DEFAULT_COMMAND_ADD = "#hchat-add"
    const val DEFAULT_COMMAND_DEL = "#hchat-del"
    const val DEFAULT_COMMAND_HIDE = "#hchat-hide"
    const val DEFAULT_COMMAND_SHOW = "#hchat-show"
    const val DEFAULT_COMMAND_COPY_ID = "#hchat-id"

    fun sfSurface(name: String): String = "sf_s_$name"
}
