package nixconf.core.ui

import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import nixconf.core.R

// Grove's paper system (docs/plans/2026-11-29-grove-design-system.md): one green ink on
// opaque paper, IBM Plex, content-directed text. Colours come from res/values{,-night}/
// palette.xml, generated from the repo palette by `nix run .#phone-design`: never hex here.

/** Plex Sans Arabic (its Latin is Plex Sans): every UI text. Weights 400/500/600 only. */
val PlexSans = FontFamily(
    Font(R.font.plex_sans_arabic_regular, FontWeight.Normal),
    Font(R.font.plex_sans_arabic_medium, FontWeight.Medium),
    Font(R.font.plex_sans_arabic_semibold, FontWeight.SemiBold),
)

/** Plex Mono: literal data (fingerprint, PEM, file names). */
val PlexMono = FontFamily(Font(R.font.plex_mono_regular, FontWeight.Normal))

/** The roles M3's [ColorScheme] has no slot for (§2). */
@Immutable
data class GroveColors(
    /** Placeholders, the "no mood" dot, old waveform bars; never body text. */
    val fgFaint: Color,
    val hairlineSoft: Color,
    /** Card and chip borders, separators (26 % fg over surface, opaque). */
    val hairline: Color,
    /** Unplayed waveform bars, menu border (42 %). */
    val hairlineStrong: Color,
    val tint5: Color,
    /** Playing sentence plate, pressed state. */
    val tint10: Color,
    val tint16: Color,
    /** Interrupted, sync waiting, notifications off, no recovery key. */
    val warning: Color,
    /** The weekly review banner. */
    val info: Color,
    /** The ink (= colorScheme.primary): input and live state only (§1.2). */
    val accent: Color,
    val onAccent: Color,
)

private val LocalGroveColors = staticCompositionLocalOf<GroveColors> { error("GroveColors outside GroveTheme") }
private val LocalMotion = staticCompositionLocalOf { Motion.Default }

// Every style: Plex, no tracking, start-aligned, direction from the text itself (an Arabic
// sentence aligns right and an English one left in the same list, whatever the UI locale).
// Based on M3's default style for its platform/line-height settings.
private fun style(size: Int, line: Int, weight: FontWeight, family: FontFamily = PlexSans) =
    Typography().bodyLarge.copy(
        fontFamily = family,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = 0.sp,
        textAlign = TextAlign.Start,
        textDirection = TextDirection.Content,
    )

private val W400 = FontWeight.Normal
private val W500 = FontWeight.Medium

// §3: display (record timer), headline (Home title, "Saved · 3:24"), title (top bars),
// titleSmall → titleMedium, body, bodySmall → bodyMedium, label (buttons, chips, section
// headers), caption → labelMedium. The slots §3 doesn't use keep M3's sizes, in Plex.
private val GroveTypography = Typography(
    displayLarge = style(57, 64, W400),
    displayMedium = style(48, 56, W400),
    displaySmall = style(36, 44, W400),
    headlineLarge = style(32, 40, W500),
    headlineMedium = style(28, 36, W500),
    headlineSmall = style(24, 32, W500),
    titleLarge = style(20, 28, W500),
    titleMedium = style(16, 24, W500),
    titleSmall = style(14, 20, W500),
    bodyLarge = style(16, 24, W400),
    bodyMedium = style(14, 20, W400),
    bodySmall = style(12, 16, W400),
    labelLarge = style(14, 20, W500),
    labelMedium = style(12, 16, W400),
    labelSmall = style(11, 16, W500),
)

private val GroveShapes = Shapes(
    extraSmall = RoundedCornerShape(Radius.control),
    small = RoundedCornerShape(Radius.control),
    medium = RoundedCornerShape(Radius.panel),
    large = RoundedCornerShape(Radius.panel),
    extraLarge = RoundedCornerShape(Radius.panel),
)

object GroveTheme {
    val colors: GroveColors
        @Composable @ReadOnlyComposable get() = LocalGroveColors.current

    val motion: Motion
        @Composable @ReadOnlyComposable get() = LocalMotion.current

    /** Typed entry text and the Write editor: 17 / 28. */
    val reading: TextStyle = style(17, 28, W400)

    /** Literal data: 14 / 20 Plex Mono. */
    val mono: TextStyle = style(14, 20, W400, PlexMono)

