package h.Hchat.hooks.items.secretfriend

import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.PopupWindow
import android.widget.TextView
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.MethodHook
import h.Hchat.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * 微信内存列表型页面的密友隐藏兜底：
 *  - 全局搜索（FTSMainUI）和分享选择聊天（SelectConversationUI）的结果很多时候来自内存缓存/
 *    FTS 映射表，不会经过可改写的 rconversation 查询；
 *  - 这两个页面在密友开启时会周期性扫描可见行，只隐藏命中密友昵称/备注/ID 的结果行，
 *    不修改微信数据库，也不影响正常群聊本身。
 */
internal object SecretFriendUiFilter {
    private enum class Mode { SEARCH, EXACT, CHAT_AT }

    private class NameSnapshot(
        val ids: Set<String>,
        val names: Set<String>
    )

    private val main = Handler(Looper.getMainLooper())
    private data class HiddenRowState(
        val visibility: Int,
        val minimumHeight: Int,
        val layoutHeight: Int?
    )

    private val hiddenRows = Collections.synchronizedMap(WeakHashMap<View, HiddenRowState>())
    private val trackedWindowRoots = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val resumedActivities = Collections.synchronizedMap(WeakHashMap<Activity, Boolean>())
    @Volatile private var currentActivity: WeakReference<Activity>? = null
    @Volatile private var installed = false
    @Volatile private var scanScheduled = false
    @Volatile private var chatActive = false
    @Volatile private var cachedIds: Set<String> = emptySet()
    @Volatile private var cachedNames: Set<String> = emptySet()

    private val scanRunnable = object : Runnable {
        override fun run() {
            scanScheduled = false
            val activity = currentActivity?.get()
            val activities = synchronized(resumedActivities) {
                resumedActivities.keys.filter { it != null && !it.isFinishing && !it.isDestroyed }
            }
            if (activity == null || activity.isFinishing || activity.isDestroyed || activities.isEmpty()) {
                restoreHiddenRows()
                return
            }
            if (!SecretFriendState.masterOn()) {
                restoreHiddenRows()
                scheduleNext()
                return
            }
            val target = activities.firstNotNullOfOrNull { candidate ->
                val candidateMode = modeFor(candidate) ?: return@firstNotNullOfOrNull null
                val candidateEnabled = when (candidateMode) {
                    Mode.SEARCH -> SecretFriendState.surfaceOn(SecretFriendState.Surface.SEARCH)
                    Mode.EXACT -> SecretFriendState.surfaceOn(SecretFriendState.Surface.SHARE_SELECT)
                    Mode.CHAT_AT -> SecretFriendState.surfaceOn(SecretFriendState.Surface.AT_PICKER)
                }
                if (candidateEnabled) candidate to candidateMode else null
            }
            if (target == null) {
                restoreHiddenRows()
                return
            }
            val (targetActivity, mode) = target
            val snapshot = snapshotNames()
            var pickerVisible = false
            if (snapshot.names.isNotEmpty()) {
                if (mode == Mode.CHAT_AT) {
                    // 聊天/输入框/@成员弹窗在 LauncherUI 和 HalfScreenTransparentActivity 等多个窗口里，
                    // 遍历当前 resumed 的全部 decor 以及 WindowManager 跟踪到的弹窗根视图。
                    var matched = false
                    val roots = ArrayList<View>()
                    for (candidate in activities) {
                        candidate.window?.decorView?.let { roots += it }
                    }
                    synchronized(trackedWindowRoots) {
                        roots += trackedWindowRoots.keys.filterNotNull()
                    }
                    for (root in roots) {
                        val markerTop = findAtSomeoneMarkerTop(root) ?: continue
                        scanTree(root, snapshot, mode, markerTop)
                        matched = true
                        break
                    }
                    if (!matched) restoreHiddenRows()
                    pickerVisible = matched
                } else {
                    targetActivity.window?.decorView?.let { scanTree(it, snapshot, mode, 0) }
                }
            }
            // 聊天页平时没有 @ 选择器时不频繁遍历视图树；发现选择器后提高扫描频率。
            scheduleNext(if (mode == Mode.CHAT_AT && !pickerVisible) 650L else 180L)
        }
    }

