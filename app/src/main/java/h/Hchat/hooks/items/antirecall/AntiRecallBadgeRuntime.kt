package h.Hchat.hooks.items.antirecall

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.TextView
import androidx.core.graphics.PathParser
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.hooks.core.MethodHook
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog
import h.Hchat.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher

/**
 * 防撤回的第二种提示方式：保留原消息、淡化气泡内容，并在气泡后面显示「已撤回」小字。
 *
 * 绘制和位置算法参考 WXRecall102 的 RecallBadge / BadgePosition：
 * - 用 row.getOverlay() 绘制 Drawable，不替换微信视图的 tag、点击事件或子视图布局；
 * - 自己发送的消息优先放在气泡左侧底部，左侧放不下时才改放气泡下方右对齐；
 * - 对方消息优先放在气泡右侧底部，右侧空间不足时改放气泡下方；
 * - 下方放不下时临时增加聊天行底部 padding，滚出/回收/切换提示方式时恢复；
 * - 目标气泡优先取 row.tag 对应的真实 holder 的 getMainContainerView()，避免 hook 参数中的
 *   基类 RecyclerView.ViewHolder 返回整行点击区域。
 */
internal object AntiRecallBadgeRuntime {
    private const val TAG = "[Hchat:AntiRecallBadge]"
    private const val RECORD_SEPARATOR = "\u001F"
    private const val CAPTION = "已撤回"
    private const val NEAT_TEXT_VIEW_ID = 0x7f0a0f9c
    // WCX RecallBadgeIconView 使用的 Material delete 图标路径，统一按 960 视口缩放。
    private const val DELETE_ICON_PATH =
        "M280,840 Q247,840 223.5,816.5 T200,760 V240 H160 V160 H360 V120 H600 V160 H800 V240 H760 V760 Q760,793 736.5,816.5 T680,840 H280 Z M680,240 H280 V760 H680 Z M360,680 H440 V320 H360 Z M520,680 H600 V320 H520 Z"
    private const val MAX_RECALLED_RECORDS = 4096
    private const val KEY_RECALLED_RECORDS = "anti_recall_badge_records"
    private const val RECALL_DIM = 0.50f

    private data class BoundMessage(
        val talker: String,
        val msgSvrId: Long,
        val msgId: Long,
        val isSelf: Boolean
    )

    private data class MessageAccessor(
        val talker: Field?,
        val svrId: Field?,
        val msgId: Field?,
        val isSelf: Field?
    )

