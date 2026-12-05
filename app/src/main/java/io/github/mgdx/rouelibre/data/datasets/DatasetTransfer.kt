package io.github.mgdx.rouelibre.data.datasets

import io.github.mgdx.rouelibre.core.DataError
import io.github.mgdx.rouelibre.core.Outcome
import io.github.mgdx.rouelibre.core.data.DataManifest
import io.github.mgdx.rouelibre.core.data.DatasetImportResult
import io.github.mgdx.rouelibre.core.data.DatasetKind
import io.github.mgdx.rouelibre.core.data.DatasetRejection
import io.github.mgdx.rouelibre.core.data.ManifestDataset
import io.github.mgdx.rouelibre.core.data.MeteredTransferGate
import io.github.mgdx.rouelibre.data.network.ConnectionCost
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Why the last transfer stopped short of a set.
 *
 * @property kind the set that did not arrive.
 * @property error what the connection or the server answered.
 */
data class TransferFailure(val kind: DatasetKind, val error: DataError)

/**
 * Where the application's dataset transfer stands.
 *
 * @property isRunning a transfer has been asked for and has not ended.
 * @property progress the file coming down, once its first byte has arrived.
 * @property manifest the release the transfer, running or last run, carries
 *   out: a storage screen opened in the middle of it reads the sizes and the
 *   outcome against the very manifest that was pressed on.
 * @property failure why the last transfer stopped, until another one starts.
 * @property heldBackByMetering the transfer is waiting for a connection nobody
 *   is billed for — refused before starting, or stopped in the middle.
 */
data class TransferState(
    val isRunning: Boolean = false,
    val progress: DownloadProgress? = null,
    val manifest: DataManifest? = null,
    val failure: TransferFailure? = null,
    val heldBackByMetering: Boolean = false,
)

/** What a transfer has to announce to whoever is looking, once each. */
sealed interface TransferEvent {
    /** A set has been received, verified and put in place. */
    data class Installed(val kind: DatasetKind) : TransferEvent

    /** A set was received and refused, for the reason given. */
    data class Rejected(val kind: DatasetKind, val reason: DatasetRejection) : TransferEvent

    /** A set did not arrive; the sets after it were not attempted. */
    data class Failed(val kind: DatasetKind, val error: DataError) : TransferEvent

    /**
     * Nothing is coming down because the connection bills (SPEC §4.4).
     *
     * @param wasUnderWay the transfer had begun and has just been stopped,
     *   rather than being refused before its first byte.
     */
    data class HeldBack(val wasUnderWay: Boolean) : TransferEvent
}

/**
 * Carries out the dataset transfer the storage screen asks for (SPEC §4.4).
 *
 * **It belongs to the application, not to the screen.** The transfer used to
 * run in the storage screen's own scope, so pressing Back a second after
 * "Download 7.6 MB" cancelled it without a word: the partial file stayed where
 * it stopped, and the city just chosen became the one in service with no map,
 * no journeys and no addresses. A transfer started by a press and carried on
 * after the screen has gone is not a resumption from the background — the press
 * was the user's, and nothing here ever starts without one. The screen remains
 * the only place that shows the transfer and the only one that starts it.
 *
 * **The billing rule goes with the transfer.** A Wi-Fi lost for a mobile plan
 * while nobody is looking at the storage screen must stop the transfer just the
 * same, so the watch on billing runs for as long as the transfer does, here,
 * rather than in the screen. The exemption granted by "Download anyway" is held
 * here for the same reason, and spent when the transfer ends.
 *
 * **One lock orders everything that touches the working directory or the city
 * the sets go into.** A transfer holds it from its first request to its last
 * byte, so two never write at once; a change of city, the deletion of a city
 * and the deletion of the partial files take it too, after stopping whatever
 * transfer there is. A cancelled transfer is not over: a read blocks until its
 * buffer arrives, and only the lock, released once the transfer has truly
 * ended, says when it is. Nothing that holds the lock may wait for it again —
 * the lock is not reentrant, and none of the work done under it calls back
 * here.
 *
 * **It lives as long as the process does**, and no longer: a process killed in
 * the background takes the transfer with it, and the partial file left behind
 * is resumed from its offset on the next press, as after any interruption.
 *
 * @param scope the application's scope, which no screen cancels. Its
 *   dispatcher is the main one, so that the state and the gate are only ever
 *   touched from one thread.
 * @param download fetches one set into a working directory — see
 *   [DatasetDownloader.download].
 * @param install puts the files received in place — see [DatasetStore.install].
 * @param workDirectory where to drop what is being downloaded, one directory
 *   per set.
 * @param connectionCost what the connection in use bills.
 * @param unmeteredOnly what the setting says about billed connections
 *   (SPEC §7.6).
 * @param ioDispatcher where the partial files are deleted.
 */
