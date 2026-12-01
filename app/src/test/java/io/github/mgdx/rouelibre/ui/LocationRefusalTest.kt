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
    fun `the request made as the map opens never does`() {
        assertFalse(
            refusalCallsForSettings(
                pressed = false,
                rationaleBefore = false,
                rationaleAfter = false,
            ),
        )
    }
}
