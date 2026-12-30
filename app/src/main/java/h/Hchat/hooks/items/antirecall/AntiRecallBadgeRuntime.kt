package h.Hchat.hooks.items.antirecall

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.RelativeLayout
import android.widget.TextView
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.hooks.core.MethodHook
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog
import h.Hchat.utils.KavaReflector
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher

/**
 * 防撤回的第二种提示方式：保留原消息，但把气泡内容淡化，并在气泡外侧底部显示「已撤回」小字。
 * 位置和挂载方式参考 WeKit 的 AntiMessageRecall：不使用固定偏移，而是在预绘制时按气泡的真实屏幕位置定位。
 */
internal object AntiRecallBadgeRuntime {
    private const val TAG = "[Hchat:AntiRecallBadge]"
    private const val RECORD_SEPARATOR = "\u001F"
    private const val BADGE_TAG = "hchat_anti_recall_badge"
    private const val RECALL_ALPHA = 0.4f
    private const val BADGE_GAP_DP = 4f
    private const val BADGE_PADDING_H_DP = 8f
    private const val BADGE_PADDING_V_DP = 3f
    private const val BADGE_RADIUS_DP = 14f
    private const val BADGE_TEXT_SIZE = 12f
    private const val MAX_RECALLED_RECORDS = 4096
    private const val KEY_RECALLED_RECORDS = "anti_recall_badge_records"

    private data class BoundMessage(
        val talker: String,
        val msgSvrId: Long,
        val msgId: Long,
        val isSelf: Boolean
    )

    private class BadgeState(
        val view: TextView,
        var anchor: View,
        val isSelf: Boolean,
        var originalAlpha: Float,
        val preDraw: ViewTreeObserver.OnPreDrawListener,
        val rowLocation: IntArray = IntArray(2),
        val anchorLocation: IntArray = IntArray(2),
        var layoutSettled: Boolean = false
    )

    private val boundMessages = Collections.synchronizedMap(WeakHashMap<View, BoundMessage>())
    private val boundHolders = Collections.synchronizedMap(WeakHashMap<View, Any>())
    private val badges = Collections.synchronizedMap(WeakHashMap<View, BadgeState>())
    private val fieldCache = Collections.synchronizedMap(WeakHashMap<Class<*>, List<Field>>())
    private val holderMainContainerCache = Collections.synchronizedMap(WeakHashMap<Class<*>, Method>())
    @Volatile private var installed = false

