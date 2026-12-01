package nixconf.prune.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPromptTest {
    private val channels = listOf(
        ChannelInfo("com.example.rides", "Swift Rides", "promo", "Promotions", "Deals", "", ChannelState(3, true)),
        ChannelInfo("com.example.food", "Talabite", "orders", "حالة الطلب", "", "Orders", ChannelState(4, true)),
    )

    @Test fun requestCarriesMetadataOnly() {
        val body = Json.parseToJsonElement(AiPrompt.request("qwen3.5:4b", channels)).jsonObject
        assertEquals("qwen3.5:4b", body["model"]!!.jsonPrimitive.content)
        val messages = body["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        val list = Json.parseToJsonElement(messages[1].jsonObject["content"]!!.jsonPrimitive.content).jsonArray
        assertEquals(2, list.size)
        val first = list[0].jsonObject
        assertEquals(setOf("k", "app", "package", "id", "name", "description"), first.keys)
        assertEquals("0", first["k"]!!.jsonPrimitive.content)
        // Empty fields are left out; the group is sent when there is one.
        assertFalse("description" in list[1].jsonObject)
        assertTrue("group" in list[1].jsonObject)
    }

    private fun reply(content: String) =
        """{"choices":[{"message":{"role":"assistant","content":${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(content))}}}]}"""

    @Test fun parsesAPlainObject() {
        assertEquals(mapOf(0 to Verdict.Promo, 1 to Verdict.Useful), AiPrompt.parse(reply("""{"0":"promo","1":"useful"}"""), 2))
    }

    @Test fun lenient() {
        val content = "<think>hmm, deals...</think>\n```json\n{\"0\": \"Promo\", \"1\": \"banana\", \"7\": \"promo\", \"x\": \"useful\"}\n```"
        assertEquals(mapOf(0 to Verdict.Promo), AiPrompt.parse(reply(content), 2))
    }

    @Test fun garbageIsEmpty() {
        assertTrue(AiPrompt.parse("<html>502</html>", 2).isEmpty())
        assertTrue(AiPrompt.parse(reply("I cannot help with that."), 2).isEmpty())
    }

    @Test fun fingerprintFollowsTheText() {
        val c = channels[0]
        assertEquals(AiPrompt.fingerprint(c), AiPrompt.fingerprint(c.copy(state = ChannelState(0, false))))
        assertFalse(AiPrompt.fingerprint(c) == AiPrompt.fingerprint(c.copy(name = "Offers")))
    }
}
