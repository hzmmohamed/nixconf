package nixconf.moss.model

/**
 * Double tap to lock. Locking needs an accessibility service, and Play Protect refuses to
 * install a sideloaded app that declares one, so it lives in a separate companion, Moss Lock
 * (apps/phone/moss-lock), installed once over adb; Moss itself stays installable from a file.
 */
enum class LockState { MISSING, OFF, READY }

const val LOCK_PKG = "nixconf.moss.lock"
const val LOCK_SERVICE = "nixconf.moss.lock.LockService"
const val LOCK_ACTION = "nixconf.moss.lock.LOCK"

/** The installed companion, the real one before the alpha. */
fun companionFor(installed: Set<String>): String? =
    listOf(LOCK_PKG, "$LOCK_PKG.alpha").firstOrNull { it in installed }

/** From Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES ("pkg/cls:pkg/cls"). */
fun lockState(companion: String?, enabledServices: String?): LockState {
    if (companion == null) return LockState.MISSING
    val on = enabledServices.orEmpty().split(':').any { entry ->
        val pkg = entry.substringBefore('/')
        val cls = entry.substringAfter('/', "")
        pkg == companion && (cls == LOCK_SERVICE || cls == ".LockService")
    }
    return if (on) LockState.READY else LockState.OFF
}
