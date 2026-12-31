package h.Hchat.ui.miuix

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.items.secretfriend.SecretFriendKeys
import h.Hchat.hooks.items.secretfriend.SecretFriendPanel
import h.Hchat.hooks.items.secretfriend.SecretFriendPrefs
import h.Hchat.hooks.items.secretfriend.SecretFriendRuntime
import h.Hchat.hooks.items.secretfriend.SecretFriendSql
import h.Hchat.hooks.items.secretfriend.SecretFriendState
import h.Hchat.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

private enum class SecretFriendPage {
    ROOT, CORE, SEARCH, MOMENTS, REMINDER, QUICK, DIAGNOSTICS
}

@Composable
internal fun SecretFriendMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    var page by remember { mutableStateOf(SecretFriendPage.ROOT) }
    var tick by remember { mutableIntStateOf(0) }
    val activity = LocalContext.current as? Activity

    fun refresh() {
        tick++
        SecretFriendRuntime.refreshHome(activity?.classLoader)
        h.Hchat.hooks.items.secretfriend.SecretFriendChatHistory.refresh()
    }

    when (page) {
        SecretFriendPage.ROOT -> SecretFriendRootPage(
            context = context,
            provider = provider,
            tick = tick,
            onBack = onBack,
            onRefresh = { refresh() },
            onOpen = { page = it }
        )
        SecretFriendPage.CORE -> SecretFriendCorePage(context) { page = SecretFriendPage.ROOT }
        SecretFriendPage.SEARCH -> SecretFriendSearchPage(context) { page = SecretFriendPage.ROOT }
        SecretFriendPage.MOMENTS -> SecretFriendMomentsPage(context) { page = SecretFriendPage.ROOT }
        SecretFriendPage.REMINDER -> SecretFriendReminderPage(context) { page = SecretFriendPage.ROOT }
        SecretFriendPage.QUICK -> SecretFriendQuickPage(context) { page = SecretFriendPage.ROOT }
        SecretFriendPage.DIAGNOSTICS -> SecretFriendDiagnosticsPage(context) { page = SecretFriendPage.ROOT }
    }
}

@Composable
private fun SecretFriendRootPage(
    context: Context,
    provider: FeatureSettingsProvider,
    tick: Int,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (SecretFriendPage) -> Unit
) {
    val sp = remember { SecretFriendPrefs.preferences(context) }
    val activity = LocalContext.current as? Activity
    var showResetConfirm by remember { mutableStateOf(false) }
    val status = remember(tick) { secretFriendStatus() }
    val clickCount = remember(tick) { quickClickCount() }
    val longPressMs = remember(tick) { quickLongPressMs() }
    val showMinutes = remember(tick) { showMinutes() }

    SecretFriendSettingsPage(
        title = provider.title(),
        onBack = onBack
    ) {
        item { SmallTitle(text = "密友功能") }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.MASTER,
                    "密友功能总开关",
                    "关闭后所有隐藏立即失效，名单保留；通知抑制需重启微信才彻底解除",
                    false
                )
                InsetDivider()
                InfoRow("当前状态", status)
            }
        }
        item { SmallTitle(text = "功能开关") }
        item {
            SettingsCard {
                ActionRow("密友功能", "隐藏密友、聊天记录、通讯录、资料页和语音/视频通话") {
                    onOpen(SecretFriendPage.CORE)
                }
                InsetDivider()
                ActionRow("搜索隐藏", "主页搜索和聊天记录搜索里不显示密友") {
                    onOpen(SecretFriendPage.SEARCH)
                }
                InsetDivider()
                ActionRow("朋友圈隐藏", "隐藏密友的朋友圈内容以及点赞评论痕迹") {
                    onOpen(SecretFriendPage.MOMENTS)
                }
                InsetDivider()
                ActionRow("消息提醒", "隐藏密友消息通知和未读角标") {
                    onOpen(SecretFriendPage.REMINDER)
                }
            }
        }
        item { SmallTitle(text = "名单与快捷入口") }
        item {
            SettingsCard {
                ActionRow("管理密友名单", SecretFriendPanel.summary()) {
                    if (activity == null) {
                        Toast.makeText(context, "当前页面无法打开名单", Toast.LENGTH_SHORT).show()
                    } else {
                        SecretFriendPanel.show(activity) { onRefresh() }
                    }
                }
            }
        }
        item {
            SettingsCard {
                ActionRow("快捷功能", "连续点击标题 $clickCount 次或长按 ${longPressMs}ms 临时显示/恢复隐藏") {
                    onOpen(SecretFriendPage.QUICK)
                }
            }
        }
        item {
            SettingsCard {
                ActionRow(
                    if (SecretFriendState.isTemporarilyShown()) "立即恢复隐藏"
                    else "临时全部显示 $showMinutes 分钟",
                    if (SecretFriendState.isTemporarilyShown()) "点击这里或使用快捷手势恢复隐藏"
                    else "到点自动恢复隐藏；期间会话、通讯录和搜索可见，聊天记录仍按独立设置隐藏"
                ) {
                    if (SecretFriendState.isTemporarilyShown()) {
                        SecretFriendState.hideNow()
                    } else {
                        SecretFriendState.showFor(showMinutes)
                    }
                    onRefresh()
                }
            }
        }
        item { SmallTitle(text = "其他") }
        item {
            SettingsCard {
                ActionRow("适配诊断", "查看隐藏名单人数、SQL 过滤命中和调试开关") {
                    onOpen(SecretFriendPage.DIAGNOSTICS)
                }
                InsetDivider()
                ActionRow("清空配置数据", "清空密友名单和全部密友功能配置，恢复到默认关闭状态") {
                    showResetConfirm = true
                }
            }
        }
    }

    if (showResetConfirm) {
        SecretFriendConfirmDialog(
            title = "清空配置数据",
            message = "将清空密友名单、所有隐藏开关和快捷设置，并恢复到默认关闭状态。此操作不可恢复。",
            confirmText = "清空并关闭",
            onDismiss = { showResetConfirm = false },
            onConfirm = {
                showResetConfirm = false
                SecretFriendState.hideNow()
                SecretFriendState.clear()
                sp.edit().clear().apply()
                onRefresh()
            }
        )
    }
}

