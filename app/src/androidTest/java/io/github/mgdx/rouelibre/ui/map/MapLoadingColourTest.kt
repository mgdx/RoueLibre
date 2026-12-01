package io.github.mgdx.rouelibre.ui.map

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import androidx.annotation.LayoutRes
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mgdx.rouelibre.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre

/**
 * Checks that a map still loading is covered by the land of our own style, and
 * not by MapLibre's light cream (SPEC §7.0, §7).
 *
 * MapLibre lays a plain colour over its view until the style has loaded and
 * three frames have been rendered. Left to the library, that colour is
 * #F0E9E1 in every theme: on a cold start in the dark theme the opening's green
 * gave way to a second and a half of cream before the dark map came in. The
 * colour is read when the view is built, from the layout, so it is the
 * inflated view that is looked at — the three layouts that hold a map, in the
 * dark theme where the flash showed and in the light one.
 */
@RunWith(AndroidJUnit4::class)
class MapLoadingColourTest {

    @Test
    fun mainMapLoadsOnTheLandInTheDark() = assertLoadsOnTheLand(R.layout.fragment_map, NIGHT)

    @Test
    fun mainMapLoadsOnTheLandInTheLight() = assertLoadsOnTheLand(R.layout.fragment_map, DAY)

    @Test
    fun journeyMapLoadsOnTheLandInTheDark() =
        assertLoadsOnTheLand(R.layout.fragment_journey_result, NIGHT)

    @Test
    fun journeyMapLoadsOnTheLandInTheLight() =
        assertLoadsOnTheLand(R.layout.fragment_journey_result, DAY)

    @Test
    fun journeyMapLoadsOnTheLandInTheDarkInLandscape() = assertLoadsOnTheLand(
        R.layout.fragment_journey_result,
        NIGHT,
        Configuration.ORIENTATION_LANDSCAPE,
    )

    /**
     * The dark theme's loading colour is a dark one.
     *
     * The comparison with the token alone would pass were `map_land` itself
     * ever given a light value after dark; what the user saw was light, so
     * light is what is ruled out.
     */
    @Test
    fun mainMapLoadingColourIsDarkInTheDark() {
        val colour = loadingColour(R.layout.fragment_map, NIGHT)
        val luminance = 0.299 * Color.red(colour) + 0.587 * Color.green(colour) +
            0.114 * Color.blue(colour)
        assertTrue(
            "loading colour has luminance $luminance in the dark theme",
            luminance < DARK_LUMINANCE,
        )
    }

    private fun assertLoadsOnTheLand(
        @LayoutRes layout: Int,
        night: Int,
        orientation: Int = Configuration.ORIENTATION_PORTRAIT,
    ) {
        val context = contextFor(night, orientation)
        assertEquals(
            "the map's loading colour",
            Integer.toHexString(context.getColor(R.color.map_land)),
            Integer.toHexString(loadingColour(layout, night, orientation)),
        )
    }

    private fun loadingColour(
        @LayoutRes layout: Int,
        night: Int,
        orientation: Int = Configuration.ORIENTATION_PORTRAIT,
    ): Int {
        val context = contextFor(night, orientation)
        var colour = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            MapLibre.getInstance(context.applicationContext)
            val screen = LayoutInflater.from(context).inflate(layout, null, false)
            val map = screen.findViewById<View>(R.id.map)
            val cover =
                map.foreground as? ColorDrawable ?: error("the map has no plain loading cover")
            colour = cover.color
        }
        return colour
    }

    private fun contextFor(night: Int, orientation: Int): Context {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(target.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            this.orientation = orientation
        }
        return ContextThemeWrapper(
            target.createConfigurationContext(configuration),
            R.style.Theme_RoueLibre,
        )
    }

    private companion object {
        const val NIGHT = Configuration.UI_MODE_NIGHT_YES
        const val DAY = Configuration.UI_MODE_NIGHT_NO

        /** Half-way down the 0–255 scale; the cream measured 231. */
        const val DARK_LUMINANCE = 128.0
    }
}
