package io.github.mgdx.rouelibre.ui.storage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When leaving the storage screen opened for a received place gives that
 * place up, and the city put into service for it with it (SPEC §7.8): Paris
 * accepted for a link, then Back before any download, left Paris in service
 * and a map saying its tiles were missing.
 */
class AwaitedPlaceAbandonTest {

    @Test
    fun `leaving before the city is complete gives it up`() {
        assertTrue(
            leavesTheCityUnfinished(
                isRemoving = true,
                handedOverToTheMap = false,
                superseded = false,
            ),
        )
    }

    @Test
    fun `a rotation gives nothing up`() {
        assertFalse(
            leavesTheCityUnfinished(
                isRemoving = false,
                handedOverToTheMap = false,
                superseded = false,
            ),
        )
    }

    @Test
    fun `the screen leaving for the map once the city is complete gives nothing up`() {
        assertFalse(
            leavesTheCityUnfinished(
                isRemoving = true,
                handedOverToTheMap = true,
                superseded = false,
            ),
        )
    }

    @Test
    fun `a new link dropping the screen settles the city itself`() {
        assertFalse(
            leavesTheCityUnfinished(
                isRemoving = true,
                handedOverToTheMap = false,
                superseded = true,
            ),
        )
    }
}
