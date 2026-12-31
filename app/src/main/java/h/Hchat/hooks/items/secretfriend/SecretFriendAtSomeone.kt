package h.Hchat.hooks.items.secretfriend

import h.Hchat.hooks.core.MethodHook
import h.Hchat.utils.KavaReflector
import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/**
 * 群聊 @ 成员选择器隐藏：Hook `AtSomeoneLiveList` 的投影方法 `(List) -> List`。
 * 该方法直接接收内存联系人列表，不经过 rconversation 查询，所以单独做 List 结果过滤。
 */
internal object SecretFriendAtSomeone {
    private const val TAG = "sf-at-someone"
    private const val AT_SOMEONE_LIVE_LIST = "com.tencent.mm.ui.chatting.atsomeone.AtSomeoneLiveList"

    fun install(cl: ClassLoader): String {
        val cls = SecretFriendHooks.loadClass(cl, AT_SOMEONE_LIVE_LIST)
            ?: throw IllegalStateException("AtSomeoneLiveList 未找到")
        val method = cls.declaredMethods.firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.parameterCount == 1 &&
                List::class.java.isAssignableFrom(method.parameterTypes[0]) &&
                List::class.java.isAssignableFrom(method.returnType)
        } ?: throw IllegalStateException("AtSomeoneLiveList#(List)List 未找到")
        if (!SecretFriendHooks.hook(method, hook)) {
            throw IllegalStateException("Hook AtSomeoneLiveList#${method.name} 失败")
        }
        SecretFriendLog.i("$TAG: 群聊 @ 成员选择器过滤已挂 ${cls.simpleName}#${method.name}")
        return "群聊 @ 成员选择器过滤"
    }

    private val hook = object : MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            try {
                if (!SecretFriendState.masterOn()) return
                if (!SecretFriendState.surfaceOn(SecretFriendState.Surface.AT_PICKER)) return
                val hidden = SecretFriendState.hidden()
                if (hidden.isEmpty()) return
                // AtSomeoneLiveList#h(List) 会先清空内部 LiveList 字段 G，再用入参重新填充；
                // 必须在方法执行前替换 args[0]，只改返回值会被内部字段的副作用绕过。
                val source = param.args.getOrNull(0) as? List<*> ?: return
                val kept = ArrayList<Any?>(source.size)
                var removed = 0
                for (item in source) {
                    if (item != null && containsHiddenTalker(item, hidden, 0, IdentityHashMap())) {
                        removed++
                    } else {
                        kept += item
                    }
                }
                if (removed == 0) return
                param.args[0] = kept
                SecretFriendLog.i("$TAG: @ 成员选择器过滤 $removed 人，剩余 ${kept.size}")
            } catch (t: Throwable) {
                SecretFriendLog.w("$TAG: @ 成员选择器过滤异常 ${t.message}")
            }
        }
    }

    private fun containsHiddenTalker(
        value: Any,
        hidden: Set<String>,
        depth: Int,
        seen: IdentityHashMap<Any, Boolean>
    ): Boolean {
        if (depth > 4) return false
        if (value is String) return value in hidden
        if (seen.put(value, true) != null) return false
        val clazz = value.javaClass
        if (clazz.name.startsWith("android.") || clazz.name.startsWith("java.") ||
            clazz.isPrimitive || value is Number || value is Boolean
        ) return false
        if (value is Collection<*>) {
            return value.any { containsHiddenTalker(it ?: return@any false, hidden, depth + 1, seen) }
        }
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            for (field in KavaReflector.declaredFields(current)) {
                if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
                val fieldValue = runCatching { KavaReflector.readField(field, value) }.getOrNull() ?: continue
                if (fieldValue is String) {
                    if (fieldValue in hidden) return true
                } else if (containsHiddenTalker(fieldValue, hidden, depth + 1, seen)) {
                    return true
                }
            }
            current = current.superclass
        }
        return false
    }

}