@Composable
private fun SecretFriendCorePage(
    context: Context,
    onBack: () -> Unit
) {
    val sp = remember { SecretFriendPrefs.preferences(context) }
    var revision by remember { mutableIntStateOf(0) }
    var showHistoryConfig by remember { mutableStateOf(false) }
    val historyClicks = remember(revision) { chatHistoryClicks() }
    val historyWindow = remember(revision) { chatHistoryWindowMs() }

    SecretFriendSettingsPage(title = "密友功能", onBack = onBack) {
        item { SmallTitle(text = "密友核心隐藏") }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.CONVERSATIONS),
                    "隐藏密友",
                    "隐藏会话列表中的密友，关闭后密友会恢复显示",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.CONVERSATIONS)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.CHAT_HISTORY),
                    "隐藏聊天记录",
                    "进入密友聊天页时隐藏历史消息，连续点击屏幕 $historyClicks 次查看",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.CHAT_HISTORY)
                )
                InsetDivider()
                ActionRow(
                    "聊天记录快速解除设置",
                    "连续点击次数 $historyClicks 次（2–8），点击窗口 ${historyWindow}ms（300–5000）"
                ) {
                    showHistoryConfig = true
                }
            }
        }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.CONTACTS),
                    "隐藏通讯录好友",
                    "隐藏通讯录列表和联系人选择中的密友",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.CONTACTS)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.NEW_FRIENDS),
                    "隐藏新的朋友",
                    "隐藏新的朋友列表、头像条和红点中的密友",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.NEW_FRIENDS)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.AT_PICKER),
                    "在群聊 @ 选择器隐藏密友",
                    "隐藏群聊 @ 成员选择器和共同群聊列表中的密友",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.AT_PICKER)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.SHARE_SELECT),
                    "隐藏分享选择联系人",
                    "隐藏分享/转发时的选择聊天页和最近转发中的密友",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.SHARE_SELECT)
                )
            }
        }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.BLOCK_PROFILE),
                    "拦截密友资料页",
                    "禁止从资料页查看被隐藏的密友资料",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.BLOCK_PROFILE)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.BLOCK_CHAT),
                    "禁止进入聊天",
                    "点击名单内会话直接退回（默认关闭）",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.BLOCK_CHAT)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.CALL),
                    "隐藏语音/视频通话",
                    "密友来语音或视频时拦截通话界面和提醒",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.CALL)
                )
            }
        }
    }

    if (showHistoryConfig) {
        SecretFriendChatHistoryConfigDialog(
            currentClicks = historyClicks,
            currentWindow = historyWindow,
            onDismiss = { showHistoryConfig = false },
            onSave = { clicks, window ->
                sp.edit()
                    .putInt(SecretFriendKeys.SF_CHAT_HISTORY_CLICK_COUNT, clicks)
                    .putInt(SecretFriendKeys.SF_CHAT_HISTORY_WINDOW_MS, window)
                    .apply()
                revision++
                showHistoryConfig = false
            }
        )
    }
}

