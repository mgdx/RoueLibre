package io.github.mgdx.rouelibre.ui.journey

import io.github.mgdx.rouelibre.core.gbfs.GbfsParser
import io.github.mgdx.rouelibre.data.network.GbfsRemoteSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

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
     * The bound is held against a request that is really blocked: a server
     * that does not answer, behind the very client call the stations are
     * fetched with. A blocking read used to sit out the socket's own timeouts
     * — up to thirty-five seconds — whatever the bound said.
     */
    @Test
    fun `a network that never answers is waited for no longer than the bound`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().code(200).headersDelay(1, TimeUnit.MINUTES).build())
        val source = GbfsRemoteSource(
            client = OkHttpClient.Builder().readTimeout(1, TimeUnit.MINUTES).build(),
            parser = GbfsParser(),
            userAgent = "RoueLibre/test",
            unnamedStationLabel = { "" },
            ioDispatcher = Dispatchers.IO,
        )
        try {
            val started = System.nanoTime()

            val stations = runBlocking {
                stationsOnceKnown(
                    known = { emptyList<String>() },
                    fetch = { source.fetchDiscovery(server.url("/gbfs.json").toString()) },
                    timeoutMillis = BOUND_MILLIS,
                )
            }

            val waitedMillis = (System.nanoTime() - started) / 1_000_000
            assertTrue(stations.isEmpty())
            assertTrue("waited $waitedMillis ms", waitedMillis < BOUND_MILLIS + LEEWAY_MILLIS)
        } finally {
            server.close()
        }
    }

    private companion object {
        /** A bound short enough for a test, the request stalled far beyond it. */
        const val BOUND_MILLIS = 300L

        /** What a cancelled call is given to return, on a busy machine. */
        const val LEEWAY_MILLIS = 5_000L

        val ROQUEBIKE = listOf("Plaza de Toros", "Avenida del Mediterráneo")
        val V_LILLE = listOf("Rihour", "Gare Lille Flandres")
    }
}