    /** The recovery key's fingerprint: 17 / 28 Plex Mono. */
    val monoLarge: TextStyle = style(17, 28, W400, PlexMono)
}

/**
 * Grove's theme: the palette's roles mapped onto M3 (§2), Plex type (§3), 8/12 shapes, and the
 * [GroveColors]/[Motion] locals. Light or dark follows the system through the resources
 * (values-night/palette.xml). Pollen keeps [NixconfTheme] until its own pass.
 */
@Composable
fun GroveTheme(content: @Composable () -> Unit) {
    val surface = colorResource(R.color.paper_surface)
    val low = colorResource(R.color.paper_surface_container_low)
    val container = colorResource(R.color.paper_surface_container)
    val high = colorResource(R.color.paper_surface_container_high)
    val highest = colorResource(R.color.paper_surface_container_highest)
    val fg = colorResource(R.color.paper_fg)
    val fgMuted = colorResource(R.color.paper_fg_muted)
    val outline = colorResource(R.color.paper_outline)
    val outlineVariant = colorResource(R.color.paper_outline_variant)
    val inverse = colorResource(R.color.paper_inverse_surface)
    val onInverse = colorResource(R.color.paper_on_inverse_surface)
    val accent = colorResource(R.color.paper_accent)
    val onAccent = colorResource(R.color.paper_on_accent)
    val error = colorResource(R.color.paper_error)
    val onError = colorResource(R.color.paper_on_error)

    // Every slot is set, so lightColorScheme's defaults never show: dark mode differs only by
    // the resources. Achromatic except the ink (primary) and error; emphasis is inversion
    // (secondaryContainer); no tonal tint.
    val scheme = lightColorScheme(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = high,
        onPrimaryContainer = fg,
        inversePrimary = onInverse,
        secondary = fg,
        onSecondary = surface,
        secondaryContainer = inverse,
        onSecondaryContainer = onInverse,
        tertiary = fgMuted,
        onTertiary = surface,
        tertiaryContainer = high,
        onTertiaryContainer = fg,
        background = surface,
        onBackground = fg,
        surface = surface,
        onSurface = fg,
        surfaceVariant = high,
        onSurfaceVariant = fgMuted,
        surfaceTint = surface,
        inverseSurface = inverse,
        inverseOnSurface = onInverse,
        error = error,
        onError = onError,
        errorContainer = low,
        onErrorContainer = error,
        outline = outline,
        outlineVariant = outlineVariant,
        scrim = fg,
        surfaceBright = surface,
        surfaceContainer = container,
        surfaceContainerHigh = high,
        surfaceContainerHighest = highest,
        surfaceContainerLow = low,
        surfaceContainerLowest = surface,
        surfaceDim = container,
        primaryFixed = accent,
        primaryFixedDim = accent,
        onPrimaryFixed = onAccent,
        onPrimaryFixedVariant = onAccent,
        secondaryFixed = inverse,
        secondaryFixedDim = inverse,
        onSecondaryFixed = onInverse,
        onSecondaryFixedVariant = onInverse,
        tertiaryFixed = high,
        tertiaryFixedDim = high,
        onTertiaryFixed = fg,
        onTertiaryFixedVariant = fg,
    )
    val colors = GroveColors(
        fgFaint = colorResource(R.color.paper_fg_faint),
        hairlineSoft = colorResource(R.color.paper_hairline_soft),
        hairline = colorResource(R.color.paper_hairline),
        hairlineStrong = colorResource(R.color.paper_hairline_strong),
        tint5 = colorResource(R.color.paper_tint5),
        tint10 = colorResource(R.color.paper_tint10),
        tint16 = colorResource(R.color.paper_tint16),
        warning = colorResource(R.color.paper_warning),
        info = colorResource(R.color.paper_info),
        accent = accent,
        onAccent = onAccent,
    )
    val resolver = LocalContext.current.contentResolver
    val motion = remember(resolver) {
        val scale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        if (scale == 0f) Motion.None else Motion.Default
    }
    CompositionLocalProvider(LocalGroveColors provides colors, LocalMotion provides motion) {
        MaterialTheme(colorScheme = scheme, typography = GroveTypography, shapes = GroveShapes, content = content)
    }
}
