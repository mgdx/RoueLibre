package io.github.mgdx.rouelibre.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The files in service follow the city the settings name, whatever the order
 * readers and a change of city run in.
 */
class CityInServiceGateTest {

    /**
     * Paris put into service for a received place while a screen of Lille was
     * reading the city in service: the reader had read Lille, the change then
     * wrote and served Paris, and the reader served Lille over it — the
     * storage screen of Paris listed Lille's 44.1 MB as its own.
     */
    @Test
    fun `a reader of the old city does not serve it over a change of city`() = runTest {
        var setting: String? = "vlille"
        var served: String? = null
        val readerHasRead = CompletableDeferred<Unit>()
        val changeMayGoOn = CompletableDeferred<Unit>()
        var reads = 0
        val gate = CityInServiceGate(
            read = {
                val value = setting
                // The first read stops between reading and serving, as a
                // settings read dispatched elsewhere does.
                if (reads++ == 0) {
                    readerHasRead.complete(Unit)
                    changeMayGoOn.await()
                }
                value
            },
            write = { setting = it },
            serve = { served = it },
        )

        val reader = launch { gate.current() }
        readerHasRead.await()
        val change = launch { gate.switchTo("velib") }
        yield()
        changeMayGoOn.complete(Unit)
        reader.join()
        change.join()

        assertEquals("velib", setting)
        assertEquals("velib", served)
    }

    @Test
    fun `a reader serves the city the settings name`() = runTest {
        var served: String? = null
        val gate = CityInServiceGate(read = { "vlille" }, write = {}, serve = { served = it })

        assertEquals("vlille", gate.current())
        assertEquals("vlille", served)
    }
}
