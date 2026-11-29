package nixconf.grove.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec

private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val ALIAS_PREFIX = "diary-sync-"

/**
 * This install's request-signing key (protocol §2): P-256 in AndroidKeyStore, purpose SIGN,
 * StrongBox when the phone has one. Deliberately **not** bound to the unlock, unlike the
 * device key that opens entries: it only proves which phone is talking, and uploads and
 * transcript fetches run in the background. It can't open anything. A new pairing after a
 * revoke makes a new alias, so the brain sees a new `device_id`.
 */
object DeviceSigningKey {
    private val keyStore: KeyStore get() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /** A fresh alias for a new pairing. */
    fun newAlias(now: Long): String = "$ALIAS_PREFIX$now"

    /** The signer for [alias], generating the key the first time. */
    fun signer(alias: String): DeviceSigner {
        val ks = keyStore
        if (!ks.containsAlias(alias)) generate(alias)
        val key = ks.getKey(alias, null) as PrivateKey
        return JcaSigner(key, ks.getCertificate(alias).publicKey.encoded)
    }

    fun delete(alias: String) {
        val ks = keyStore
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
    }

    private fun generate(alias: String) {
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setIsStrongBoxBacked(strongBox)
            .build()
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        try {
            gen.initialize(spec(strongBox = true))
            gen.generateKeyPair()
        } catch (e: StrongBoxUnavailableException) {
            gen.initialize(spec(strongBox = false))
            gen.generateKeyPair()
        }
    }
}
