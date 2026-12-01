package io.github.mgdx.rouelibre.ui

import android.content.Context
import android.content.res.Configuration
import android.text.Layout
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.snackbar.Snackbar
import io.github.mgdx.rouelibre.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Checks that a snackbar's message is left-aligned and not justified (SPEC §7).
 *
 * The theme justifies every text view through `android:textViewStyle`, and
 * the snackbar's own text style did not say otherwise: its two lines came out
 * with the word spaces stretched bank to bank. The snackbar is built here the
 * way every screen builds it, under the application's theme, light and dark —
 * the dark theme is declared apart and could lose the line on its own.
 *
 * Running text elsewhere keeps its justification, and the last test says so:
 * the fix is the snackbar's, not the theme's.
 */
@RunWith(AndroidJUnit4::class)
class SnackbarAlignmentTest {

    @Test
    fun snackbarMessageIsNotJustifiedInTheLight() =
        assertEquals(Layout.JUSTIFICATION_MODE_NONE, snackbarText(DAY).justificationMode)

    @Test
    fun snackbarMessageIsNotJustifiedInTheDark() =
        assertEquals(Layout.JUSTIFICATION_MODE_NONE, snackbarText(NIGHT).justificationMode)

    /**
     * A snackbar raised from a sheet sliding up from the bottom is built in
     * the sheet's own theme, which the application's reaches only through
     * inheritance: it must keep the line there too.
     */
    @Test
    fun snackbarMessageIsNotJustifiedOverASheet() = assertEquals(
        Layout.JUSTIFICATION_MODE_NONE,
        snackbarText(DAY, R.style.ThemeOverlay_RoueLibre_BottomSheetDialog).justificationMode,
    )

    /**
     * Material's two lines cut the French refusal of location short beside
     * its "Settings" button; the house style lets a message run further, in
     * both themes and over a sheet.
     */
    @Test
    fun snackbarMessageRunsToSixLinesInTheLight() =
        assertEquals(MESSAGE_LINES, snackbarText(DAY).maxLines)

    @Test
    fun snackbarMessageRunsToSixLinesInTheDark() =
        assertEquals(MESSAGE_LINES, snackbarText(NIGHT).maxLines)

    @Test
    fun snackbarMessageRunsToSixLinesOverASheet() = assertEquals(
        MESSAGE_LINES,
        snackbarText(DAY, R.style.ThemeOverlay_RoueLibre_BottomSheetDialog).maxLines,
    )

    /**
     * The refusal of location, with its "Settings" button, is read to its last
     * word in every language the application ships, at the usual text size and
     * at twice it, on a narrow telephone — the sentence that was cut short at
     * "Tu peux l'autoriser da…".
     */
    @Test
    fun locationRefusalIsReadInFullInEveryLanguage() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val languages = target.assets.locales.filter { it.isNotEmpty() } + ""
        val cut = languages.flatMap { language ->
            FONT_SCALES.mapNotNull { scale ->
                "$language at $scale".takeIf { refusalIsCut(language, scale) }
            }
        }
        assertEquals("the refusal of location is cut short", emptyList<String>(), cut)
    }

    private fun refusalIsCut(language: String, fontScale: Float): Boolean {
        var cut = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context = localisedContext(language, fontScale)
            val bar = Snackbar.make(
                FrameLayout(context),
                R.string.location_refused_for_good,
                Snackbar.LENGTH_LONG,
            ).setAction(R.string.location_open_settings) {}
            val density = context.resources.displayMetrics.density
            // The snackbar stands inside a margin on either side of the screen.
            val width = ((NARROW_SCREEN_DP - 2 * SNACKBAR_MARGIN_DP) * density).toInt()
            bar.view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            bar.view.layout(0, 0, bar.view.measuredWidth, bar.view.measuredHeight)
            val layout = bar.view
                .findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
                .layout
            cut = layout.getEllipsisCount(layout.lineCount - 1) > 0
        }
        return cut
    }

    private fun localisedContext(language: String, fontScale: Float): Context {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(target.resources.configuration).apply {
            setLocale(if (language.isEmpty()) Locale.ENGLISH else Locale.forLanguageTag(language))
            this.fontScale = fontScale
        }
        return ContextThemeWrapper(
            target.createConfigurationContext(configuration),
            R.style.Theme_RoueLibre,
        )
    }

    @Test
    fun runningTextIsStillJustified() {
        lateinit var text: TextView
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            text = TextView(contextFor(DAY))
        }
        assertEquals(Layout.JUSTIFICATION_MODE_INTER_WORD, text.justificationMode)
    }

    private fun snackbarText(night: Int, overlay: Int? = null): TextView {
        lateinit var text: TextView
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context =
                overlay?.let { ContextThemeWrapper(contextFor(night), it) } ?: contextFor(night)
            val parent = FrameLayout(context)
            val bar = Snackbar.make(parent, R.string.about_no_browser, Snackbar.LENGTH_LONG)
            text = bar.view.findViewById(com.google.android.material.R.id.snackbar_text)
        }
        return text
    }

    private fun contextFor(night: Int): Context {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(target.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        }
        return ContextThemeWrapper(
            target.createConfigurationContext(configuration),
            R.style.Theme_RoueLibre,
        )
    }

    private companion object {
        const val NIGHT = Configuration.UI_MODE_NIGHT_YES
        const val DAY = Configuration.UI_MODE_NIGHT_NO

        /** As `SnackbarStyleTest` reads it from the style. */
        const val MESSAGE_LINES = 6

        /** The usual text size, and twice it. */
        val FONT_SCALES = listOf(1.0f, 2.0f)

        /** The width of a narrow telephone, the commonest one. */
        const val NARROW_SCREEN_DP = 360

        /** Material's margin around a snackbar, on either side. */
        const val SNACKBAR_MARGIN_DP = 8
    }
}
