package nixconf.moss.data

import android.content.Context
import android.content.res.Resources
import android.provider.Settings
import nixconf.moss.model.levelToRaw
import nixconf.moss.model.rawToLevel

/**
 * The system brightness (decision 12A), through Settings.System: it holds after Moss leaves the
 * screen, unlike a window's own brightness. Needs "Modify system settings" (WRITE_SETTINGS),
 * granted once by the user.
 *
 * The setting's scale differs by phone (AOSP 0–255; Xiaomi builds use larger ones) and the
 * framework's own figure for it can be wrong, so the top is learned: [learn] takes the value the
 * system slider writes at full, and any stored value above the guess raises it.
 */
class Brightness(private val context: Context, private val prefs: Prefs) {
    private val resolver get() = context.contentResolver

    fun canWrite(): Boolean = Settings.System.canWrite(context)

    /** The framework's figure: config_screenBrightnessSettingMaximum, else AOSP's 255. */
    val configMax: Int by lazy {
        val id = Resources.getSystem().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        (if (id != 0) runCatching { Resources.getSystem().getInteger(id) }.getOrNull() else null)?.takeIf { it > 0 } ?: 255
    }

    /** The top Moss uses: learned from the system slider when known, else the framework's figure. */
    val max: Int get() = prefs.brightnessMax.takeIf { it > 0 } ?: configMax

    val learned: Boolean get() = prefs.brightnessMax > 0

    fun raw(): Int? = runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()

    /** The current level; also forgets the last write, as something else may have moved it since. */
    fun level(): Float {
        written = -1
        val r = raw() ?: return 0.5f
        // A value above the top means the top is wrong (the scale is larger): raise it.
        if (r > max) prefs.brightnessMax = r
        return rawToLevel(r, max)
    }

    /** The system slider is at full now: its value is the top. False when unreadable. */
    fun learn(): Boolean {
        val r = raw()?.takeIf { it > 0 } ?: return false
        prefs.brightnessMax = r
        return true
    }

    fun isAuto(): Boolean = runCatching {
        Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }.getOrDefault(false)

    /** The last raw value written, so a slide writes only when the value changes. */
    private var written = -1

    /** Manual mode at [level] (0..1); false without the permission. */
    fun set(level: Float): Boolean {
        if (!canWrite()) return false
        val raw = levelToRaw(level, max)
        if (raw == written) return true
        return runCatching {
            if (written == -1) Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, raw)
            written = raw
        }.isSuccess
    }

    fun auto(): Boolean {
        if (!canWrite()) return false
        return runCatching {
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
            written = -1
        }.isSuccess
    }
}