    private val boundMessages = Collections.synchronizedMap(WeakHashMap<View, BoundMessage>())
    private val pendingBindings = Collections.synchronizedMap(WeakHashMap<View, Any>())
    private val badges = Collections.synchronizedMap(WeakHashMap<View, RecallBadgeDrawable>())
    private val fieldCache = Collections.synchronizedMap(WeakHashMap<Class<*>, List<Field>>())
    private val holderMainContainerCache = Collections.synchronizedMap(WeakHashMap<Class<*>, Method>())
    private val nativeMessageClassCache = Collections.synchronizedMap(WeakHashMap<Class<*>, Boolean>())
    private val messageAccessorCache = Collections.synchronizedMap(WeakHashMap<Class<*>, MessageAccessor>())
    @Volatile private var recalledRecordsCache: Set<String>? = null
    @Volatile private var recalledTalkersCache: Set<String> = emptySet()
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
        installRecalledCache(existing)
        refreshBoundViews(context, keys)
    }

    fun clearAll() {
        val snapshot = synchronized(badges) { badges.entries.map { it.key to it.value } }
        snapshot.forEach { (row, badge) ->
            (row as? ViewGroup)?.let { badge.remove(it) }
        }
        synchronized(badges) { badges.clear() }
        synchronized(pendingBindings) { pendingBindings.clear() }
    }

    /** 切换徽标类型/颜色或提示方式后，立即刷新当前会话里已经绑定的消息行。 */
    fun refreshAll(context: Context) {
        val snapshot = synchronized(boundMessages) { boundMessages.entries.map { it.key to it.value } }
        clearAll()
        if (!isBadgeMode(context)) return
        snapshot.forEach { (view, message) ->
            if (!isRecalled(context, message)) return@forEach
            (view as? ViewGroup)?.post {
                val current = boundMessages[view]
                if (current == message && isBadgeMode(context) && isRecalled(context, current)) {
                    (view as? ViewGroup)?.let { applyBadge(it, current) }
                }
            }
        }
    }

    private fun onMessageBound(context: FeatureContext, param: MethodHook.MethodHookParam) {
        val args = param.args ?: return
        val holder = args.getOrNull(0)?.takeIf { findRootView(it) != null }
            ?: args.firstOrNull { it != null && findRootView(it) != null }
            ?: return
        val row = findRootView(holder) as? ViewGroup ?: return
        // 回收复用时先移除旧消息的覆盖层和临时底部 padding。
        clearBadge(row)
        val hostContext = context.hostContext()
        if (!isBadgeMode(hostContext)) {
            // 未开启气泡徽标模式时不要在每条消息绑定/列表滚动时解析反射对象。
            boundMessages.remove(row)
            pendingBindings.remove(row)
            return
        }
        val source = args.getOrNull(1)
        val records = recalledRecords(hostContext)
        val currentTalker = if (records.isEmpty()) "" else {
            runCatching { WeChatApis.chatPage()?.currentTalker() }.getOrNull().orEmpty()
        }
        if (records.isEmpty() || (currentTalker.isNotBlank() && currentTalker !in recalledTalkersCache)) {
            // 当前会话没有撤回记录时，列表滚动只需记录原始绑定对象，等真正撤回时再解析。
            boundMessages.remove(row)
            if (source != null) pendingBindings[row] = source else pendingBindings.remove(row)
            return
        }
        pendingBindings.remove(row)
        val bound = resolveNativeMessage(args.getOrNull(1))
            ?: resolveMessageFromAdapter(param.thisObject, args)
        if (bound == null) {
            boundMessages.remove(row)
            return
        }
        val accessor = messageAccessor(bound.javaClass)
        val talker = (readBoundField(accessor.talker, bound) as? String).orEmpty()
            .ifBlank { readString(bound, "getTalker", "field_talker", "talker") }
        val msgSvrId = (readBoundField(accessor.svrId, bound) as? Number)?.toLong() ?: 0L
        val msgId = (readBoundField(accessor.msgId, bound) as? Number)?.toLong() ?: 0L
        val isSelf = ((readBoundField(accessor.isSelf, bound) as? Number)?.toLong() ?: 0L) != 0L
        val message = BoundMessage(talker, msgSvrId, msgId, isSelf)
        boundMessages[row] = message
        if (!isRecalled(hostContext, message)) return
        applyBadge(row, message)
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
                    (view as? ViewGroup)?.let { applyBadge(it, current) }
                }
            }
        }
        val pending = synchronized(pendingBindings) {
            pendingBindings.entries.map { it.key to it.value }
        }
        pending.forEach { (view, source) ->
            if (!isBadgeMode(context)) return@forEach
            val bound = resolveNativeMessage(source) ?: return@forEach
            val accessor = messageAccessor(bound.javaClass)
            val talker = (readBoundField(accessor.talker, bound) as? String).orEmpty()
                .ifBlank { readString(bound, "getTalker", "field_talker", "talker") }
            val message = BoundMessage(
                talker,
                (readBoundField(accessor.svrId, bound) as? Number)?.toLong() ?: 0L,
                (readBoundField(accessor.msgId, bound) as? Number)?.toLong() ?: 0L,
                ((readBoundField(accessor.isSelf, bound) as? Number)?.toLong() ?: 0L) != 0L
            )
            if (!isRecalled(context, message)) return@forEach
            pendingBindings.remove(view)
            boundMessages[view] = message
            view.post {
                val current = boundMessages[view]
                if (current == message && isBadgeMode(context) && isRecalled(context, current)) {
                    (view as? ViewGroup)?.let { applyBadge(it, current) }
                }
            }
        }
    }

    private fun applyBadge(row: ViewGroup, message: BoundMessage) {
        if (badges[row] != null) return
        val target = findMessageContent(row)
        if (target == null) {
            row.postOnAnimation {
                val current = boundMessages[row]
                if (current == message && isBadgeMode(row.context) &&
                    isRecalled(row.context, current) && badges[row] == null) {
                    applyBadge(row, current)
                }
            }
            return
        }
        val sp = prefs(row.context)
        val iconMode = sp.getString(AntiRecallSettings.KEY_BADGE_TYPE, AntiRecallSettings.DEFAULT_BADGE_TYPE) ==
            AntiRecallSettings.BADGE_TYPE_ICON
        val color = parseBadgeColor(sp.getString(AntiRecallSettings.KEY_BADGE_COLOR, AntiRecallSettings.DEFAULT_BADGE_COLOR))
        val badge = RecallBadgeDrawable(row, target, CAPTION, message.isSelf, iconMode, color)
        badge.attach(row, target)
        badges[row] = badge
    }

    private fun clearBadge(row: View) {
        val badge = badges.remove(row) ?: return
        (row as? ViewGroup)?.let { badge.remove(it) }
    }

    private fun parseBadgeColor(raw: String?): Int {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return Color.parseColor(AntiRecallSettings.DEFAULT_BADGE_COLOR)
        val normalized = if (text.startsWith("#")) text else "#$text"
        return runCatching { Color.parseColor(normalized) }
            .getOrDefault(Color.parseColor(AntiRecallSettings.DEFAULT_BADGE_COLOR))
    }

    private fun isRecalled(context: Context, message: BoundMessage): Boolean {
        val records = recalledRecords(context)
        return (message.msgSvrId > 0L && serverKey(message.talker, message.msgSvrId) in records) ||
            (message.msgId > 0L && localKey(message.talker, message.msgId) in records)
    }

    private fun recalledRecords(context: Context): Set<String> {
        recalledRecordsCache?.let { return it }
        val loaded = prefs(context).getStringSet(KEY_RECALLED_RECORDS, emptySet()).orEmpty().toSet()
        return installRecalledCache(loaded)
    }

    private fun installRecalledCache(records: Set<String>): Set<String> {
        recalledRecordsCache = records
        recalledTalkersCache = buildSet {
            records.forEach { key ->
                if (key.length > 2 && key[1] == '|') {
                    val separator = key.indexOf(RECORD_SEPARATOR, 2)
                    if (separator > 2) add(key.substring(2, separator))
                }
            }
        }
        return records
    }

    private fun messageAccessor(clazz: Class<*>): MessageAccessor {
        messageAccessorCache[clazz]?.let { return it }
        val accessor = MessageAccessor(
            talker = KavaReflector.findFieldRecursive(clazz, "field_talker"),
            svrId = KavaReflector.findFieldRecursive(clazz, "field_msgSvrId"),
            msgId = KavaReflector.findFieldRecursive(clazz, "field_msgId"),
            isSelf = KavaReflector.findFieldRecursive(clazz, "field_isSend")
        )
        messageAccessorCache[clazz] = accessor
        return accessor
    }

    private fun readBoundField(field: Field?, source: Any): Any? {
        if (field == null) return null
        return runCatching { KavaReflector.readField(field, source) }.getOrNull()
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

    private fun findMessageContent(row: ViewGroup): View? {
        // 关键：使用 row.tag 上的真实消息 holder，而不是 Hook 参数里的 RecyclerView 基类。
        // 真实 holder 会覆盖 getMainContainerView() 返回语义气泡；基类只会返回整行点击区域。
        val holder = row.tag
            ?: (row.parent as? View)?.tag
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
                val primary = runCatching { KavaReflector.invoke(method, holder) as? View }.getOrNull()
                if (primary != null && isValidTarget(row, primary) && !isFullRowWidth(row, primary)) return primary
            }
        }
        // WXRecall102 的字体兜底：MMNeat7extView 就是文本消息的气泡内容视图。
        val textView = row.findViewById<View>(NEAT_TEXT_VIEW_ID)
        if (textView != null && isValidTarget(row, textView) && !isFullRowWidth(row, textView)) return textView
        if (holder != null) {
            val clickArea = readValue(holder, "clickArea") as? View
            if (clickArea != null && isValidTarget(row, clickArea) && !isFullRowWidth(row, clickArea)) return clickArea
        }
        // 其他消息类型/其他微信版本的兜底：可见的 ItemDataTag 气泡、holder 内容字段、背景文本气泡。
        findTaggedBubble(row)?.let { return it }
        if (holder != null) holderBubbleCandidate(holder, row)?.let { return it }
        findStructuralBubble(row)?.let { return it }
        return null
    }

    private fun isValidTarget(row: ViewGroup, target: View?): Boolean {
        if (target == null || target === row || target.visibility != View.VISIBLE) return false
        var parent: ViewParent? = target.parent
        while (parent != null) {
            if (parent === row) return true
            if (parent is View && parent.visibility != View.VISIBLE) return false
            parent = parent.parent
        }
        return false
    }

    private fun isFullRowWidth(row: View, target: View): Boolean =
        row.width > 0 && target.width > 0 && target.width >= (row.width * 0.9f).toInt()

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
            if (isFullRowWidth(row, view)) continue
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
                !isAuxiliaryView(view)) {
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
        val position = args.getOrNull(2) as? Int
            ?: args.firstOrNull { it is Int } as? Int
            ?: return null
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

    private fun isLikelyNativeMessage(value: Any): Boolean {
        val clazz = value.javaClass
        nativeMessageClassCache[clazz]?.let { return it }
        val result = KavaReflector.findFieldRecursive(clazz, "field_msgId") != null &&
            KavaReflector.findFieldRecursive(clazz, "field_msgSvrId") != null &&
            KavaReflector.findFieldRecursive(clazz, "field_type") != null
        nativeMessageClassCache[clazz] = result
        return result
    }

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
            !Modifier.isAbstract(method.modifiers) && !Modifier.isStatic(method.modifiers) &&
                types.size >= 3 &&
                types.any { it == Integer.TYPE || it == Integer::class.java } &&
                types.any { candidate ->
                    fieldsRecursive(candidate).any { View::class.java.isAssignableFrom(it.type) }
                }
        }
    }

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    /** 参考 WXRecall102 的 BadgePosition。坐标均为聊天行内部坐标。 */
    private data class BadgePosition(
        val x: Int,
        val y: Int,
        val below: Boolean
    ) {
        companion object {
            fun place(
                rowWidth: Int,
                rowHeight: Int,
                left: Int,
                right: Int,
                bottom: Int,
                width: Int,
                height: Int,
                gap: Int,
                sent: Boolean
            ): BadgePosition {
                val leftX = left - gap - width
                val below = if (sent) leftX < 0 else right + width + 2 * gap > rowWidth
                val rawX = when {
                    below -> right - width
                    sent -> leftX
                    else -> right + gap
                }
                val rawY = if (below) bottom + gap else bottom - height
                val x = rawX.coerceIn(0, (rowWidth - width).coerceAtLeast(0))
                val y = rawY.coerceIn(0, (rowHeight - height).coerceAtLeast(0))
                return BadgePosition(x, y, below)
            }
        }
    }

    /** 参考 WXRecall102 的 RecallBadge，绘制在聊天行 overlay 上，不占用也没有替换宿主子视图。 */
    private class RecallBadgeDrawable(
        row: ViewGroup,
        target: View,
        private var caption: String,
        private val sent: Boolean,
        private val iconMode: Boolean,
        color: Int
    ) : Drawable(), View.OnLayoutChangeListener {
        private val rowRef = WeakReference(row)
        private val targetRef = WeakReference(target)
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
        private val trashPath: Path = PathParser.createPathFromPathData(DELETE_ICON_PATH) ?: Path()
        private val box = Rect()
        private val gap: Int
        private val height: Int
        private val iconSize: Int
        private val originalBottom: Int
        private val originalAlpha: Float
        private val baseline: Float
        private var visible = ""
        private var extra = 0
        private var active = false

        init {
            originalAlpha = target.alpha
            originalBottom = row.paddingBottom
            val dm = row.resources.displayMetrics
            val foreground = Color.argb(
                Color.alpha(color).takeIf { it != 0 } ?: 0xFF,
                Color.red(color), Color.green(color), Color.blue(color)
            )
            text.color = foreground
            text.textAlign = Paint.Align.CENTER
            val scaled = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, dm)
            text.textSize = minOf(scaled, 11f * 1.35f * dm.density)
            icon.color = foreground
            icon.style = Paint.Style.FILL
            // 参考 WCX 的浅色圆形/胶囊背景：取徽标主色的低透明度版本。
            fill.color = Color.argb(0x33, Color.red(color), Color.green(color), Color.blue(color))
            fill.isAntiAlias = true
            gap = maxOf(1, Math.round(5f * dm.density))
            iconSize = maxOf(1, Math.round(28f * dm.density))
            if (iconMode) {
                height = iconSize
                baseline = 0f
            } else {
                height = Math.ceil((text.descent() - text.ascent()).toDouble()).toInt() + gap
                baseline = (height - text.descent() - text.ascent()) / 2f
            }
        }

        fun caption(value: String) {
            caption = value
            update()
        }

        fun attach(row: ViewGroup, target: View) {
            active = true
            target.alpha = originalAlpha * RECALL_DIM
            row.overlay.add(this)
            row.addOnLayoutChangeListener(this)
            target.addOnLayoutChangeListener(this)
            update()
        }

        fun remove(row: ViewGroup) {
            active = false
            row.removeOnLayoutChangeListener(this)
            row.overlay.remove(this)
            val target = targetRef.get()
            if (target != null) {
                target.removeOnLayoutChangeListener(this)
                if (kotlin.math.abs(target.alpha - originalAlpha * RECALL_DIM) < .001f) {
                    target.alpha = originalAlpha
                }
            }
            if (extra > 0 && row.paddingBottom == originalBottom + extra) pad(row, 0)
        }

        override fun onLayoutChange(
            v: View,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            oldLeft: Int,
            oldTop: Int,
            oldRight: Int,
            oldBottom: Int
        ) {
            update()
        }

        private fun pad(row: ViewGroup, amount: Int) {
            extra = amount
            row.setPadding(
                row.paddingLeft,
                row.paddingTop,
                row.paddingRight,
                originalBottom + amount
            )
        }

        private fun update() {
            val row = rowRef.get()
            val target = targetRef.get()
            if (!active || row == null || target == null || row.width == 0 ||
                target.width == 0 || target.height == 0 || target.visibility != View.VISIBLE) {
                setBounds(0, 0, 0, 0)
                return
            }
            target.getDrawingRect(box)
            try {
                row.offsetDescendantRectToMyCoords(target, box)
            } catch (detached: IllegalArgumentException) {
                setBounds(0, 0, 0, 0)
                return
            }
            // 自己发送的消息优先放在气泡左侧底部；左侧空间不足时才回退到气泡下方右对齐。
            val width: Int
            if (iconMode) {
                width = iconSize
                visible = caption
            } else {
                var max = (row.width - 2 * gap).coerceAtLeast(0)
                if (sent) max = minOf(max, (box.right - 2 * gap).coerceAtLeast(0))
                visible = TextUtils.ellipsize(caption, text, max.toFloat(), TextUtils.TruncateAt.END).toString()
                width = Math.ceil(text.measureText(visible).toDouble()).toInt() + 2 * gap
            }
            val position = BadgePosition.place(
                row.width, row.height, box.left, box.right, box.bottom,
                width, height, gap, sent
            )
            if (row.paddingBottom == originalBottom + extra) {
                if (position.below && extra == 0 && box.bottom + gap + height > row.height) {
                    pad(row, gap + height)
                } else if (!position.below && extra != 0) {
                    pad(row, 0)
                }
            }
            setBounds(position.x, position.y, position.x + width, position.y + height)
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val rect = bounds
            if (rect.isEmpty) return
            if (iconMode) {
                val radius = height / 2f
                canvas.drawCircle(rect.exactCenterX(), rect.exactCenterY(), radius, fill)
                val inset = iconSize * 0.20f
                val scale = iconSize - 2f * inset
                canvas.save()
                canvas.translate(rect.left + inset, rect.top + inset)
                canvas.scale(scale / 960f, scale / 960f)
                canvas.drawPath(trashPath, icon)
                canvas.restore()
                return
            }
            if (visible.isEmpty()) return
            val radius = height / 2f
            canvas.drawRoundRect(
                rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(),
                radius, radius, fill
            )
            canvas.drawText(visible, rect.exactCenterX(), rect.top + baseline, text)
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun setAlpha(alpha: Int) {
            fill.alpha = alpha
            text.alpha = alpha
            icon.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fill.colorFilter = colorFilter
            text.colorFilter = colorFilter
            icon.colorFilter = colorFilter
        }
    }
}
