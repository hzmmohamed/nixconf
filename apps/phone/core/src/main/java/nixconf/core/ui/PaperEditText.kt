package nixconf.core.ui

import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.widget.EditText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.toArgb
import nixconf.core.R

/**
 * The paper look of a platform [EditText] (§5 `DiaryTextField`), for a field that has to stay
 * a View (Grove's typed entry: Compose's text fields can't set the IME flags it needs). Read
 * the theme once with [paperEditTextStyle] and apply it in the AndroidView's `update`.
 */
@Immutable
data class PaperEditTextStyle(val text: Int, val hint: Int, val ink: Int, val highlight: Int)

/** The current theme's colours for [applyPaperStyle]: fg text, fgFaint hint, ink caret and handles. */
@Composable
fun paperEditTextStyle(): PaperEditTextStyle {
    val ink = GroveTheme.colors.accent
    return PaperEditTextStyle(
        text = MaterialTheme.colorScheme.onSurface.toArgb(),
        hint = GroveTheme.colors.fgFaint.toArgb(),
        ink = ink.toArgb(),
        highlight = ink.copy(alpha = 0.3f).toArgb(),
    )
}

/**
 * Plex Sans Arabic at the `reading` size (17 / 28 sp), no underline or padding of its own (the
 * screen pads), each paragraph in its own direction and aligned to its own start (an Arabic
 * paragraph right, an English one left), a 2 dp ink caret, ink selection handles and an ink
 * highlight. Safe to call on every update.
 */
fun EditText.applyPaperStyle(style: PaperEditTextStyle) {
    val metrics = resources.displayMetrics
    // Resources caches the font, so this is the same Typeface every time.
    typeface = resources.getFont(R.font.plex_sans_arabic_regular)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
    lineHeight = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 28f, metrics).toInt()
    background = null
    setPadding(0, 0, 0, 0)
    textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    textAlignment = View.TEXT_ALIGNMENT_TEXT_START
    setTextColor(style.text)
    setHintTextColor(style.hint)
    highlightColor = style.highlight
    textCursorDrawable = GradientDrawable().apply {
        setColor(style.ink)
        setSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, metrics).toInt(), 0)
    }
    textSelectHandle?.mutate()?.let { it.setTint(style.ink); setTextSelectHandle(it) }
    textSelectHandleLeft?.mutate()?.let { it.setTint(style.ink); setTextSelectHandleLeft(it) }
    textSelectHandleRight?.mutate()?.let { it.setTint(style.ink); setTextSelectHandleRight(it) }
}