@Composable
private fun SecretFriendSearchPage(context: Context, onBack: () -> Unit) {
    val sp = remember { SecretFriendPrefs.preferences(context) }
    SecretFriendSettingsPage(title = "搜索隐藏", onBack = onBack) {
        item { SmallTitle(text = "搜索隐藏") }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.SEARCH),
                    "搜索结果隐藏",
                    "主页搜索和聊天记录搜索中不显示密友的联系人、会话和消息",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.SEARCH)
                )
            }
        }
    }
}

@Composable
private fun SecretFriendMomentsPage(context: Context, onBack: () -> Unit) {
    val sp = remember { SecretFriendPrefs.preferences(context) }
    SecretFriendSettingsPage(title = "朋友圈隐藏", onBack = onBack) {
        item { SmallTitle(text = "朋友圈隐藏") }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.MOMENTS),
                    "隐藏密友朋友圈",
                    "隐藏密友在朋友圈信息流中发布的内容",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.MOMENTS)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.MOMENTS_INLINE),
                    "隐藏朋友圈点赞评论",
                    "隐藏密友在朋友圈中的点赞和评论痕迹",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.MOMENTS_INLINE)
                )
            }
        }
    }
}

@Composable
private fun SecretFriendReminderPage(context: Context, onBack: () -> Unit) {
    val sp = remember { SecretFriendPrefs.preferences(context) }
    val selfWxId = remember {
        runCatching { WeChatApis.contact().account()?.selfWxId() }
            .getOrNull().orEmpty().ifBlank { "未知" }
    }
    SecretFriendSettingsPage(title = "消息提醒", onBack = onBack) {
        item { SmallTitle(text = "消息提醒") }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.NOTIFY),
                    "隐藏密友消息通知",
                    "关闭微信系统通知栏中的密友消息通知（需重启微信后彻底生效）",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.NOTIFY)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.sfSurface(SecretFriendState.Surface.UNREAD),
                    "隐藏密友未读角标",
                    "隐藏密友带来的未读角标和「N 条未读」数量",
                    SecretFriendState.Surface.defaultOf(SecretFriendState.Surface.UNREAD)
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.SF_HIDDEN_VIBRATE,
                    "密友消息专属震动",
                    "密友来消息时触发一次短震动提醒，不影响其它消息通知",
                    false
                )
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.SF_BOLD_TITLE,
                    "密友消息顶部加粗",
                    "密友来消息时让首页顶部微信标题短暂加粗提示",
                    false
                )
            }
        }
        item {
            SettingsCard {
                InfoRow("本机微信识别 ID", selfWxId)
            }
        }
    }
}

