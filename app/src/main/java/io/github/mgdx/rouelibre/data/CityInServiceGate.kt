package io.github.mgdx.rouelibre.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the city whose files are in service the one the settings name.
 *
 * The dataset store serves one city at a time, and two kinds of caller put a
 * city into it: the change of city, which writes the setting and then serves
 * the new city, and every reader of the city in service, which reads the
 * setting and then serves what it read. Interleaved, a reader that had read
 * the old city before the change wrote the new one served the old city
 * **after** the change had served the new one: the store went on answering
 * for the city left — the storage screen of Paris, freshly put into service
 * for a received place, listed Lille's 44.1 MB as its own — until something
 * read the setting again. Each pair now runs whole, one after the other.
 *
 * @param read reads the identifier the settings hold.
 * @param write writes a new one into the settings.
 * @param serve puts a city's files into service, or none for `null`.
 */
class CityInServiceGate(
    private val read: suspend () -> String?,
    private val write: suspend (String?) -> Unit,
    private val serve: (String?) -> Unit,
) {
    private val lock = Mutex()

    /** Reads the city in service and puts its files into service with it. */
    suspend fun current(): String? = lock.withLock { read().also(serve) }

    /** Makes [id] the city in service, its files with it. */
    suspend fun switchTo(id: String?): Unit = lock.withLock {
        write(id)
        serve(id)
    }
}
