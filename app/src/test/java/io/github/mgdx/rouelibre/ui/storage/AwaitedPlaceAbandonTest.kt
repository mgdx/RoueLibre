package io.github.mgdx.rouelibre.ui.storage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When Back on the storage screen opened for a received place gives that
 * place up, and the city put into service for it with it (SPEC §7.8): Paris
 * accepted for a link, then Back before any download, left Paris in service
 * and a map saying its tiles were missing.
 */
class AwaitedPlaceAbandonTest {

    @Test
    fun `back before the city is complete gives it up`() {
        assertTrue(backGivesUpTheCity(awaitsAPlace = true, handedOverToTheMap = false))
    }

    @Test
    fun `back once the screen has left for the map gives nothing up`() {
        assertFalse(backGivesUpTheCity(awaitsAPlace = true, handedOverToTheMap = true))
    }

    @Test
    fun `back on a storage screen opened for no place is an ordinary back`() {
        assertFalse(backGivesUpTheCity(awaitsAPlace = false, handedOverToTheMap = false))
    }
}
