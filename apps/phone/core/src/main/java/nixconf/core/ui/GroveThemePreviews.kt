package nixconf.core.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import nixconf.core.R

// Previews of GroveTheme (Android Studio): the type scale and the colour roles, light, dark,
// right-to-left and at 200 % font size. Sample text only; nothing here ships in a screen.

@Preview(name = "Type · light", widthDp = 360, showBackground = true)
@Preview(name = "Type · dark", widthDp = 360, showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Type · RTL", widthDp = 360, showBackground = true, locale = "ar")
@Preview(name = "Type · 200 %", widthDp = 360, showBackground = true, fontScale = 2f)
@Composable
private fun TypeScalePreview() {
    GroveTheme {
        Surface {
            val t = MaterialTheme.typography
            Column(Modifier.padding(Space.gutter), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Sample("display", "3:24", t.displayMedium)
                Sample("headline", "Saved · 3:24", t.headlineSmall)
                Sample("title", "Settings", t.titleLarge)
                Sample("titleSmall", "How do you feel?", t.titleMedium)
                Sample("body", "Walked home the long way.", t.bodyLarge)
                Sample("body (Arabic)", "مشيت إلى البيت من الطريق الطويل.", t.bodyLarge)
                Sample("reading", "A typed entry, in the reading size.", GroveTheme.reading)
                Sample("bodySmall", "Thu 26 Nov · 21:12 · on this phone", t.bodyMedium)
                Sample("label", "Done", t.labelLarge)
                Sample("caption", "21:12 · 3:24", t.labelMedium)
                Sample("mono", "3F2A 91C0 7B44 E1D9", GroveTheme.mono)
            }
        }
    }
}

@Composable
private fun Sample(token: String, text: String, style: TextStyle) {
    Column {
        Text(token, style = MaterialTheme.typography.labelMedium, color = GroveTheme.colors.fgFaint)
        Text(text, style = style)
    }
}

@Preview(name = "Colours · light", widthDp = 360, showBackground = true)
@Preview(name = "Colours · dark", widthDp = 360, showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ColourRolesPreview() {
    GroveTheme {
        Surface {
            val c = MaterialTheme.colorScheme
            val g = GroveTheme.colors
            Column(Modifier.padding(Space.gutter), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Swatch("surface", c.surface, c.onSurface)
                Swatch("surfaceContainerLow", c.surfaceContainerLow, c.onSurface)
                Swatch("surfaceContainer", c.surfaceContainer, c.onSurface)
                Swatch("surfaceContainerHigh", c.surfaceContainerHigh, c.onSurface)
                Swatch("fgMuted", c.surface, c.onSurfaceVariant)
                Swatch("fgFaint", c.surface, g.fgFaint)
                Swatch("hairline", g.hairline, c.onSurface)
                Swatch("hairlineStrong", g.hairlineStrong, c.onSurface)
                Swatch("tint10", g.tint10, c.onSurface)
                Swatch("inverseSurface", c.inverseSurface, c.inverseOnSurface)
                Swatch("ink (accent)", g.accent, g.onAccent, R.drawable.ic_mic)
                Swatch("error", c.error, c.onError, R.drawable.ic_stop)
                Swatch("warning", c.surface, g.warning, R.drawable.ic_warning)
                Swatch("info", c.surface, g.info, R.drawable.ic_info)
            }
        }
    }
}

@Composable
private fun Swatch(name: String, background: Color, content: Color, icon: Int? = null) {
    Row(
        Modifier
            .border(Border.hairline, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
            .background(background, RoundedCornerShape(Radius.control))
            .padding(horizontal = Space.m, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = content)
        else Box(Modifier.size(Sizes.icon))
        Text(name, style = MaterialTheme.typography.labelLarge, color = content)
    }
}
