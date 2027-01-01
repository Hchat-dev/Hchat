package h.Hchat.hooks.items.linkparse

import h.Hchat.hooks.api.model.WeChatMessage
import org.junit.Assert.*
import org.junit.Test

class LinkParseWriteGateTest {
    private class Native(val field_status: Int, val field_isSend: Int, val field_talker: String = "filehelper")
    private class Missing
    private fun message(id: Long = 12, status: Int = 2, send: Int = 1) =
        WeChatMessage(id, 0, 1, status, send, System.currentTimeMillis(), "filehelper", "https://v.douyin.com/abc123/", "", "", "", 0)
    private fun capture(id: Long, native: Any) = LinkParseWriteGate.Capture(id, native)

    @Test fun onlyConfirmedOwnRowIsForwardedAndMissingDataFailsClosed() {
        var count = 0
        val accept: (WeChatMessage) -> Unit = { count++ }
        var lookedUpTalker = ""
        LinkParseWriteGate.observe(1, capture(12, Native(2, 1)), { _, talker -> lookedUpTalker = talker; message() }, accept, {})
        assertEquals(1, count)
        assertEquals("filehelper", lookedUpTalker)
        LinkParseWriteGate.observe(1, capture(12, Native(5, 1)), { _, _ -> message() }, accept, {})
        LinkParseWriteGate.observe(1, capture(12, Native(2, 0)), { _, _ -> message() }, accept, {})
        LinkParseWriteGate.observe(1, capture(0, Native(2, 1)), { _, _ -> message() }, accept, {})
        LinkParseWriteGate.observe(1, capture(12, Missing()), { _, _ -> message() }, accept, {})
        LinkParseWriteGate.observe(1, capture(12, Native(2, 1, "")), { _, _ -> message() }, accept, {})
        LinkParseWriteGate.observe(1, capture(12, Native(2, 1, "another-chat")), { _, _ -> message() }, accept, {})
        LinkParseWriteGate.observe(1, capture(12, Native(2, 1)), { _, _ -> null }, accept, {})
        LinkParseWriteGate.observe(1, capture(12, Native(2, 1)), { _, _ -> message(id = 13) }, accept, {})
        LinkParseWriteGate.observe(1, capture(12, Native(2, 1)), { _, _ -> message(status = 5) }, accept, {})
        LinkParseWriteGate.observe(1, capture(12, Native(2, 1)), { _, _ -> message(send = 0) }, accept, {})
        LinkParseWriteGate.observe(0, capture(12, Native(2, 1)), { _, _ -> message() }, accept, {})
        LinkParseWriteGate.observe(null, capture(12, Native(2, 1)), { _, _ -> message() }, accept, {})
        assertEquals(1, count)
    }
}