@Composable
private fun SecretFriendQuickPage(context: Context, onBack: () -> Unit) {
    val sp = remember { SecretFriendPrefs.preferences(context) }
    var revision by remember { mutableIntStateOf(0) }
    var showTriggerDialog by remember { mutableStateOf(false) }
    var showDurationDialog by remember { mutableStateOf(false) }
    var showPasswordDialog by remember { mutableStateOf(false) }
    var editingCommand by remember { mutableStateOf<SecretFriendCommandSpec?>(null) }
    val clicks = remember(revision) { quickClickCount() }
    val longMs = remember(revision) { quickLongPressMs() }
    val minutes = remember(revision) { showMinutes() }
    val password = remember(revision) {
        SecretFriendPrefs.getString(SecretFriendKeys.SF_QUICK_PASSWORD, "").orEmpty()
    }

    SecretFriendSettingsPage(title = "快捷功能", onBack = onBack) {
        item { SmallTitle(text = "快捷显示") }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.SF_TRIPLE_TAP,
                    "快捷显示隐藏密友",
                    "在微信首页顶部标题上连续点击 $clicks 次或长按 ${longMs}ms，临时显示或恢复隐藏",
                    SecretFriendKeys.DEFAULT_TRIPLE_TAP
                )
                InsetDivider()
                ActionRow(
                    "快捷显示触发方式",
                    "当前连续点击 $clicks 次，或长按 ${longMs}ms 触发"
                ) {
                    showTriggerDialog = true
                }
                InsetDivider()
                ActionRow(
                    "临时显示时长",
                    "临时全部显示 $minutes 分钟，到点自动恢复隐藏"
                ) {
                    showDurationDialog = true
                }
                InsetDivider()
                SwitchRow(
                    sp,
                    SecretFriendKeys.SF_SHAKE_HIDE,
                    "摇一摇恢复隐藏",
                    "临时显示后摇一摇手机立即恢复隐藏",
                    false
                )
            }
        }
        item { SmallTitle(text = "聊天输入框口令") }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.SF_ENABLE_CHAT_COMMANDS,
                    "聊天输入框口令监听",
                    "发送口令后由 Hchat 拦截执行，不把口令发送到聊天；关闭时按普通文字发送",
                    false
                )
            }
        }
        item {
            SettingsCard {
                SecretFriendCommandSpec.all.forEachIndexed { index, spec ->
                    if (index > 0) InsetDivider()
                    ActionRow(
                        spec.title,
                        commandValue(spec)
                    ) {
                        editingCommand = spec
                    }
                }
            }
        }
        item { SmallTitle(text = "解除密码") }
        item {
            SettingsCard {
                ActionRow(
                    "解除密码",
                    if (password.isBlank()) "未设置密码，点击设置数字密码"
                    else "已设置密码，顶部快捷显示需要先输入密码"
                ) {
                    showPasswordDialog = true
                }
            }
        }
        item {
            Text(
                "临时显示期间，会话、通讯录和搜索临时恢复可见；密友聊天记录仍按独立设置隐藏，需要连续点击聊天页遮罩查看。",
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
    }

    if (showTriggerDialog) {
        SecretFriendQuickTriggerDialog(
            currentClicks = clicks,
            currentLongMs = longMs,
            onDismiss = { showTriggerDialog = false },
            onSave = { c, l ->
                sp.edit()
                    .putInt(SecretFriendKeys.SF_QUICK_CLICK_COUNT, c)
                    .putInt(SecretFriendKeys.SF_QUICK_LONG_PRESS_MS, l)
                    .apply()
                revision++
                showTriggerDialog = false
            }
        )
    }
    if (showDurationDialog) {
        SecretFriendNumberDialog(
            title = "临时显示时长",
            label = "分钟",
            summary = "范围 1–1440 分钟",
            initial = minutes.toString(),
            onDismiss = { showDurationDialog = false },
            onSave = { value ->
                val minutesValue = value.toIntOrNull()?.coerceIn(1, 1440) ?: minutes
                sp.edit().putInt(SecretFriendKeys.SF_SHOW_MINUTES, minutesValue).apply()
                revision++
                showDurationDialog = false
            }
        )
    }
    if (showPasswordDialog) {
        SecretFriendPasswordDialog(
            initial = password,
            onDismiss = { showPasswordDialog = false },
            onSave = { value ->
                sp.edit().putString(SecretFriendKeys.SF_QUICK_PASSWORD, value).apply()
                revision++
                showPasswordDialog = false
            }
        )
    }
    editingCommand?.let { spec ->
        SecretFriendCommandDialog(
            title = spec.title,
            initial = commandValue(spec),
            default = spec.defaultValue,
            onDismiss = { editingCommand = null },
            onSave = { value ->
                sp.edit().putString(spec.key, value.ifBlank { spec.defaultValue }).apply()
                revision++
                editingCommand = null
            }
        )
    }
}

@Composable
private fun SecretFriendDiagnosticsPage(context: Context, onBack: () -> Unit) {
    val sp = remember { SecretFriendPrefs.preferences(context) }
    val hostVersion = remember {
        runCatching { WeChatApis.version()?.current()?.displayVersion() }
            .getOrNull().orEmpty().ifBlank { "未知" }
    }
    val status = remember { secretFriendStatus() }
    SecretFriendSettingsPage(title = "适配诊断", onBack = onBack) {
        item { SmallTitle(text = "运行状态") }
        item {
            SettingsCard {
                InfoRow("宿主版本", hostVersion)
                InsetDivider()
                InfoRow("已隐身", "${SecretFriendState.hidden().size} 人")
                InsetDivider()
                InfoRow("当前状态", status)
                InsetDivider()
                InfoRow("SQL 过滤命中", "${SecretFriendSql.hitCount()} 次")
            }
        }
        item {
            SettingsCard {
                SwitchRow(
                    sp,
                    SecretFriendKeys.SF_DEBUG_SQL,
                    "调试：打印 SQL 形状",
                    "排查「改了不生效」时打开，日志前缀 sf-probe；正常使用请关闭",
                    false
                )
            }
        }
    }
}