class DatasetTransfer(
    private val scope: CoroutineScope,
    private val download: suspend (
        dataset: ManifestDataset,
        directory: File,
        onProgress: (DownloadProgress) -> Unit,
    ) -> Outcome<List<File>>,
    private val install: suspend (
        kind: DatasetKind,
        files: List<File>,
        fingerprint: String,
    ) -> DatasetImportResult,
    private val workDirectory: File,
    private val connectionCost: ConnectionCost,
    private val unmeteredOnly: Flow<Boolean>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val mutableState = MutableStateFlow(TransferState())

    /** Where the transfer stands, for whichever screen is looking. */
    val state: StateFlow<TransferState> = mutableState.asStateFlow()

    // Not replayed: an outcome nobody was there to hear is carried by [state]
    // and by the store's inventory, which is what a screen opened later reads.
    private val mutableEvents = MutableSharedFlow<TransferEvent>(extraBufferCapacity = EVENT_BUFFER)

    /** The outcomes to announce, to the screens listening when they happen. */
    val events: SharedFlow<TransferEvent> = mutableEvents.asSharedFlow()

    /** The rule on billed connections, and the exemption that lifts it once. */
    private val gate = MeteredTransferGate()

    /** See the class's description: one holder at a time, never reentered. */
    private val lock = Mutex()

    /** The transfer last started, running, stopping or waiting for its turn. */
    private var job: Job? = null

    /**
     * Whether a transfer is under way and not stopping.
     *
     * A press then has nothing to add. A transfer that is stopping is not
     * under way: a press made meanwhile — "Download anyway" after a Wi-Fi
     * lost — starts the next one, which waits for its turn.
     */
    val isUnderWay: Boolean
        get() = job?.isActive == true

    /**
     * Whether a transfer may run right now.
     *
     * @param unmeteredOnly what the setting says (SPEC §7.6).
     * @param metered whether the connection in use bills what goes over it.
     */
    fun mayRun(unmeteredOnly: Boolean, metered: Boolean): Boolean =
        gate.mayRun(unmeteredOnly, metered)

    /** Lets the next transfer run whatever the connection bills, this once. */
    fun exemptOneTransfer() {
        gate.exemptOneTransfer()
    }

    /** Refuses the transfer before its first byte, and says so. */
    fun holdBack() {
        mutableState.update { it.copy(heldBackByMetering = true, progress = null) }
        mutableEvents.tryEmit(TransferEvent.HeldBack(wasUnderWay = false))
    }

    /**
     * The connection no longer bills: the transfer held back is no longer
     * waiting for anything but a press.
     */
    fun releaseHoldBack() {
        mutableState.update { it.copy(heldBackByMetering = false) }
    }

    /**
     * Downloads and installs the [kinds] the [manifest] announces, in order.
     *
     * Only ever called on a press. Does nothing while a transfer is under way
     * (see [isUnderWay]); after one that is stopping, it runs once that one has
     * ended. The sets after one that fails are not attempted: a connection that
     * has just failed would fail them too, ten seconds at a time.
     */
    fun start(manifest: DataManifest, kinds: List<DatasetKind>) {
        if (isUnderWay) return
        mutableState.value = TransferState(isRunning = true, manifest = manifest)
        // Started only once it is recorded as the last one: a transfer with
        // nothing to fetch can end within the launch itself, and must find
        // itself the last one started when it does.
        val transfer = scope.launch(start = CoroutineStart.LAZY) {
            val transfer = coroutineContext.job
            // Held in its own name, so that a change of city can tell this
            // transfer holding the lock from anything else that does.
            lock.withLock(owner = transfer) {
                val billing = launch { stopWhenBilled(transfer) }
                try {
                    for (kind in kinds) {
                        val dataset = manifest.datasetFor(kind) ?: continue
                        if (!transferOne(dataset)) break
                    }
                } finally {
                    billing.cancel()
                    // A transfer pressed for while this one was stopping owns
                    // the state and the exemption: "Download anyway" was meant
                    // for it.
                    if (job === transfer) {
                        // Also on the way out of a cancellation, which is how a
                        // connection that starts billing ends a transfer: the
                        // exemption is spent with the transfer that carried it,
                        // so the next one asks again.
                        gate.transferEnded()
                        mutableState.update { it.copy(isRunning = false, progress = null) }
                    }
                }
            }
        }
        job = transfer
        transfer.start()
    }

    /** Fetches and installs one set, and answers whether to go on to the next. */
    private suspend fun transferOne(dataset: ManifestDataset): Boolean {
        val kind = dataset.kind
        val outcome = download(dataset, File(workDirectory, kind.id)) { progress ->
            mutableState.update { it.copy(progress = progress) }
        }
        return when (outcome) {
            is Outcome.Failure -> {
                mutableState.update { it.copy(failure = TransferFailure(kind, outcome.error)) }
                mutableEvents.emit(TransferEvent.Failed(kind, outcome.error))
                false
            }

            is Outcome.Success -> {
                val installed = install(kind, outcome.value, dataset.fingerprint)
                mutableEvents.emit(
                    when (installed) {
                        is DatasetImportResult.Installed -> TransferEvent.Installed(kind)
                        is DatasetImportResult.Rejected ->
                            TransferEvent.Rejected(kind, installed.reason)
                    },
                )
                true
            }
        }
    }

    /**
     * Stops [transfer] where it stands the moment the connection starts billing.
     *
     * A gigabyte that carries on in silence over a mobile plan is precisely what
     * the setting promises to avoid; what has arrived stays on disk, and the
     * next attempt asks the server for the rest.
     */
    private suspend fun stopWhenBilled(transfer: Job) {
        combine(unmeteredOnly, connectionCost.metered) { only, metered ->
            gate.mayRun(only, metered)
        }.first { allowed -> !allowed }
        mutableState.update { it.copy(heldBackByMetering = true, progress = null) }
        mutableEvents.emit(TransferEvent.HeldBack(wasUnderWay = true))
        transfer.cancel()
    }

    /**
     * Abandons whatever transfer there is, then runs [block] before any other
     * can start.
     *
     * The store installs into the directory of the city in service at the
     * moment a set arrives: a transfer left to run past a change of city would
     * put one city's map into another's folder. [block] runs once the transfer
     * has truly ended — the lock says so — and a transfer pressed for in the
     * meantime is abandoned with it rather than left to start in the new city.
     * What has already arrived stays in the working directory, as after any
     * interruption, unless [discardLeftovers] asks otherwise.
     *
     * @param discardLeftovers also deletes every partial file, after [block]:
     *   nothing says which city a partial file began for.
     */
    suspend fun <T> abandonWhile(discardLeftovers: Boolean = false, block: suspend () -> T): T {
        job?.cancel()
        return lock.withLock {
            // Pressed for while this waited: queued behind it, a transfer that
            // ran now would run for the city about to change.
            job?.cancel()
            job = null
            // A press queued behind the lock and cancelled there never reaches
            // its own end: the exemption it carried would outlive it, and let
            // the next transfer onto a billed connection without asking.
            gate.transferEnded()
            mutableState.value = TransferState()
            try {
                block()
            } finally {
                if (discardLeftovers) deleteWorkDirectory()
            }
        }
    }

    /**
     * Puts a city into service, after abandoning whatever transfer there is
     * — see [abandonWhile] — unless it is already the one served.
     *
     * Whether it is served is read again under the lock: chosen while the
     * city in service was being deleted, that very city was "already served"
     * when asked, and out of service a moment later, with the choice lost.
     * Not cancellable by its caller, for the same reason as a deletion: a
     * rotation while it waits must not leave the transfer abandoned and the
     * city unchanged.
     *
     * @param isServed whether the city asked for is the one in service.
     * @param serve puts it into service; called with the lock held.
     */
    suspend fun switchCity(isServed: suspend () -> Boolean, serve: suspend () -> Unit) {
        withContext(NonCancellable) {
            // Served already, and nothing holds the lock but, perhaps, its own
            // transfer under way, which choosing the same city again must not
            // stop. A transfer merely pressed for does not count: what holds
            // the lock then may be a deletion of this very city.
            if (isServed() && (!lock.isLocked || runningTransferHoldsLock())) return@withContext
            abandonWhile { if (!isServed()) serve() }
        }
        // Carried out whatever the caller became; what the caller does next —
        // a screen to open on a fragment now gone — is not.
        currentCoroutineContext().ensureActive()
    }

    private fun runningTransferHoldsLock(): Boolean {
        val running = job ?: return false
        return running.isActive && lock.holdsLock(running)
    }

    /** Abandons whatever transfer there is — see [abandonWhile]. */
    suspend fun abandon() {
        abandonWhile {}
    }

    /**
     * Runs [block] if no transfer is running, stopping or waiting, before any
     * can start; does nothing otherwise.
     *
     * @param discardLeftovers also deletes every partial file, after [block].
     * @return whether [block] ran.
     */
    suspend fun whileIdle(discardLeftovers: Boolean = false, block: suspend () -> Unit): Boolean {
        // A transfer just started may not have reached the lock yet.
        if (isUnderWay || !lock.tryLock()) return false
        try {
            block()
            if (discardLeftovers) deleteWorkDirectory()
        } finally {
            lock.unlock()
        }
        return true
    }

    /** Only under the lock: a partial file can pass a gigabyte, hence [ioDispatcher]. */
    private suspend fun deleteWorkDirectory() {
        withContext(ioDispatcher) { workDirectory.deleteRecursively() }
    }

    private companion object {
        /** Room for every announcement a transfer of three sets can make. */
        const val EVENT_BUFFER = 8
    }
}
