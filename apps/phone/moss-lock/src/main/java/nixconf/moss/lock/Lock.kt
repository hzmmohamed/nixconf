package nixconf.moss.lock

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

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

/** Launcher entry: straight to the accessibility settings, where the service is turned on. */
class SetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