@Composable
private fun SecretFriendSettingsPage(
    title: String,
    onBack: () -> Unit,
    content: LazyListScope.() -> Unit
) {
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    PageScaffold(
        title = title,
        largeTitle = title,
        scrollBehavior = scrollBehavior,
        onBack = onBack,
        bottomBar = { BottomActionBar("返回", onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            state = listState,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 84.dp
            )
        ) {
            content()
        }
    }
}

@Composable
private fun SecretFriendQuickTriggerDialog(
    currentClicks: Int,
    currentLongMs: Int,
    onDismiss: () -> Unit,
    onSave: (Int, Int) -> Unit
) {
    var clicksText by remember { mutableStateOf(currentClicks.toString()) }
    var longText by remember { mutableStateOf(currentLongMs.toString()) }
    WindowDialog(
        show = true,
        title = "快捷显示触发方式",
        onDismissRequest = onDismiss,
        content = {
            Column {
                InputRow(
                    title = "连续点击次数",
                    summary = "在首页微信标题上连续点击达到此次数触发（2–8 次）",
                    value = clicksText,
                    onValueChange = { clicksText = it.filter { ch -> ch.isDigit() }.take(2) }
                )
                InputRow(
                    title = "长按时间（毫秒）",
                    summary = "长按微信标题达到此时间触发（500–3000ms）",
                    value = longText,
                    onValueChange = { longText = it.filter { ch -> ch.isDigit() }.take(4) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                    TextButton(
                        text = "保存",
                        onClick = {
                            val clicks = clicksText.toIntOrNull()?.coerceIn(2, 8) ?: currentClicks
                            val longMs = longText.toIntOrNull()?.coerceIn(500, 3000) ?: currentLongMs
                            onSave(clicks, longMs)
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                }
            }
        }
    )
}

@Composable
private fun SecretFriendChatHistoryConfigDialog(
    currentClicks: Int,
    currentWindow: Int,
    onDismiss: () -> Unit,
    onSave: (Int, Int) -> Unit
) {
    var clicksText by remember { mutableStateOf(currentClicks.toString()) }
    var windowText by remember { mutableStateOf(currentWindow.toString()) }
    WindowDialog(
        show = true,
        title = "聊天记录快速解除",
        onDismissRequest = onDismiss,
        content = {
            Column {
                InputRow(
                    title = "快速解除点击次数",
                    summary = "在聊天记录遮罩上连续点击达到此次数显示（2–8 次）",
                    value = clicksText,
                    onValueChange = { clicksText = it.filter { ch -> ch.isDigit() }.take(2) }
                )
                InputRow(
                    title = "点击时间窗口（毫秒）",
                    summary = "每次点击间隔在此窗口内才计数（300–5000ms）",
                    value = windowText,
                    onValueChange = { windowText = it.filter { ch -> ch.isDigit() }.take(4) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                    TextButton(
                        text = "保存",
                        onClick = {
                            val clicks = clicksText.toIntOrNull()?.coerceIn(2, 8) ?: currentClicks
                            val window = windowText.toIntOrNull()?.coerceIn(300, 5000) ?: currentWindow
                            onSave(clicks, window)
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                }
            }
        }
    )
}

@Composable
private fun SecretFriendNumberDialog(
    title: String,
    label: String,
    summary: String,
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    WindowDialog(
        show = true,
        title = title,
        onDismissRequest = onDismiss,
        content = {
            Column {
                InputRow(
                    title = label,
                    summary = summary,
                    value = text,
                    onValueChange = { text = it.filter { ch -> ch.isDigit() }.take(4) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                    TextButton(
                        text = "保存",
                        onClick = { onSave(text) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                }
            }
        }
    )
}

@Composable
private fun SecretFriendPasswordDialog(
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    WindowDialog(
        show = true,
        title = "解除密码",
        onDismissRequest = onDismiss,
        content = {
            Column {
                InputRow(
                    title = "数字密码",
                    summary = "顶部快捷显示需要先输入此密码；留空保存表示清除密码",
                    value = text,
                    onValueChange = { text = it.filter { ch -> ch.isDigit() }.take(12) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                    TextButton(
                        text = "保存",
                        onClick = { onSave(text) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                }
            }
        }
    )
}

@Composable
private fun SecretFriendCommandDialog(
    title: String,
    initial: String,
    default: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    WindowDialog(
        show = true,
        title = "自定义$title",
        onDismissRequest = onDismiss,
        content = {
            Column {
                InputRow(
                    title = title,
                    summary = "输入发送后由 Hchat 拦截的文本，留空保存恢复默认 $default",
                    value = text,
                    onValueChange = { text = it.replace("\n", "").take(32) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                    TextButton(
                        text = "保存",
                        onClick = { onSave(text.trim()) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                }
            }
        }
    )
}

private data class SecretFriendCommandSpec(
    val key: String,
    val title: String,
    val defaultValue: String
) {
    companion object {
        val all = listOf(
            SecretFriendCommandSpec(
                SecretFriendKeys.SF_COMMAND_ADD,
                "加入密友口令",
                SecretFriendKeys.DEFAULT_COMMAND_ADD
            ),
            SecretFriendCommandSpec(
                SecretFriendKeys.SF_COMMAND_DEL,
                "移出密友口令",
                SecretFriendKeys.DEFAULT_COMMAND_DEL
            ),
            SecretFriendCommandSpec(
                SecretFriendKeys.SF_COMMAND_HIDE,
                "隐藏聊天记录口令",
                SecretFriendKeys.DEFAULT_COMMAND_HIDE
            ),
            SecretFriendCommandSpec(
                SecretFriendKeys.SF_COMMAND_SHOW,
                "显示聊天记录口令",
                SecretFriendKeys.DEFAULT_COMMAND_SHOW
            ),
            SecretFriendCommandSpec(
                SecretFriendKeys.SF_COMMAND_COPY_ID,
                "复制会话 ID 口令",
                SecretFriendKeys.DEFAULT_COMMAND_COPY_ID
            )
        )
    }
}

@Composable
private fun SecretFriendConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    WindowDialog(
        show = true,
        title = title,
        onDismissRequest = onDismiss,
        content = {
            Column {
                Text(
                    text = message,
                    color = MiuixTheme.colorScheme.onSurface,
                    fontSize = 14.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                    TextButton(
                        text = confirmText,
                        onClick = onConfirm,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                }
            }
        }
    )
}

private fun secretFriendStatus(): String = when {
    !SecretFriendState.masterOn() -> "总开关关闭，所有隐藏面都不生效"
    SecretFriendState.hidden().isEmpty() -> "名单为空，先在名单管理中添加密友"
    SecretFriendState.isTemporarilyShown() ->
        "临时显示中，剩余 ${SecretFriendState.shownRemainingMinutes()} 分钟"
    else -> "已隐身 ${SecretFriendState.hidden().size} 人"
}

private fun quickClickCount(): Int = SecretFriendPrefs.getInt(
    SecretFriendKeys.SF_QUICK_CLICK_COUNT,
    SecretFriendKeys.DEFAULT_QUICK_CLICK_COUNT
).coerceIn(2, 8)

private fun quickLongPressMs(): Int = SecretFriendPrefs.getInt(
    SecretFriendKeys.SF_QUICK_LONG_PRESS_MS,
    SecretFriendKeys.DEFAULT_QUICK_LONG_PRESS_MS
).coerceIn(500, 3000)

private fun showMinutes(): Int = SecretFriendPrefs.getInt(
    SecretFriendKeys.SF_SHOW_MINUTES, 10
).coerceIn(1, 1440)

private fun chatHistoryClicks(): Int = SecretFriendPrefs.getInt(
    SecretFriendKeys.SF_CHAT_HISTORY_CLICK_COUNT,
    SecretFriendKeys.DEFAULT_CHAT_HISTORY_CLICK_COUNT
).coerceIn(2, 8)

private fun chatHistoryWindowMs(): Int = SecretFriendPrefs.getInt(
    SecretFriendKeys.SF_CHAT_HISTORY_WINDOW_MS,
    SecretFriendKeys.DEFAULT_CHAT_HISTORY_WINDOW_MS
).coerceIn(300, 5000)

private fun commandValue(spec: SecretFriendCommandSpec): String =
    SecretFriendPrefs.getString(spec.key, spec.defaultValue)
        .orEmpty().trim().ifBlank { spec.defaultValue }
