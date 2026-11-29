package nixconf.grove

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

// Disposable RSA-3072 test key (no private half committed; generated once with
// `nx openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072`, public half exported with
// `nx openssl pkey -pubout`). Wraps nothing real; only here to pin fingerprint() against a
// known answer, computed independently with:
//   nx openssl pkey -pubin -in key.pem -outform DER | sha256sum | cut -c1-16
// which prints 3ea1f82cfd5a0745 for this key.
private const val KNOWN_ANSWER_PEM = """-----BEGIN PUBLIC KEY-----
MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAmcbN/BhujsfOSW4WNsdH
rqJQn2Jrj8y8zyELY+08U/sONQrHUKHgqz62rwoqBK5C+YTanKhuPI80XskCuQF2
uS7LNQVbC+eQmzRnKmsYQhb//41xr4Sa3Qj5XyVPamWjv/QKBIrOZM/D8wIuPUpy
enJza+1WlCVIFhRxbtD51K9UF2Xm05DfKaM6D6ZvQkR+lBPmh9DwaaAdnqSQGG3a
GMb2YjRPUjrngUAhSTyB8WJbSDZLXINYEaq7muFS8lqTNMjny9vTHU4ZJJ/SebI1
f3fth9UxJKTlrsuOsR4MrRds5X3sES0H/mvB4FjMcVOC8w/VwctS+zEE8zGdizdp
fL+rt5pttIlHKzkAdZvhoXvtu7irGXMGRnzsvWXVTOwr57dscSHuzyEhSF/tpXRV
Q3SCLJoW6zxQuCKKdbg/q1iJZst+fLGYEgw81n/KzRA0HA+B3ZW28MYi2yajJgaF
7shQvIn5OcNOYU0M5ogB/vg7kSTI8yAQbD5tnP4Svqt9AgMBAAE=
-----END PUBLIC KEY-----"""

class RecoveryKeyTest {
    companion object {
        private lateinit var rsa3072: KeyPair
        private lateinit var rsa2048: KeyPair

        @BeforeClass
        @JvmStatic
        fun generateKeys() {
            rsa3072 = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
            rsa2048 = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        }
    }

    private fun publicPem(key: PublicKey): String {
        val b64 = Base64.getEncoder().encodeToString(key.encoded)
        return "-----BEGIN PUBLIC KEY-----\n" + b64.chunked(64).joinToString("\n") + "\n-----END PUBLIC KEY-----\n"
    }

    private fun privatePem(key: java.security.PrivateKey): String {
        val b64 = Base64.getEncoder().encodeToString(key.encoded)
        return "-----BEGIN PRIVATE KEY-----\n" + b64.chunked(64).joinToString("\n") + "\n-----END PRIVATE KEY-----\n"
    }

    @Test
    fun parses_rsa3072_spki() {
        val result = RecoveryKey.parsePem(publicPem(rsa3072.public))
        assertTrue(result.isSuccess)
        assertEquals(rsa3072.public, result.getOrThrow())
    }

    @Test
    fun rejects_rsa2048() {
        val result = RecoveryKey.parsePem(publicPem(rsa2048.public))
        assertTrue(result.isFailure)
        assertEquals("needs RSA 3072 or larger", result.exceptionOrNull()?.message)
        assertEquals(RecoveryKeyRejected.Reason.TooSmall, (result.exceptionOrNull() as RecoveryKeyRejected).reason)
    }

    @Test
    fun rejects_private_key_pem() {
        val result = RecoveryKey.parsePem(privatePem(rsa3072.private))
        assertTrue(result.isFailure)
        assertEquals("this is a private key; paste the public one", result.exceptionOrNull()?.message)
        assertEquals(RecoveryKeyRejected.Reason.PrivateKey, (result.exceptionOrNull() as RecoveryKeyRejected).reason)
    }

    @Test
    fun rejects_garbage() {
        val result = RecoveryKey.parsePem("not even remotely a PEM file")
        assertTrue(result.isFailure)
        assertEquals("not a public key (PEM)", result.exceptionOrNull()?.message)
        assertEquals(RecoveryKeyRejected.Reason.NotPublicKey, (result.exceptionOrNull() as RecoveryKeyRejected).reason)
    }

    @Test
    fun fingerprint_stable() {
        val a = RecoveryKey.fingerprint(rsa3072.public)
        val b = RecoveryKey.fingerprint(rsa3072.public)
        assertEquals(a, b)
        // 16 hex chars grouped by 4 with spaces: "ab12 cd34 ef56 7890".
        assertTrue("fingerprint '$a' doesn't match the expected shape", Regex("^[0-9a-f]{4} [0-9a-f]{4} [0-9a-f]{4} [0-9a-f]{4}$").matches(a))
        // Different keys fingerprint differently (not a hardcoded constant).
        assertTrue(a != RecoveryKey.fingerprint(rsa2048.public))
    }

    /** Pins fingerprint() against an independently-computed answer (see KNOWN_ANSWER_PEM above). */
    @Test
    fun fingerprint_known_answer() {
        val key = RecoveryKey.parsePem(KNOWN_ANSWER_PEM).getOrThrow()
        assertEquals("3ea1 f82c fd5a 0745", RecoveryKey.fingerprint(key))
    }

    @Test
    fun crlf_and_surrounding_text_accepted() {
        val withProse = "Here's my recovery key, paste it in:\r\n\r\n" +
            publicPem(rsa3072.public).replace("\n", "\r\n") +
            "\r\nthanks!\r\n"
        val result = RecoveryKey.parsePem(withProse)
        assertTrue(result.isFailure.not())
        assertEquals(rsa3072.public, result.getOrThrow())
    }

    @Test
    fun encrypted_private_key_rejected_as_private() {
        val encrypted = "-----BEGIN ENCRYPTED PRIVATE KEY-----\nMIIFDDBABgkqhkiG9w0=\n-----END ENCRYPTED PRIVATE KEY-----\n"
        val result = RecoveryKey.parsePem(encrypted)
        assertTrue(result.isFailure)
        assertEquals("this is a private key; paste the public one", result.exceptionOrNull()?.message)
    }
}
