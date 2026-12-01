package nixconf.prune

import android.app.NotificationChannel
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import nixconf.prune.model.ChannelInfo
import nixconf.prune.model.ChannelState

/** Prune has no channel access (no association, or the listener isn't connected). */
class NoAccess(message: String) : Exception(message)

/** Reads every app's channels through the connected [PruneListener]. Call off the main thread. */
object Scanner {
    /** Apps worth showing: launchable or user-installed (system services without a launcher are left out). */
    private fun candidates(context: Context): List<ApplicationInfo> {
        val pm = context.packageManager
        val installed = if (Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        } else {
            pm.getInstalledApplications(0)
        }
        return installed
            .filter { it.packageName != context.packageName }
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 || pm.getLaunchIntentForPackage(it.packageName) != null }
    }

    fun scan(context: Context, listener: PruneListener, progress: (done: Int, total: Int, app: String) -> Unit): List<ChannelInfo> {
        val pm = context.packageManager
        val user = Process.myUserHandle()
        val apps = candidates(context)
        val out = mutableListOf<ChannelInfo>()
        apps.forEachIndexed { i, app ->
            val label = app.loadLabel(pm).toString()
            progress(i, apps.size, label)
            val channels = try {
                listener.getNotificationChannels(app.packageName, user)
            } catch (e: SecurityException) {
                throw NoAccess(e.message ?: "No access to other apps' notification categories.")
            } catch (_: Exception) {
                // A package removed mid-scan, or one the system refuses: skip it.
                return@forEachIndexed
            }
            if (channels.isNullOrEmpty()) return@forEachIndexed
            val groups = runCatching { listener.getNotificationChannelGroups(app.packageName, user) }.getOrNull()
                .orEmpty().associate { it.id to (it.name?.toString() ?: "") }
            for (c in channels) {
                out += ChannelInfo(
                    pkg = app.packageName,
                    app = label,
                    id = c.id,
                    name = c.name?.toString()?.ifBlank { null } ?: c.id,
                    description = c.description.orEmpty(),
                    group = c.group?.let { groups[it] }.orEmpty(),
                    state = c.state(),
                )
            }
        }
        progress(apps.size, apps.size, "")
        return out
    }

    /** Android's own notification page for [pkg]. */
    fun appSettings(pkg: String): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

fun NotificationChannel.state() = ChannelState(importance, shouldVibrate())

/** The outcome of changing one channel. */
sealed interface Applied {
    data class Done(val before: ChannelState, val after: ChannelState) : Applied

    /** The channel is no longer there (the app deleted it, or was uninstalled). */
    data object Gone : Applied

    /** The update was accepted but reading it back shows another state. */
    data class DidNotStick(val wanted: ChannelState, val got: ChannelState) : Applied

    data class Failed(val message: String) : Applied
}

/** Changes channels through the connected [PruneListener]: read live, update, read back. */
object Applier {
    private fun live(listener: PruneListener, pkg: String, id: String): NotificationChannel? =
        listener.getNotificationChannels(pkg, Process.myUserHandle())?.firstOrNull { it.id == id }

    /** Sets the live channel to [target] of its live state, so a change made elsewhere since the scan is kept. */
    fun change(listener: PruneListener, pkg: String, id: String, target: (ChannelState) -> ChannelState): Applied = try {
        val channel = live(listener, pkg, id)
        if (channel == null) {
            Applied.Gone
        } else {
            val before = channel.state()
            val wanted = target(before)
            if (wanted == before) {
                Applied.Done(before, before)
            } else {
                channel.importance = wanted.importance
                channel.enableVibration(wanted.vibrates)
                listener.updateNotificationChannel(pkg, Process.myUserHandle(), channel)
                val got = live(listener, pkg, id)?.state()
                when {
                    got == null -> Applied.Gone
                    got != wanted -> Applied.DidNotStick(wanted, got)
                    else -> Applied.Done(before, got)
                }
            }
        }
    } catch (e: SecurityException) {
        Applied.Failed(e.message ?: "No access")
    } catch (e: Exception) {
        Applied.Failed(e.message ?: e.javaClass.simpleName)
    }
}