    @Synchronized
    fun install(classLoader: ClassLoader) {
        if (installed) return
        val resumeInstalled = SecretFriendHooks.hookAll(Activity::class.java, "onResume", resumeHook)
        val pauseInstalled = SecretFriendHooks.hookAll(Activity::class.java, "onPause", pauseHook)
        val rootClass = runCatching {
            KavaReflector.loadClass("android.view.ViewRootImpl", classLoader)
        }.getOrNull()
        val setView = rootClass?.let { KavaReflector.declaredMethods(it) }?.firstOrNull {
            it.name == "setView" && it.parameterCount >= 1 && it.parameterTypes[0] == View::class.java
        }
        if (setView != null) runCatching { SecretFriendHooks.hook(setView, windowRootHook) }
        for (managerName in listOf(
            "android.view.WindowManagerGlobal",
            "android.view.WindowManagerImpl"
        )) {
            val managerClass = runCatching {
                KavaReflector.loadClass(managerName, classLoader)
            }.getOrNull() ?: continue
            KavaReflector.declaredMethods(managerClass)
                .filter {
                    it.name == "addView" && it.parameterCount >= 1 &&
                        it.parameterTypes[0] == View::class.java
                }
                .forEach { method ->
                    runCatching { SecretFriendHooks.hook(method, windowAddHook) }
                }
        }
        SecretFriendHooks.hookAll(Dialog::class.java, "show", dialogShowHook)
        SecretFriendHooks.hookAll(PopupWindow::class.java, "showAtLocation", popupShowHook)
        installed = resumeInstalled + pauseInstalled > 0
        if (installed) SecretFriendLog.i("sf-ui-filter: 已安装内存结果页过滤")
    }

    fun destroy() {
        currentActivity = null
        chatActive = false
        resumedActivities.clear()
        main.removeCallbacks(scanRunnable)
        scanScheduled = false
        restoreHiddenRows()
        trackedWindowRoots.clear()
    }

    fun onChatPageChanged(isEnter: Boolean) {
        chatActive = isEnter
        if (!isEnter) {
            restoreHiddenRows()
            return
        }
        val activity = WeChatApis.currentActivity()?.currentActivity() ?: currentActivity?.get()
        if (activity != null) {
            currentActivity = WeakReference(activity)
            if (SecretFriendState.masterOn()) scheduleNext()
        } else {
            main.postDelayed({
                if (!chatActive) return@postDelayed
                val late = WeChatApis.currentActivity()?.currentActivity() ?: return@postDelayed
                currentActivity = WeakReference(late)
                if (SecretFriendState.masterOn()) scheduleNext()
            }, 120L)
        }
    }

