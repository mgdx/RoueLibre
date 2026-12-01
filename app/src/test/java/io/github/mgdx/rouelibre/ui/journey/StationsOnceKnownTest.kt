package io.github.mgdx.rouelibre.ui.journey

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stations a journey is planned with (SPEC §7.8): a link that put another
 * city into service opened its journey on the cache the change of city had
 * just emptied, and said no station was known.
 */
class StationsOnceKnownTest {

    /** Roquetas put into service by a link, its cache emptied by the change. */
    @Test
    fun `an emptied cache is filled from the network before the journey is planned`() = runTest {
        var cache = emptyList<String>()

        val stations = stationsOnceKnown(
            known = { cache },
            fetch = { cache = ROQUEBIKE },
        )

        assertEquals(ROQUEBIKE, stations)
    }

    /** The ordinary opening of a journey: nothing is asked of the network. */
    @Test
    fun `a cache holding stations is used without a request`() = runTest {
        val stations = stationsOnceKnown(
            known = { V_LILLE },
            fetch = { error("the network was asked although stations were known") },
        )

        assertEquals(V_LILLE, stations)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `offline, the journey says at once that no station is known`() = runTest {
        var asked = 0

        val stations = stationsOnceKnown(
            known = { emptyList<String>() },
            // A failed refresh leaves the cache as it was.
            fetch = { asked++ },
        )

        assertTrue(stations.isEmpty())
        assertEquals(1, asked)
        assertEquals(0L, currentTime)
    }

    /**
     * The bound itself. That a GBFS request really stops when the bound runs
     * out is `GbfsRemoteSourceTest`'s, where the request is.
     */
    @Test
    fun `a network that never answers is waited for no longer than the bound`() = runTest {
        val stations = stationsOnceKnown(
            known = { emptyList<String>() },
            fetch = { delay(STATIONS_FETCH_TIMEOUT_MILLIS * 4) },
        )

        assertTrue(stations.isEmpty())
        assertEquals(STATIONS_FETCH_TIMEOUT_MILLIS, currentTime)
    }

    private companion object {
        val ROQUEBIKE = listOf("Plaza de Toros", "Avenida del Mediterráneo")
        val V_LILLE = listOf("Rihour", "Gare Lille Flandres")
    }
}
