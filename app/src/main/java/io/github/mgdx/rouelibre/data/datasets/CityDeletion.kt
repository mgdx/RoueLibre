package io.github.mgdx.rouelibre.data.datasets

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Deletes a city's data, in the order the transfer requires (SPEC §11.9).
 *
 * Deleting the city in service while its sets were coming down used to erase
 * its directory under the transfer, which went on to install the next set into
 * it: the city came back with one set, and the partial file stayed. The
 * transfer is now abandoned first, then the city erased, taken out of service
 * and its partial files deleted, and nothing starts again before the end — see
 * [DatasetTransfer.abandonWhile].
 *
 * The partial files go with it, since nothing says which city they began for
 * and a map given up halfway weighs as much as the space being reclaimed —
 * unless a transfer for another city is running or stopping: those are its
 * own, and that transfer is not the deleted city's to stop.
 *
 * @param transfer the application's dataset transfer.
 * @param isInService whether a city is the one in service.
 * @param deleteData deletes a city's directory — see [DatasetStore.deleteCity].
 * @param stopServing puts no city into service any more, without abandoning
 *   the transfer: it is called with the transfer's lock held.
 */
class CityDeletion(
    private val transfer: DatasetTransfer,
    private val isInService: suspend (String) -> Boolean,
    private val deleteData: suspend (String) -> Unit,
    private val stopServing: suspend () -> Unit,
) {

    /**
     * Deletes city [id]'s data, takes it out of service if it was in, then
     * deletes the partial files.
     *
     * Not cancellable by its caller: it may wait seconds for a transfer to
     * stop, and a screen rotated or left meanwhile would otherwise cut it
     * halfway — the transfer abandoned and the city kept, or the city erased
     * and left in service with no data.
     */
    suspend fun delete(id: String) {
        withContext(NonCancellable) {
            if (transfer.whileIdle(discardLeftovers = true) { deleteAndStopServing(id) }) {
                return@withContext
            }
            if (isInService(id)) {
                transfer.abandonWhile(discardLeftovers = true) { deleteAndStopServing(id) }
            } else {
                // The transfer under way installs into the city in service,
                // which this one is not: its directory can go while it runs.
                deleteData(id)
            }
        }
        // Carried out whatever the caller became; what the caller does next is
        // not — a message on a screen now gone.
        currentCoroutineContext().ensureActive()
    }

    private suspend fun deleteAndStopServing(id: String) {
        deleteData(id)
        // Deleting the data of the city in service means serving none:
        // keeping it active would leave an empty map with nothing to explain
        // why.
        if (isInService(id)) stopServing()
    }
}
