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
 */
class Brightness(private val context: Context) {
    private val resolver get() = context.contentResolver

    fun canWrite(): Boolean = Settings.System.canWrite(context)

    /**
     * The setting's top: AOSP's config_screenBrightnessSettingMaximum (255), which some OEM builds
     * raise (HyperOS uses larger ranges on some panels); never below what's stored now.
     */
    val max: Int by lazy {
        val id = Resources.getSystem().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        val cfg = if (id != 0) runCatching { Resources.getSystem().getInteger(id) }.getOrNull() else null
        maxOf(cfg ?: 255, raw() ?: 0, 1)
    }

    private fun raw(): Int? = runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()

    /** The current level; also forgets the last write, as something else may have moved it since. */
    fun level(): Float {
        written = -1
        return rawToLevel(raw() ?: (max / 2), max)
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
        if (raw == written && !isAuto()) return true
        return runCatching {
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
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
