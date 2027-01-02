package nixconf.moss.launch

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import nixconf.moss.model.CommandSpec

const val TERMUX = "com.termux"
const val TERMUX_PERMISSION = "com.termux.permission.RUN_COMMAND"

/** Termux's RUN_COMMAND extras (Termux ≥ 0.109; termux-app wiki "RUN_COMMAND Intent"). */
data class TermuxRequest(val path: String, val arguments: List<String>, val background: Boolean, val sessionAction: String)

fun termuxRequest(spec: CommandSpec.Termux) = TermuxRequest(
    path = "/data/data/com.termux/files/usr/bin/${spec.args.first()}",
    arguments = spec.args.drop(1),
    background = spec.background,
    sessionAction = "0", // a new session, Termux brought to the front (ignored in the background)
)

enum class Setup { TERMUX_PERMISSION, TERMUX_START }

sealed interface LaunchResult {
    data object Ok : LaunchResult
    data class NeedsSetup(val what: Setup) : LaunchResult
    data class Missing(val pkg: String) : LaunchResult
}

private fun installed(context: Context, pkg: String) = try {
    context.packageManager.getPackageInfo(pkg, 0)
    true
} catch (e: PackageManager.NameNotFoundException) {
    false
}

/** Opens what a command names; never throws for a missing app or permission. */
fun launch(context: Context, spec: CommandSpec, resultId: String? = null): LaunchResult = when (spec) {
    is CommandSpec.Termux -> {
        if (!installed(context, TERMUX)) {
            LaunchResult.Missing(TERMUX)
        } else if (context.checkSelfPermission(TERMUX_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            LaunchResult.NeedsSetup(Setup.TERMUX_PERMISSION)
        } else {
            val r = termuxRequest(spec)
            val intent = Intent("com.termux.RUN_COMMAND")
                .setClassName(TERMUX, "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", r.path)
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", r.arguments.toTypedArray())
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", r.background)
                .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", r.sessionAction)
            if (r.background && resultId != null) {
                // Termux fills in the exit code and stderr (it needs a mutable PendingIntent).
                val back = Intent(context, nixconf.moss.data.TermuxResultReceiver::class.java)
                    .putExtra(nixconf.moss.data.TermuxResultReceiver.EXTRA_ID, resultId)
                val pi = android.app.PendingIntent.getBroadcast(
                    context, resultId.hashCode(), back,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE,
                )
                intent.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
            }
            try {
                context.startForegroundService(intent)
                LaunchResult.Ok
            } catch (e: SecurityException) {
                LaunchResult.NeedsSetup(Setup.TERMUX_PERMISSION)
            } catch (e: IllegalStateException) {
                // Background-start limits. With allow-external-apps off Termux starts and shows its
                // own error; Settings' Termux row says how to turn it on.
                LaunchResult.NeedsSetup(Setup.TERMUX_START)
            }
        }
    }
    is CommandSpec.Wake -> LaunchResult.Ok // an HTTP POST, sent by HomeModel.wake
    is CommandSpec.Url -> start(context, Intent(Intent.ACTION_VIEW, Uri.parse(spec.url)), null)
    is CommandSpec.WebSearch -> start(context, Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, spec.query), null)
        .let { if (it is LaunchResult.Missing) start(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://duckduckgo.com/?q=" + Uri.encode(spec.query))), null) else it }
    is CommandSpec.App -> context.packageManager.getLaunchIntentForPackage(spec.pkg)
        ?.let { start(context, it, spec.pkg) } ?: LaunchResult.Missing(spec.pkg)
    is CommandSpec.ShareText -> {
        val text = context.getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(spec.pkg).putExtra(Intent.EXTRA_TEXT, text)
        if (!installed(context, spec.pkg)) LaunchResult.Missing(spec.pkg) else start(context, intent, spec.pkg)
    }
    is CommandSpec.SendText -> {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(spec.pkg).putExtra(Intent.EXTRA_TEXT, spec.text)
        if (!installed(context, spec.pkg)) LaunchResult.Missing(spec.pkg) else start(context, intent, spec.pkg)
    }
    is CommandSpec.Shortcut -> try {
        context.getSystemService(LauncherApps::class.java)
            .startShortcut(spec.pkg, spec.id, null, null, Process.myUserHandle())
        LaunchResult.Ok
    } catch (e: Exception) { // not installed, no such shortcut, or Moss is not the home app
        LaunchResult.Missing(spec.pkg)
    }
}

private fun start(context: Context, intent: Intent, pkg: String?): LaunchResult = try {
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    LaunchResult.Ok
} catch (e: ActivityNotFoundException) {
    LaunchResult.Missing(pkg ?: "")
}
