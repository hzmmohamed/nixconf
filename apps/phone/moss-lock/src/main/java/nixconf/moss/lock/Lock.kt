package nixconf.moss.lock

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/** Moss and Moss α: the only apps whose request locks the screen. */
private val ALLOWED = setOf("nixconf.moss", "nixconf.moss.alpha")

/** A sender that didn't share its identity (or Android before 14) is refused. */
fun allowedSender(pkg: String?): Boolean = pkg != null && pkg in ALLOWED

/** Performs "lock screen"; reads no events and no window content. Off until the user enables it. */
class LockService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    companion object {
        @Volatile
        var instance: LockService? = null
    }
}

/** Moss's double tap: lock, if Moss sent it and the service is on. */
class LockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sender = if (Build.VERSION.SDK_INT >= 34) sentFromPackage else null
        if (!allowedSender(sender)) return
        LockService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
    }
}

/** `enabled_accessibility_services` with [service] added once (the list is colon-separated). */
fun withService(current: String?, service: String): String {
    val parts = current.orEmpty().split(':').filter { it.isNotEmpty() }
    return if (service in parts) parts.joinToString(":") else (parts + service).joinToString(":")
}

/**
 * Launcher entry, a toggle. Service on: switch it off ("pause"), for apps that refuse to run while
 * any accessibility service is enabled (InstaPay). Off: switch it back on in one tap when
 * WRITE_SECURE_SETTINGS was granted over adb, else open the accessibility settings.
 */
class SetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val running = LockService.instance
        when {
            running != null -> {
                running.disableSelf()
                Toast.makeText(this, R.string.paused, Toast.LENGTH_SHORT).show()
            }
            turnOn() -> Toast.makeText(this, R.string.resumed, Toast.LENGTH_SHORT).show()
            else -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }

    private fun turnOn(): Boolean {
        if (checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return false
        val service = ComponentName(this, LockService::class.java).flattenToString()
        val cr = contentResolver
        val list = withService(Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), service)
        return Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list) &&
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }
}
