package h.Hchat.ui.miuix

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import h.Hchat.hooks.items.groupmanage.GroupBatch
import h.Hchat.hooks.items.groupmanage.GroupCandidates
import h.Hchat.hooks.items.groupmanage.GroupManagementSettings
import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.utils.HLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun AutoJoinGroupPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    var enabled by remember(context) { mutableStateOf(GroupManagementSettings.enabledSince(context) > 0L) }
    GroupPage(provider, onBack) {
        item {
            SettingsCard {
                SwitchRow(enabled, provider.title(), provider.subtitle()) { checked ->
                    GroupManagementSettings.setAutoJoinEnabled(context, checked)
                    enabled = checked
                }
            }
        }
    }
}

@Composable
internal fun GroupBatchPage(
    context: Context,
    provider: FeatureSettingsProvider,
    batch: GroupBatch,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val deleting = batch == GroupBatch.DELETE
    val stop = remember { AtomicBoolean() }
    var reload by remember { mutableIntStateOf(0) }
    var candidates by remember { mutableStateOf<GroupCandidates?>(null) }
    var options by remember { mutableStateOf(emptyList<ContactOption>()) }
    var pending by remember { mutableStateOf(emptyList<ContactOption>()) }
    var status by remember { mutableStateOf<String?>(null) }
    var total by remember { mutableIntStateOf(0) }
    var completed by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }

    LaunchedEffect(batch, reload) {
        status = null
        total = 0
        completed = 0
        try {
            val result = batch.scan()
            options = withContext(Dispatchers.IO) {
                sortPickerContacts(result.groups.mapNotNull { it.toOption(group = true) })
            }
            if (options.isNotEmpty()) {
                candidates = result
            } else {
                status = if (deleting) "没有找到无效群" else "没有找到尚未保存的群聊"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            HLog.e("[Hchat:GroupManagement] 群聊扫描失败", e)
            status = "读取群聊失败，请稍后重试"
        }
    }

    val selection = candidates
    if (selection != null) {
        val request = remember(provider) {
            ContactPickerRequest(provider.title(), ContactPickerMode.GROUPS, true, "", {})
        }
        fun start(picked: List<ContactOption>) {
            if (running || picked.isEmpty()) return
            val ids = picked.mapTo(linkedSetOf()) { it.id }
            pending = emptyList()
            candidates = null
            options = emptyList()
            total = ids.size
            status = "正在核对所选群聊…"
            running = true
            stop.set(false)
            scope.launch {
                try {
                    status = batch.execute(selection, ids, stop::get) {
                        completed = it
                        if (!stop.get()) status = "正在处理群聊…"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    HLog.e("[Hchat:GroupManagement] 批量操作失败", e)
                    status = "操作中断，请重新扫描"
                } finally {
                    running = false
                }
            }
        }
        ContactPickerPage(
            context = context,
            request = request,
            onBack = onBack,
            candidates = options,
            multiConfirmText = if (deleting) "删除" else "保存"
        ) { picked ->
            when {
                picked.isEmpty() -> Toast.makeText(context, "请选择群聊", Toast.LENGTH_SHORT).show()
                deleting -> pending = picked
                else -> start(picked)
            }
        }
        BatchDeleteConfirmDialog(
            show = pending.isNotEmpty(),
            message = "将从会话列表和通讯录移除所选的 ${pending.size} 个群，保留聊天记录。无效群可能包含你主动退出的群，请核对名单。",
            labels = pending.map { it.label },
            onDismiss = { pending = emptyList() },
            onConfirm = { start(pending) }
        )
        return
    }

    GroupPage(provider, onBack = {
        stop.set(true)
        onBack()
    }) {
        item {
            SettingsCard {
                InfoRow("状态", status ?: "正在扫描群聊…")
                if (total > 0) {
                    InsetDivider()
                    InfoRow("已提交", "$completed / $total")
                }
                if (running) {
                    InsetDivider()
                    ActionRow("停止处理", "保留已提交的操作") {
                        stop.set(true)
                        status = "正在停止…"
                    }
                } else if (status != null) {
                    InsetDivider()
                    ActionRow("重新扫描", "") { reload++ }
                }
            }
        }
    }
}

@Composable
private fun GroupPage(provider: FeatureSettingsProvider, onBack: () -> Unit, content: LazyListScope.() -> Unit) {
    val scroll = MiuixScrollBehavior()
    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scroll,
        bottomBar = { BottomActionBar("返回", onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 84.dp
            ),
            content = content
        )
    }
}
