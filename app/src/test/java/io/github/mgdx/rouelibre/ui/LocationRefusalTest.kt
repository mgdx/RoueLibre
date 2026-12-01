package io.github.mgdx.rouelibre.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a refused location request points to the settings page (SPEC §10). */
class LocationRefusalTest {

    @Test
    fun `a press the system turns down without a dialog points to the settings`() {
        assertTrue(
            refusalCallsForSettings(
                pressed = true,
                rationaleBefore = false,
                rationaleAfter = false,
            ),
        )
    }

    @Test
    fun `a first dialog refused does not`() {
        assertFalse(
            refusalCallsForSettings(pressed = true, rationaleBefore = false, rationaleAfter = true),
        )
    }

    @Test
    fun `a second dialog refused for good does not either`() {
        assertFalse(
            refusalCallsForSettings(pressed = true, rationaleBefore = true, rationaleAfter = false),
        )
    }

    @Test
    fun `a dialog refused again that may still come back does not`() {
        assertFalse(
            refusalCallsForSettings(pressed = true, rationaleBefore = true, rationaleAfter = true),
        )
    }

    @Test
    fun `a request nobody pressed for never does, whatever the flag says`() {
        for (before in listOf(false, true)) {
            for (after in listOf(false, true)) {
                assertFalse(
                    "before=$before after=$after",
                    refusalCallsForSettings(
                        pressed = false,
                        rationaleBefore = before,
                        rationaleAfter = after,
                    ),
                )
            }
        }
    }

    @Test
    fun `the flag read as the request goes out is the one weighed`() {
        var flag = true
        val reading = RefusalReading { flag }
        reading.requestGoingOut(pressed = true)
        flag = false
        // True before and false after: a dialog shown and refused again, not
        // a silent refusal. Reading the flag only on the answer would have
        // seen false twice and pointed to the settings.
        assertFalse(reading.refusalCallsForSettings())
    }

    @Test
    fun `a silent refusal of a press is read as one`() {
        val reading = RefusalReading { false }
        reading.requestGoingOut(pressed = true)
        assertTrue(reading.refusalCallsForSettings())
    }

    @Test
    fun `an answer finding no request noted, as after a rebuild, never does`() {
        val reading = RefusalReading { false }
        assertFalse(reading.refusalCallsForSettings())
    }

    @Test
    fun `the press noted is the latest one`() {
        val reading = RefusalReading { false }
        reading.requestGoingOut(pressed = true)
        reading.requestGoingOut(pressed = false)
        assertFalse(reading.refusalCallsForSettings())
    }
}
