package nixconf.prune

import android.app.NotificationManager
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.provider.Settings

/**
 * The access Prune needs, and how to get it:
 * 1. notification access for [PruneListener] (Settings, or `cmd notification allow_listener`);
 * 2. a companion-device association, which is what lets a listener touch other apps' channels:
 *    one `cmd companiondevice associate` over ADB (no device needed), or the system's device
 *    chooser for a Bluetooth device ([linkDevice]);
 * 3. on Xiaomi, Autostart: without it HyperOS never binds the listener (verified on HyperOS 1).
 */
object Access {
    /** A locally administered MAC for the ADB association: it names no real device. */
    const val PLACEHOLDER_MAC = "02:00:00:00:00:01"

    fun listenerGranted(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(PruneListener.component(context))

    fun associations(context: Context): Int {
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return 0
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                cdm.myAssociations.size
            } else {
                @Suppress("DEPRECATION")
                cdm.associations.size
            }
        }.getOrDefault(0)
    }

    fun listenerSettings(): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun allowListenerCommand(context: Context) =
        "adb shell cmd notification allow_listener ${PruneListener.component(context).flattenToString()}"

    fun associateCommand(context: Context) =
        "adb shell cmd companiondevice associate 0 ${context.packageName} $PLACEHOLDER_MAC"

    /** Xiaomi (MIUI/HyperOS) refuses to bind a notification listener of an app without Autostart. */
    val isXiaomi: Boolean get() = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)

    /** MIUI's Autostart is its app op 10008 (AutoStartManagerServiceStubImpl rejects the bind otherwise). */
    fun autostartCommand(context: Context) = "adb shell cmd appops set ${context.packageName} 10008 allow"

    /** MIUI's Autostart list, else the app's info page (where HyperOS also shows the switch). */
    fun autostartSettings(context: Context): Intent {
        val miui = Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (miui.resolveActivity(context.packageManager) != null) return miui
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Opens the system's chooser for a Bluetooth device to link (any: the laptop, earbuds).
     * [launch] starts the chooser's IntentSender; [done] reports the outcome (null = linked).
     */
    fun linkDevice(context: Context, launch: (IntentSender) -> Unit, done: (String?) -> Unit) {
        val cdm = context.getSystemService(CompanionDeviceManager::class.java)
        if (cdm == null) {
            done("This phone has no companion device service.")
            return
        }
        val request = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().build())
            .build()
        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)

            override fun onAssociationCreated(associationInfo: AssociationInfo) = done(null)

            @Deprecated("Deprecated in Java")
            override fun onDeviceFound(intentSender: IntentSender) = launch(intentSender)

            override fun onFailure(error: CharSequence?) = done(error?.toString() ?: "Linking failed.")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            cdm.associate(request, context.mainExecutor, callback)
        } else {
            @Suppress("DEPRECATION")
            cdm.associate(request, callback, null)
        }
    }
}
