package h.Hchat.hooks.items.groupmanage

import android.database.Cursor
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.model.WeChatContact

internal object InvalidGroups {
    fun scan(account: String): List<WeChatContact> =
        readGroupCandidates(account, GroupMembership.INVALID)

    fun validate(account: String, ids: Set<String>): Boolean {
        if (ids.isEmpty() || account.isBlank() || account != currentGroupAccount()) return false
        val groups = readGroupCandidates(account, GroupMembership.INVALID, ids)
        return groups.mapTo(hashSetOf()) { it.wxId } == ids
    }

    suspend fun delete(account: String, id: String, canContinue: () -> Boolean): Boolean {
        if (account.isBlank() || account != currentGroupAccount()) return false
        val ids = setOf(id)
        fun current() = readGroups(account, GroupMembership.INVALID, ids)
            .singleOrNull()?.takeIf { it.contact.wxId == id }

        var group = current() ?: return false
        if (group.saved) {
            if (!SaveGroups.unsave(account, id, canContinue)) return false
            // 取消保存可能需要微信异步回写，未确认时保留会话供下次继续处理。
            group = current() ?: return false
            if (group.saved) return false
        }
        if (!group.hasConversation) return true
        return account == currentGroupAccount() && canContinue() &&
            WeChatApis.conversations()?.deleteConversation(id) == true
    }
}

internal enum class GroupMembership { ACTIVE, INVALID, UNKNOWN }

private data class GroupRow(val contact: WeChatContact, val hasConversation: Boolean) {
    val saved: Boolean get() = contact.type and 1 != 0
}

internal fun readGroupCandidates(
    account: String,
    membership: GroupMembership,
    ids: Set<String>? = null
): List<WeChatContact> = readGroups(account, membership, ids).mapNotNull { group ->
    when (membership) {
        GroupMembership.ACTIVE -> group.contact.takeUnless { group.saved }
        GroupMembership.INVALID -> group.contact.takeIf { group.saved || group.hasConversation }
        GroupMembership.UNKNOWN -> null
    }
}

private fun readGroups(account: String, membership: GroupMembership, ids: Set<String>?): List<GroupRow> {
    check(account.isNotBlank() && ';' !in account && account == currentGroupAccount()) { "微信账号已变化，请重新扫描" }
    val database = checkNotNull(WeChatApis.database()) { "微信数据库尚未就绪" }
    val groups = mutableListOf<GroupRow>()
    val batches = ids?.chunked(200) ?: listOf(emptyList())
    for (batch in batches) {
        val filter = if (batch.isEmpty()) "" else "AND r.username IN (${batch.joinToString { "?" }})"
        val sql = """
            SELECT r.username, r.type, g.chatroomStatus, g.memberlist, g.memberCount, g.roomowner,
                   c.username AS conversationId, r.nickname, r.alias, r.conRemark, i.reserved1, i.reserved2, r.encryptUsername
            FROM chatroom g JOIN rcontact r ON r.username = g.chatroomname
            LEFT JOIN rconversation c ON c.username = r.username
            LEFT JOIN img_flag i ON i.username = r.username
            WHERE (r.username LIKE '%@chatroom' OR r.username LIKE '%@im.chatroom')
              AND r.username != 'medianote@chatroom' $filter
        """.trimIndent()
        val args = batch.takeIf { it.isNotEmpty() }?.toTypedArray()
        val cursor = checkNotNull(database.rawQuery(sql, args)) { "读取微信群聊失败" }
        cursor.use {
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                if (id.startsWith('@') || id.count { it == '@' } != 1 ||
                    id.any { it.isWhitespace() || it.isISOControl() }
                ) continue
                val type = cursor.getString(1)?.toIntOrNull() ?: continue
                if (membership == GroupMembership.ACTIVE && type and 1 != 0) continue
                if (cursor.membership(account) != membership) continue
                val contact = WeChatContact(
                    wxId = id,
                    nickname = cursor.getString(7),
                    customWxId = cursor.getString(8),
                    remarkName = cursor.getString(9),
                    avatarUrl = cursor.getString(10),
                    avatarBackupUrl = cursor.getString(11),
                    encryptedUsername = cursor.getString(12),
                    province = "", city = "", gender = 0, type = type
                )
                if (contact.isGroup()) groups.add(GroupRow(contact, !cursor.isNull(6)))
            }
        }
    }
    check(account == currentGroupAccount()) { "微信账号已变化，请重新扫描" }
    return groups
}

private fun Cursor.membership(account: String): GroupMembership {
    val status = getString(2)?.toIntOrNull() ?: return GroupMembership.UNKNOWN
    if (status < 0) return GroupMembership.UNKNOWN
    if (status and 2 != 0) return GroupMembership.INVALID
    val members = getString(3)?.takeIf { it.isNotBlank() } ?: return GroupMembership.UNKNOWN
    if (members.splitToSequence(';').any { it == account }) return GroupMembership.ACTIVE

    // 微信按分号分隔的 memberlist 判断本人是否在群。额外校验同步写入的人数和群主，
    // 避免名单缺失、截断或正在同步时仅因找不到本人就删会话。
    val count = getString(4)?.toIntOrNull() ?: return GroupMembership.UNKNOWN
    val owner = getString(5)?.takeIf { it.isNotBlank() } ?: return GroupMembership.UNKNOWN
    val ids = members.split(';')
    if (ids.size != count || owner !in ids || ids.any { member ->
            member.isEmpty() || member.any { it.isWhitespace() || it.isISOControl() }
        }) {
        return GroupMembership.UNKNOWN
    }
    return if (ids.toSet().size == count) GroupMembership.INVALID else GroupMembership.UNKNOWN
}
