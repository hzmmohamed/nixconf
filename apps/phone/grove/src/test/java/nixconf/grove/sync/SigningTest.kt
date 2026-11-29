package nixconf.grove.sync

import java.io.File
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DIARY-SIG-1 against src/test/resources/diary/sig-vectors.json, the file diary-brain's
 * tests/test_auth.py also checks (it is a symlink there): the same canonical strings, body
 * hashes and device id on both sides, and each side's signatures verify on the other.
 */
class SigningTest {
    private val doc: JsonObject = Json.parseToJsonElement(
        File(javaClass.classLoader.getResource("diary/sig-vectors.json")!!.toURI()).readText(),
    ).jsonObject

    private fun str(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content

    private val spki = Base64.getDecoder().decode(str(doc, "device_spki_b64"))
    private val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
    private val privateKey = KeyFactory.getInstance("EC").generatePrivate(
        PKCS8EncodedKeySpec(
            Base64.getDecoder().decode(str(doc, "device_key_pkcs8_pem").lines().filterNot { it.startsWith("-----") }.joinToString("")),
        ),
    )
    private val signer = JcaSigner(privateKey, spki)

    private fun verify(message: ByteArray, b64url: String): Boolean = Signature.getInstance("SHA256withECDSA").run {
        initVerify(publicKey)
        update(message)
        verify(Base64.getUrlDecoder().decode(b64url))
    }

    @Test
    fun device_id_and_empty_hash() {
        assertEquals(str(doc, "device_id"), DiarySig.deviceId(spki))
        assertEquals(str(doc, "device_id"), signer.deviceId)
        assertEquals(str(doc, "empty_sha256"), DiarySig.EMPTY_SHA256)
    }

    @Test
    fun canonical_strings_hashes_and_both_sides_signatures() {
        val cases = doc["cases"]!!.jsonArray
        assertTrue(cases.size >= 5)
        for (c in cases.map { it.jsonObject }) {
            val name = str(c, "name")
            val body = Base64.getDecoder().decode(str(c, "body_b64"))
            assertEquals(name, str(c, "content_sha256"), DiarySig.sha256Hex(body))
            assertEquals(name, str(c, "content_sha256"), BytesBody(body, OCTET_STREAM).sha256())
            val canonical = DiarySig.canonical(str(c, "method"), str(c, "target"), c["timestamp"]!!.jsonPrimitive.long, str(c, "nonce"), str(doc, "device_id"), str(c, "content_sha256"))
            assertArrayEquals(name, str(c, "canonical").toByteArray(Charsets.UTF_8), canonical)
            assertTrue("$name: python's signature", verify(canonical, str(c, "signature_python")))
            assertTrue("$name: kotlin's signature", verify(canonical, str(c, "signature_kotlin")))
            assertFalse("$name: another target", verify(canonical + 'x'.code.toByte(), str(c, "signature_python")))
        }
    }

    @Test
    fun headers_carry_a_signature_over_the_canonical_string() {
        val c = doc["cases"]!!.jsonArray[0].jsonObject
        val h = DiarySig.headers(signer, "put", str(c, "target"), str(c, "content_sha256"), c["timestamp"]!!.jsonPrimitive.long, str(c, "nonce"))
        assertEquals(str(doc, "device_id"), h[DiarySig.H_DEVICE])
        assertEquals(c["timestamp"]!!.jsonPrimitive.content, h[DiarySig.H_TIMESTAMP])
        assertEquals(str(c, "nonce"), h[DiarySig.H_NONCE])
        assertEquals(str(c, "content_sha256"), h[DiarySig.H_CONTENT])
        val sig = h[DiarySig.H_SIGNATURE]!!
        assertFalse("base64url, no padding", sig.contains('=') || sig.contains('+') || sig.contains('/'))
        assertTrue(verify(str(c, "canonical").toByteArray(), sig))
    }

    @Test
    fun nonces_are_22_base64url_chars() {
        val r = SecureRandom()
        val seen = HashSet<String>()
        repeat(100) {
            val n = DiarySig.newNonce(r)
            assertTrue(n, Regex("[A-Za-z0-9_-]{22}").matches(n))
            seen += n
        }
        assertEquals(100, seen.size)
    }

    @Test
    fun brain_urls() {
        assertEquals("https://peacelily.tail1a9f7c.ts.net:8443", BrainUrl.normalize(" https://Peacelily.tail1a9f7c.ts.net:8443/ "))
        assertEquals("https://peacelily.tail1a9f7c.ts.net:8443", BrainUrl.normalize("peacelily.tail1a9f7c.ts.net:8443"))
        assertEquals("https://brain.example", BrainUrl.normalize("https://brain.example:443"))
        for (bad in listOf("", "http://peacelily:8443", "https://peacelily:8443/v1", "https://u:p@peacelily", "https://peacelily?x=1", "ftp://x")) {
            assertEquals(bad, null, BrainUrl.normalize(bad))
        }
        assertEquals("peacelily", BrainUrl.label("https://peacelily.tail1a9f7c.ts.net:8443"))
    }
}
