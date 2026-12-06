package nixconf.moss.data

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Process
import android.os.UserHandle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import nixconf.moss.model.AppEntry
import nixconf.moss.model.ShortcutEntry

/**
 * Launchable activities and app shortcuts of this user, from LauncherApps (the default home
 * app may read shortcuts). Refreshed on package changes through LauncherApps.Callback.
 */
class Apps(private val context: Context) {
    private val launcher = context.getSystemService(LauncherApps::class.java)
    private val user: UserHandle = Process.myUserHandle()
    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    private val _shortcuts = MutableStateFlow<List<ShortcutEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = _apps
    val shortcuts: StateFlow<List<ShortcutEntry>> = _shortcuts

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = refresh()
        override fun onPackageAdded(packageName: String, user: UserHandle) = refresh()
        override fun onPackageChanged(packageName: String, user: UserHandle) = refresh()
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = refresh()
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = refresh()
        override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<ShortcutInfo>, user: UserHandle) = refresh()
    }

    fun start() {
        launcher.registerCallback(callback)
        refresh()
    }

    fun stop() = launcher.unregisterCallback(callback)

    fun refresh() {
        _apps.value = launcher.getActivityList(null, user)
            .filter { it.applicationInfo.packageName != context.packageName }
            .map {
                AppEntry(
                    id = "app:${it.componentName.packageName}/${it.componentName.className}",
                    label = it.label?.toString().orEmpty(),
                    pkg = it.componentName.packageName,
                )
            }
        _shortcuts.value = try {
            val q = LauncherApps.ShortcutQuery().setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC,
            )
            launcher.getShortcuts(q, user).orEmpty().map {
                ShortcutEntry(it.`package`, it.id, it.shortLabel?.toString().orEmpty())
            }
        } catch (e: SecurityException) {
            emptyList() // not the default home app yet
        } catch (e: IllegalStateException) {
            emptyList() // user locked
        }
    }

    /** Opens an app by its entry. */
    fun launch(entry: AppEntry) {
        val cls = entry.id.substringAfter('/')
        launcher.startMainActivity(android.content.ComponentName(entry.pkg, cls), user, null, null)
    }

    fun launch(entry: ShortcutEntry) = launcher.startShortcut(entry.pkg, entry.shortcutId, null, null, user)
}
