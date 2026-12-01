package io.github.mgdx.rouelibre.ui

import android.content.Context
import android.content.res.Configuration
import android.text.Layout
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
     * its "Settings" button; the house style lets a message run to four.
     */
    @Test
    fun snackbarMessageRunsToFourLines() = assertEquals(4, snackbarText(DAY).maxLines)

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
    }
}