    @Synchronized
    fun install(context: FeatureContext): Boolean {
        if (installed) return true
        val method = locateMessageBindMethod(context) ?: run {
            HLog.e("$TAG 未找到 MvvmChattingItem.onBindView")
            return false
        }
        return runCatching {
            HookRegistry.get().hook(method, object : MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching { onMessageBound(context, param) }
                        .onFailure { HLog.e("$TAG 绑定已撤回小字失败", it) }
                }
            })
            installed = true
            true
        }.getOrElse {
            HLog.e("$TAG 安装已撤回小字 Hook 失败", it)
            false
        }
    }

    fun markRecalled(context: Context, talker: String, svrId: Long, info: Any?) {
        if (!isEnabled(context)) return
        val keys = linkedSetOf<String>()
        val message = readValue(info, "message")
        if (message != null) {
            val messageTalker = readString(message, "getTalker", "field_talker", "talker").ifBlank { talker }
            val messageSvrId = readLong(message, "getMsgSvrId", "field_msgSvrId", "msgSvrId") ?: 0L
            val messageId = readLong(message, "getMsgId", "field_msgId", "msgId") ?: 0L
            if (messageSvrId > 0L) keys.add(serverKey(messageTalker, messageSvrId))
            if (messageId > 0L) keys.add(localKey(messageTalker, messageId))
        }
        val originSvrId = readLong(info, "originSvrId") ?: 0L
        if (originSvrId > 0L) keys.add(serverKey(talker, originSvrId))
        if (svrId > 0L) keys.add(serverKey(talker, svrId))
        if (keys.isEmpty()) return
        val prefs = prefs(context)
        val existing = prefs.getStringSet(KEY_RECALLED_RECORDS, emptySet()).orEmpty().toMutableSet()
        existing.addAll(keys)
        if (existing.size > MAX_RECALLED_RECORDS) {
            val iterator = existing.iterator()
            repeat(existing.size - MAX_RECALLED_RECORDS) {
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
        }
        prefs.edit().putStringSet(KEY_RECALLED_RECORDS, existing).apply()
        refreshBoundViews(context, keys)
    }

    /** 提示方式从气泡小字切回下方提示时，把已经挂上的小字恢复。 */
    fun clearAll() {
        synchronized(badges) {
            badges.keys.toList().forEach { clearBadge(it) }
        }
    }

    private fun onMessageBound(context: FeatureContext, param: MethodHook.MethodHookParam) {
        val args = param.args ?: return
        val holder = args.getOrNull(0)?.takeIf { findRootView(it) != null }
            ?: args.firstOrNull { it != null && findRootView(it) != null }
            ?: return
        val row = messageRowRoot(findRootView(holder) ?: return)
        val bound = resolveNativeMessage(args.getOrNull(1))
            ?: resolveMessageFromAdapter(param.thisObject, args)
        if (bound == null) {
            boundMessages.remove(row)
            boundHolders.remove(row)
            clearBadge(row)
            return
        }
        val talker = readString(bound, "getTalker", "field_talker", "talker")
        val msgSvrId = readLong(bound, "getMsgSvrId", "field_msgSvrId", "msgSvrId") ?: 0L
        val msgId = readLong(bound, "getMsgId", "field_msgId", "msgId") ?: 0L
        val isSelf = (readLong(bound, "getIsSend", "field_isSend", "isSend") ?: 0L) != 0L
        val message = BoundMessage(talker, msgSvrId, msgId, isSelf)
        boundMessages[row] = message
        boundHolders[row] = holder
        if (!isBadgeMode(context.hostContext()) || !isRecalled(context.hostContext(), message)) {
            clearBadge(row)
            return
        }
        applyBadge(row, message, holder)
    }

    private fun refreshBoundViews(context: Context, keys: Set<String>) {
        val snapshot = synchronized(boundMessages) {
            boundMessages.entries.map { it.key to it.value }
        }
        snapshot.forEach { (view, message) ->
            if (!isBadgeMode(context)) return@forEach
            if (!isRecalled(context, message)) return@forEach
            view.post {
                val current = boundMessages[view]
                if (current == message && isBadgeMode(context) && isRecalled(context, current)) {
                    applyBadge(view, current, boundHolders[view])
                }
            }
        }
    }

    private fun isRecalled(context: Context, message: BoundMessage): Boolean {
        val records = prefs(context).getStringSet(KEY_RECALLED_RECORDS, emptySet()).orEmpty()
        return (message.msgSvrId > 0L && serverKey(message.talker, message.msgSvrId) in records) ||
            (message.msgId > 0L && localKey(message.talker, message.msgId) in records)
    }

    private fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(AntiRecallSettings.KEY_ENABLE, AntiRecallSettings.DEFAULT_ENABLE)

    private fun isBadgeMode(context: Context): Boolean {
        val sp = prefs(context)
        return sp.getBoolean(AntiRecallSettings.KEY_ENABLE, AntiRecallSettings.DEFAULT_ENABLE) &&
            sp.getBoolean(AntiRecallSettings.KEY_SHOW_NOTICE, AntiRecallSettings.DEFAULT_SHOW_NOTICE) &&
            sp.getString(AntiRecallSettings.KEY_NOTICE_STYLE, AntiRecallSettings.DEFAULT_NOTICE_STYLE) ==
            AntiRecallSettings.NOTICE_STYLE_BADGE
    }

    private fun prefs(context: Context) = HchatStorage.preferences(context, AntiRecallSettings.PREFS_NAME)

    private fun serverKey(talker: String, svrId: Long): String = "s|$talker$RECORD_SEPARATOR$svrId"
    private fun localKey(talker: String, msgId: Long): String = "l|$talker$RECORD_SEPARATOR$msgId"

    private fun applyBadge(row: View, message: BoundMessage, holder: Any?) {
        val content = findMessageContent(row, holder) ?: return
        val existing = badges[row]
        if (existing != null && existing.anchor === content && existing.isSelf == message.isSelf) return
        clearBadge(row)
        val rowGroup = row as? ViewGroup ?: return
        val context = row.context
        val badge = TextView(context).apply {
            tag = BADGE_TAG
            text = "已撤回"
            textSize = BADGE_TEXT_SIZE
            setTextColor(Color.WHITE)
            includeFontPadding = false
            gravity = android.view.Gravity.CENTER
            setPadding(dp(context, BADGE_PADDING_H_DP), dp(context, BADGE_PADDING_V_DP),
                dp(context, BADGE_PADDING_H_DP), dp(context, BADGE_PADDING_V_DP))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, BADGE_RADIUS_DP).toFloat()
                setColor(Color.parseColor("#7A7A7A"))
            }
        }
        val params = if (rowGroup is RelativeLayout) {
            RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        } else {
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        rowGroup.addView(badge, params)
        val originalAlpha = content.alpha.takeIf { it != 0f } ?: 1f
        content.alpha = RECALL_ALPHA
        val listener = ViewTreeObserver.OnPreDrawListener {
            badges[row]?.let { positionBadge(row, it) }
            true
        }
        row.viewTreeObserver.addOnPreDrawListener(listener)
        badges[row] = BadgeState(
            badge, content, message.isSelf, originalAlpha, listener,
            layoutSettled = row.width > 0 && content.width > 0 &&
                content.width < (row.width * 0.9f).toInt()
        )
    }

    private fun clearBadge(row: View) {
        val state = badges.remove(row) ?: return
        row.viewTreeObserver.removeOnPreDrawListener(state.preDraw)
        (state.view.parent as? ViewGroup)?.removeView(state.view)
        if (state.anchor.alpha == RECALL_ALPHA) state.anchor.alpha = state.originalAlpha
    }

    private fun positionBadge(row: View, state: BadgeState) {
        if (!row.isAttachedToWindow || row.width == 0) return
        // afterHookedMethod 发生在首帧布局前：此时宽度可能都是 0，初始锚点可能是整行容器。
        // 第一帧有实际尺寸后按最终宽度重选一次，并在锚点被合并成全行时重新定位。
        val needsReselect = !state.layoutSettled ||
            !state.anchor.isAttachedToWindow || state.anchor.width == 0 ||
            !isViewWithinRow(state.anchor, row) ||
            state.anchor === row ||
            (row.width > 0 && state.anchor.width >= (row.width * 0.9f).toInt())
        if (needsReselect) {
            val candidate = findMessageContent(row, boundHolders[row])
            if (candidate != null && candidate.width > 0 && candidate !== state.anchor) {
                if (state.anchor.alpha == RECALL_ALPHA) state.anchor.alpha = state.originalAlpha
                val candidateAlpha = candidate.alpha.takeIf { it != 0f } ?: 1f
                candidate.alpha = RECALL_ALPHA
                state.anchor = candidate
                state.originalAlpha = candidateAlpha
            }
            if (candidate != null && candidate.width > 0) state.layoutSettled = true
        }
        var anchor = state.anchor
        if (!anchor.isAttachedToWindow || anchor.width == 0) {
            val candidate = findMessageContent(row, boundHolders[row]) ?: return
            if (candidate === state.anchor) return
            if (state.anchor.alpha == RECALL_ALPHA) state.anchor.alpha = state.originalAlpha
            state.originalAlpha = candidate.alpha.takeIf { it != 0f } ?: 1f
            candidate.alpha = RECALL_ALPHA
            state.anchor = candidate
            anchor = candidate
        }
        val badge = state.view
        val width = badge.measuredWidth
        val height = badge.measuredHeight
        if (width == 0 || height == 0) return
        row.getLocationOnScreen(state.rowLocation)
        anchor.getLocationOnScreen(state.anchorLocation)
        val anchorLeft = state.anchorLocation[0] - state.rowLocation[0]
        val anchorRight = anchorLeft + anchor.width
        val anchorBottom = state.anchorLocation[1] - state.rowLocation[1] + anchor.height
        val gap = dp(row.context, BADGE_GAP_DP).toFloat()
        val rowRightLimit = (row.width - width).toFloat()
        val targetX = if (state.isSelf) {
            (anchorLeft - gap - width).coerceIn(0f, rowRightLimit)
        } else {
            (anchorRight + gap).coerceIn(0f, rowRightLimit)
        }
        val targetY = (anchorBottom - height).toFloat()
            .coerceIn(0f, (row.height - height).coerceAtLeast(0).toFloat())
        if (badge.translationX != targetX || badge.translationY != targetY) {
            badge.translationX = targetX
            badge.translationY = targetY
        }
    }

    private fun findMessageContent(row: View, holderHint: Any?): View? {
        val holder = holderHint ?: row.tag
        var mainContainer: View? = null
        if (holder != null) {
            val method = holderMainContainerCache[holder.javaClass] ?: run {
                val found = declaredMethodsRecursive(holder.javaClass).firstOrNull {
                    it.name == "getMainContainerView" && it.parameterCount == 0 &&
                        View::class.java.isAssignableFrom(it.returnType)
                }
                found?.let { holderMainContainerCache[holder.javaClass] = it }
                found
            }
            if (method != null) {
                mainContainer = runCatching { KavaReflector.invoke(method, holder) as? View }.getOrNull()
            }
        }
        // Mvvm 8.0.81 的 getMainContainerView 可能是整行宽度的点击区域，直接当锚点会把小字推到行尾。
        // 只有它确实比整行窄时才优先使用；否则先找 ItemDataTag 气泡视图或 holder 里的消息内容字段。
        mainContainer?.takeIf { it.visibility != View.GONE && isViewWithinRow(it, row) }?.let { main ->
            if (row.width > 0 && main.width in 1 until (row.width * 0.9f).toInt()) return main
        }
        findTaggedBubble(row)?.let { return it }
        if (holder != null) holderBubbleCandidate(holder, row)?.let { return it }
        findStructuralBubble(row)?.let { return it }
        mainContainer?.takeIf { it.visibility != View.GONE && isViewWithinRow(it, row) }?.let { return it }
        return null
    }

    private fun findTaggedBubble(root: View): View? {
        val candidates = ArrayList<View>()
        fun collect(view: View) {
            if (view.visibility != View.VISIBLE) return
            val tag = view.tag
            if (tag != null && tag.javaClass.name.startsWith("com.tencent.mm.ui.chatting.viewitems")) {
                candidates.add(view)
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) collect(view.getChildAt(index))
            }
        }
        collect(root)
        val pool = if (root.width > 0) {
            candidates.filter { it.width in 1 until (root.width * 0.9f).toInt() }
        } else candidates
        if (pool.isEmpty()) return null
        return pool.maxByOrNull { view ->
            if (view.width > 0 && view.height > 0) view.width.toLong() * view.height else 0L
        }
    }

    private fun holderBubbleCandidate(holder: Any, row: View): View? {
        var best: View? = null
        var bestScore = 0
        for (field in fieldsRecursive(holder.javaClass)) {
            if (field.name.lowercase().let {
                    it == "timetv" || it == "avatariv" || it == "usertv" || it == "clickarea" ||
                        it.contains("time") || it.contains("avatar") || it.contains("click") ||
                        it.contains("check") || it.contains("mask")
                }) continue
            if (!View::class.java.isAssignableFrom(field.type)) continue
            val view = KavaReflector.readField(field, holder) as? View ?: continue
            if (view === row || view.visibility == View.GONE || !isViewWithinRow(view, row)) continue
            if (row.width > 0 && view.width > 0 && view.width >= (row.width * 0.9f).toInt()) continue
            val score = bubbleViewScore(view)
            if (score > bestScore) {
                bestScore = score
                best = view
            }
        }
        return best
    }

    private fun bubbleViewScore(view: View): Int {
        val width = view.width.takeIf { it > 0 } ?: view.measuredWidth
        val height = view.height.takeIf { it > 0 } ?: view.measuredHeight
        var score = width.coerceAtMost(dp(view.context, 420f)) + height.coerceAtMost(dp(view.context, 420f))
        if (view is TextView) score += 80
        if (view is ViewGroup) score += view.childCount.coerceAtMost(8) * 20
        val params = view.layoutParams
        if (params?.width == ViewGroup.LayoutParams.WRAP_CONTENT ||
            params?.width == ViewGroup.LayoutParams.MATCH_PARENT) score += 40
        if (view.contentDescription?.toString().orEmpty().contains("avatar", ignoreCase = true)) score -= 600
        if (width in 1..dp(view.context, 72f) && height in 1..dp(view.context, 72f)) score -= 500
        return score
    }

    private fun findStructuralBubble(row: View): View? {
        if (row.width <= 0) return null
        val widthLimit = (row.width * 0.9f).toInt()
        var best: View? = null
        var bestScore = 0
        fun visit(view: View) {
            if (view.visibility != View.VISIBLE) return
            if (view !== row && view.width > 0 && view.height > 0 && view.width < widthLimit &&
                view.tag != BADGE_TAG && !isAuxiliaryView(view)) {
                val isText = view is TextView && view.text.isNotBlank()
                val hasText = isText || (view is ViewGroup && containsVisibleText(view))
                val hasBackground = view.background != null
                if (hasBackground || hasText) {
                    var score = view.width.coerceAtMost(dp(view.context, 420f)) +
                        view.height.coerceAtMost(dp(view.context, 420f))
                    if (hasBackground) score += 2000
                    if (hasText) score += 400
                    if (view is ViewGroup) score += view.childCount.coerceAtMost(8) * 20
                    if (score > bestScore) {
                        bestScore = score
                        best = view
                    }
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) visit(view.getChildAt(index))
            }
        }
        visit(row)
        return best
    }

    private fun containsVisibleText(group: ViewGroup): Boolean {
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            if (child is TextView && child.text.isNotBlank()) return true
            if (child is ViewGroup && containsVisibleText(child)) return true
        }
        return false
    }

    private fun isAuxiliaryView(view: View): Boolean {
        val name = view.javaClass.name.lowercase()
        val description = view.contentDescription?.toString().orEmpty().lowercase()
        return name.contains("avatar") || name.contains("time") || name.contains("status") ||
            description.contains("avatar")
    }

    private fun isViewWithinRow(view: View, row: View): Boolean {
        var current: View? = view
        repeat(16) {
            if (current === row) return true
            current = current?.parent as? View
        }
        return false
    }

    private fun messageRowRoot(view: View): View {
        var current = view
        repeat(10) {
            val parent = current.parent as? ViewGroup ?: return view
            val name = parent.javaClass.name
            if (name.contains("RecyclerView") || name.contains("ListView") || name.contains("ScrollView")) {
                return current
            }
            current = parent
        }
        return view
    }

    private fun findRootView(holder: Any): View? {
        (KavaReflector.readField(holder, "itemView") as? View)?.let { return it }
        return fieldsRecursive(holder.javaClass)
            .firstOrNull { View::class.java.isAssignableFrom(it.type) }
            ?.let { KavaReflector.readField(it, holder) as? View }
    }

    private fun resolveNativeMessage(source: Any?): Any? {
        if (source == null) return null
        if (isLikelyNativeMessage(source) && messageId(source) > 0L) return source
        return resolveNativeMessage(
            source,
            Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()),
            0
        )
    }

    private fun resolveNativeMessage(source: Any?, visited: MutableSet<Any>, depth: Int): Any? {
        if (source == null || depth > 4 || !visited.add(source)) return null
        if (isLikelyNativeMessage(source) && messageId(source) > 0L) return source
        val name = source.javaClass.name
        if (name.startsWith("java.") || name.startsWith("android.")) return null
        if (source is View) return null
        if (source is Collection<*>) {
            for (item in source) resolveNativeMessage(item, visited, depth + 1)?.let { return it }
            return null
        }
        for (field in fieldsRecursive(source.javaClass)) {
            val type = field.type
            if (type.isPrimitive || type.isArray || type == String::class.java ||
                Number::class.java.isAssignableFrom(type)) continue
            val value = KavaReflector.readField(field, source) ?: continue
            resolveNativeMessage(value, visited, depth + 1)?.let { return it }
        }
        return null
    }

    private fun resolveMessageFromAdapter(bindObject: Any?, args: Array<Any?>): Any? {
        val position = args.lastOrNull { it is Int } as? Int ?: return null
        if (bindObject == null) return null
        for (field in fieldsRecursive(bindObject.javaClass)) {
            val value = KavaReflector.readField(field, bindObject) ?: continue
            if (value is View || value === bindObject) continue
            val getItem = declaredMethodsRecursive(value.javaClass).firstOrNull {
                it.name == "getItem" && it.parameterCount == 1 &&
                    (it.parameterTypes[0] == Integer.TYPE || it.parameterTypes[0] == Integer::class.java)
            } ?: continue
            val item = runCatching { KavaReflector.invoke(getItem, value, position) }.getOrNull()
            resolveNativeMessage(item)?.let { return it }
        }
        return null
    }

    private fun isLikelyNativeMessage(value: Any): Boolean =
        KavaReflector.findFieldRecursive(value.javaClass, "field_msgId") != null &&
            KavaReflector.findFieldRecursive(value.javaClass, "field_msgSvrId") != null &&
            KavaReflector.findFieldRecursive(value.javaClass, "field_type") != null

    private fun messageId(source: Any): Long =
        readLong(source, "getMsgId", "field_msgId", "msgId")
            ?: readLong(source, "getMsgID", "msgID", "id")
            ?: readLong(source, "getId", "field_msgId", "id")
            ?: 0L

    private fun readString(source: Any?, vararg names: String): String {
        for (name in names) {
            val value = readValue(source, name) ?: continue
            val text = value as? String ?: continue
            if (text.isNotBlank()) return text
        }
        return ""
    }

    private fun readLong(source: Any?, vararg names: String): Long? {
        for (name in names) {
            val value = readValue(source, name) ?: continue
            val number = (value as? Number)?.toLong()
            if (number != null && number > 0L) return number
        }
        return null
    }

    private fun readValue(source: Any?, name: String): Any? {
        if (source == null) return null
        if (name.startsWith("get")) {
            val method = declaredMethodsRecursive(source.javaClass).firstOrNull {
                it.name == name && it.parameterCount == 0
            }
            if (method != null) {
                val value = runCatching { KavaReflector.invoke(method, source) }.getOrNull()
                if (value != null) return value
            }
            return null
        }
        val field = KavaReflector.findFieldRecursive(source.javaClass, name) ?: return null
        return KavaReflector.readField(field, source)
    }

    private fun fieldsRecursive(clazz: Class<*>): List<Field> {
        fieldCache[clazz]?.let { return it }
        val result = ArrayList<Field>()
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            result.addAll(KavaReflector.declaredFields(current))
            current = current.superclass
        }
        val immutable = Collections.unmodifiableList(result)
        fieldCache[clazz] = immutable
        return immutable
    }

    private fun declaredMethodsRecursive(clazz: Class<*>): List<Method> {
        val result = ArrayList<Method>()
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            result.addAll(KavaReflector.declaredMethods(current))
            current = current.superclass
        }
        return result
    }

    private fun locateMessageBindMethod(context: FeatureContext): Method? {
        val methods = runCatching {
            context.dexKitBridge().findMethod(FindMethod().apply {
                matcher(MethodMatcher().apply {
                    usingStrings(listOf("MicroMsg.MvvmChattingItem", "[onBindView]"))
                })
            }).mapNotNull { data ->
                runCatching { data.getMethodInstance(context.hostClassLoader()) }.getOrNull()
            }
        }.getOrElse {
            HLog.e("$TAG 定位消息绑定失败", it)
            emptyList()
        }
        return methods.firstOrNull { method ->
            val types = method.parameterTypes
            !java.lang.reflect.Modifier.isAbstract(method.modifiers) && types.size >= 3 &&
                types.any { it == Integer.TYPE || it == Integer::class.java } &&
                types.any { candidate ->
                    fieldsRecursive(candidate).any { View::class.java.isAssignableFrom(it.type) }
                }
        }
    }

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
