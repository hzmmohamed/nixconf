package nixconf.grove.ui

import android.content.res.Configuration
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge

/**
 * Edge to edge on paper: both system bars transparent over the screen's own surface (the
 * content pads itself with `safeDrawingPadding`), icons dark on light paper and light on dark.
 * `light`/`dark` rather than `auto`: with `auto` the system lays its translucent scrim over
 * the 3-button navigation bar, and Grove's paper has no glass (design system §1.1). Called
 * before `setContent`; a light/dark switch recreates the activity, so reading the mode once
 * is enough.
 */
fun ComponentActivity.enablePaperEdgeToEdge() {
    val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
}
