package nixconf.moss.data

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Process
import android.os.UserHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.moss.model.AppEntry
import nixconf.moss.model.ShortcutEntry

/**
 * Launchable activities and app shortcuts of this user, from LauncherApps (the default home
 * app may read shortcuts). Package changes refresh the list off the main thread, debounced;
 * while home is hidden they only mark it stale and the refresh waits for home (audit F22).
 * Manifest and pinned shortcuts only: dynamic ones are mostly people from chat apps (audit F18).
 */
class Apps(private val context: Context, private val scope: CoroutineScope) {
    private val launcher = context.getSystemService(LauncherApps::class.java)
    private val user: UserHandle = Process.myUserHandle()
    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    private val _shortcuts = MutableStateFlow<List<ShortcutEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = _apps
    val shortcuts: StateFlow<List<ShortcutEntry>> = _shortcuts
    private var visible = true
    private var stale = false
    private var job: Job? = null

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = changed()
        override fun onPackageAdded(packageName: String, user: UserHandle) = changed()
        override fun onPackageChanged(packageName: String, user: UserHandle) = changed()
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed()
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed()
        override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<ShortcutInfo>, user: UserHandle) = changed()
    }

    fun start() {
        launcher.registerCallback(callback)
        refresh(0)
    }

    fun onShown() {
        visible = true
        if (stale) refresh(0)
    }

    /** Reload now (the home role changed: shortcuts became readable). */
    fun refreshNow() {
        visible = true
        refresh(0)
    }

    fun onHidden() {
        visible = false
    }

    private fun changed() {
        if (visible) refresh(500) else stale = true
    }

    private fun refresh(debounceMs: Long) {
        stale = false
        job?.cancel()
        job = scope.launch {
            delay(debounceMs)
            val (a, s) = withContext(Dispatchers.Default) { load() }
            _apps.value = a
            _shortcuts.value = s
        }
    }

    private fun load(): Pair<List<AppEntry>, List<ShortcutEntry>> {
        val activities = launcher.getActivityList(null, user).filter { it.applicationInfo.packageName != context.packageName }
        val labels = activities.associate { it.componentName.packageName to it.label?.toString().orEmpty() }
        val apps = activities.map {
            AppEntry(
                id = "app:${it.componentName.packageName}/${it.componentName.className}",
                label = it.label?.toString().orEmpty(),
                pkg = it.componentName.packageName,
            )
        }
        val shortcuts = try {
            val q = LauncherApps.ShortcutQuery().setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED,
            )
            launcher.getShortcuts(q, user).orEmpty().map {
                ShortcutEntry(it.`package`, it.id, it.shortLabel?.toString().orEmpty(), labels[it.`package`].orEmpty())
            }
        } catch (e: SecurityException) {
            emptyList() // not the default home app yet
        } catch (e: IllegalStateException) {
            emptyList() // user locked
        }
        return apps to shortcuts
    }

    /** Opens an app by its entry. */
    fun launch(entry: AppEntry) {
        val cls = entry.id.substringAfter('/')
        launcher.startMainActivity(ComponentName(entry.pkg, cls), user, null, null)
    }

    fun launch(entry: ShortcutEntry) = launcher.startShortcut(entry.pkg, entry.shortcutId, null, null, user)
}
