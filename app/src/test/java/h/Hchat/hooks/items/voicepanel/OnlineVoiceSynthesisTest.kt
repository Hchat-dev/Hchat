package h.Hchat.hooks.items.voicepanel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OnlineVoiceSynthesisTest {
    @Test
    fun parsesWuSoundVoiceListAndSkipsUnavailableRoles() {
        val json = """
            {"status":200,"data":[
              {"id":"v1","name":"祁煜","status":"published"},
              {"id":"v2","name":"已删除","status":"deleted"},
              {"id":"v3","name":"","state":"published"},
              {"voiceId":"v4","title":"手动角色","state":"active"}
            ]}
        """.trimIndent()
        assertEquals(
            listOf(
                OnlineTtsVoice("v1", "祁煜"),
                OnlineTtsVoice("v3", "v3"),
                OnlineTtsVoice("v4", "手动角色")
            ),
            parseOnlineTtsVoices(json)
        )
    }

    @Test
    fun acceptsArrayResponseAndRejectsInvalidJson() {
        val voices = parseOnlineTtsVoices("""[{"voiceId":"a","name":"A"},{"id":""}]""")
        assertEquals(listOf(OnlineTtsVoice("a", "A")), voices)
        assertTrue(parseOnlineTtsVoices("<html>login</html>").isEmpty())
        assertTrue(parseOnlineTtsVoices("").isEmpty())
    }
}