    private val resumeHook = object : MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            val activity = param.thisObject as? Activity ?: return
            resumedActivities[activity] = true
            currentActivity = WeakReference(activity)
            if (!SecretFriendState.masterOn()) return
            scheduleNext()
        }
    }

    private val windowRootHook = object : MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            val root = param.args?.getOrNull(0) as? View ?: return
            trackedWindowRoots[root] = true
        }
    }

    private val windowAddHook = object : MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            val root = param.args?.getOrNull(0) as? View ?: return
            trackedWindowRoots[root] = true
        }
    }

    private val dialogShowHook = object : MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            val dialog = param.thisObject as? Dialog ?: return
            dialog.window?.decorView?.let { trackedWindowRoots[it] = true }
        }
    }

    private val popupShowHook = object : MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            val popup = param.thisObject as? PopupWindow ?: return
            popup.contentView?.let {
                trackedWindowRoots[it] = true
                trackedWindowRoots[it.rootView] = true
            }
        }
    }

    private val pauseHook = object : MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            val activity = param.thisObject as? Activity ?: return
            resumedActivities.remove(activity)
            if (currentActivity?.get() === activity) {
                currentActivity = synchronized(resumedActivities) {
                    resumedActivities.keys.firstOrNull { it != null }?.let { WeakReference(it) }
                }
            }
            if (resumedActivities.isEmpty()) {
                main.removeCallbacks(scanRunnable)
                scanScheduled = false
                restoreHiddenRows()
            }
        }
    }

    private fun modeFor(activity: Activity): Mode? {
        val name = activity.javaClass.name
        if (chatActive && (name.endsWith(".ui.LauncherUI") ||
                name.endsWith(".ui.halfscreen.HalfScreenTransparentActivity"))
        ) return Mode.CHAT_AT
        // 8.0.81 普通消息使用微信原生「转发」时打开的是 MvvmContactListUI，
        // 旧版/部分入口仍是 SelectConversationUI，两种分享选择页都要过滤。
        if (name == "com.tencent.mm.ui.transmit.SelectConversationUI" ||
            name == "com.tencent.mm.ui.mvvm.MvvmContactListUI"
        ) return Mode.EXACT
        if (name.contains("fts", ignoreCase = true) || name.contains("Search", ignoreCase = true)) {
            return Mode.SEARCH
        }
        return null
    }

    private fun scheduleNext(delayMs: Long = 180L) {
        if (scanScheduled) return
        scanScheduled = true
        main.postDelayed(scanRunnable, delayMs)
    }

    private fun snapshotNames(): NameSnapshot {
        val ids = SecretFriendState.hidden()
        if (ids == cachedIds) return NameSnapshot(cachedIds, cachedNames)
        val names = linkedSetOf<String>()
        for (id in ids) {
            if (id.isNotBlank()) names += id
            val display = runCatching {
                WeChatApis.contact().contacts()?.getDisplayName(id)
            }.getOrNull().orEmpty().trim()
            if (display.isNotBlank()) names += display
        }
        cachedIds = ids
        cachedNames = names
        return NameSnapshot(ids, names)
    }

    private fun scanTree(view: View, snapshot: NameSnapshot, mode: Mode, minTop: Int = 0) {
        if (view.visibility != View.VISIBLE) return
        if (view is TextView && view !is EditText) {
            val text = view.text?.toString()?.trim().orEmpty()
            val belowMarker = mode != Mode.CHAT_AT || viewTopOnScreen(view) >= minTop
            if (belowMarker && text.isNotBlank() && matches(text, snapshot, mode)) {
                val row = findRow(view)
                if (row != null) hideRow(row)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                scanTree(child, snapshot, mode, minTop)
            }
        }
    }

    private fun viewTopOnScreen(view: View): Int {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return location[1]
    }

    private fun findAtSomeoneMarkerTop(view: View): Int? {
        if (view.visibility != View.VISIBLE) return null
        if (view is TextView && view !is EditText) {
            val text = view.text?.toString().orEmpty()
            if (text.contains("选择提醒的人") || text.contains("最常提醒")) {
                return viewTopOnScreen(view)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                val found = findAtSomeoneMarkerTop(child)
                if (found != null) return found
            }
        }
        return null
    }

    private fun matches(text: String, snapshot: NameSnapshot, mode: Mode): Boolean {
        for (name in snapshot.names) {
            if (text == name) return true
            if (mode == Mode.EXACT || mode == Mode.CHAT_AT) continue
            // 全局搜索：密友在群聊中的成员命中、@ 消息命中、群聊标题以密友昵称开头的结果。
            if (text.startsWith("包含:") || text.startsWith("包含：")) {
                val member = text.substringAfter(':').substringAfter('：').trim()
                if (member == name) return true
            }
            if (text.startsWith("@$name")) return true
            if (text.startsWith("$name、") && (text.contains("(") || text.contains("（"))) return true
            if (text.startsWith("$name(") || text.startsWith("$name（")) return true
        }
        return false
    }

    private fun findRow(textView: View): View? {
        var child: View = textView
        var parent = textView.parent
        var clickableCandidate: View? = null
        var depth = 0
        while (parent is View && depth < 14) {
            val parentName = parent.javaClass.name
            if (parentName.contains("RecyclerView") ||
                parentName.contains("ListView") ||
                parentName.contains("GridView") ||
                parentName.endsWith("AbsListView")
            ) {
                return child
            }
            if (parent.isClickable && parent.visibility == View.VISIBLE) {
                val h = parent.height
                if (h > 0 && h < 700) clickableCandidate = parent
            }
            child = parent
            parent = parent.parent
            depth++
        }
        return clickableCandidate
    }

    private fun hideRow(row: View) {
        if (hiddenRows.containsKey(row)) return
        val lp = row.layoutParams
        hiddenRows[row] = HiddenRowState(row.visibility, row.minimumHeight, lp?.height)
        row.visibility = View.GONE
        row.minimumHeight = 0
        if (lp != null) {
            lp.height = 0
            row.layoutParams = lp
        }
        row.requestLayout()
        SecretFriendLog.i("sf-ui-filter: 隐藏结果行 ${row.javaClass.simpleName}")
    }

    private fun restoreHiddenRows() {
        val snapshot = synchronized(hiddenRows) {
            val copy = hiddenRows.entries.map { it.key to it.value }
            hiddenRows.clear()
            copy
        }
        snapshot.forEach { (view, state) ->
            runCatching {
                view.visibility = state.visibility
                view.minimumHeight = state.minimumHeight
                val lp = view.layoutParams
                if (lp != null && state.layoutHeight != null) {
                    lp.height = state.layoutHeight
                    view.layoutParams = lp
                }
                view.requestLayout()
            }
        }
    }
}
