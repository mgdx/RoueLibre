package io.github.mgdx.rouelibre.data.datasets

import io.github.mgdx.rouelibre.core.Outcome
import io.github.mgdx.rouelibre.core.data.DataManifest
import io.github.mgdx.rouelibre.core.data.DatasetImportResult
import io.github.mgdx.rouelibre.core.data.DatasetKind
import io.github.mgdx.rouelibre.core.data.InstalledDataset
import io.github.mgdx.rouelibre.core.data.ManifestDataset
import io.github.mgdx.rouelibre.core.data.ManifestFile
import io.github.mgdx.rouelibre.data.network.ConnectionCost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

/**
 * The dataset transfer outlives the screen that starts it, and never starts on
 * its own (SPEC §4.4).
 *
 * The defect this holds: on the storage screen, "Download 7.6 MB" then Back a
 * second later left a `tiles.mbtiles.partial` frozen where it stood and a city
 * in service with no map, no journeys and no addresses, without a word. The
 * transfer ran in the screen's own scope, and leaving the screen cancelled it.
 * Here the screen is a scope of its own, cancelled the way leaving it cancels
 * a view model's.
 *
 * The second half holds the lock that orders transfers, changes of city and
 * deletions. A transfer that is "stopping" is modelled by a download whose
 * end waits, whatever the cancellation, for [unwinding]: a blocking read sees
 * a cancellation only at its next buffer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DatasetTransferTest {

    private val dispatcher = StandardTestDispatcher()

    /** The application's scope: nothing in these tests cancels it. */
    private val application = CoroutineScope(SupervisorJob() + dispatcher)

    /** The storage screen's scope, cancelled when the user presses Back. */
    private val screen = CoroutineScope(Job() + dispatcher)

    private val connection = FakeConnectionCost()
    private val unmeteredOnly = MutableStateFlow(true)

    /** What the server has been asked for, in order. */
    private val requested = mutableListOf<DatasetKind>()

    /** What has been put in place, in order. */
    private val installed = mutableListOf<DatasetKind>()

    /** Holds every download until the test lets the bytes arrive. */
    private val bytesArrive = CompletableDeferred<Unit>()

    /** Holds the end of a stopping download — see the class's description. */
    private val unwinding = CompletableDeferred<Unit>()

    /** The downloads writing right now, and the most there ever were. */
    private var writing = 0
    private var mostAtOnce = 0

    /** Stands for the cache directory: nothing here touches the module's own. */
    private val cacheRoot: File = Files.createTempDirectory("cache").toFile()

    private val downloads = File(cacheRoot, "downloads")

    @After
    fun deleteCache() {
        cacheRoot.deleteRecursively()
    }

    private val transfer = transferWith { dataset, _ ->
        requested += dataset.kind
        bytesArrive.await()
        Outcome.Success(listOf(File(dataset.kind.id)))
    }

    /** A transfer whose downloads take a while to stop — see [unwinding]. */
    private val slow = transferWith { dataset, _ ->
        requested += dataset.kind
        writing++
        mostAtOnce = maxOf(mostAtOnce, writing)
        try {
            bytesArrive.await()
            Outcome.Success(listOf(File(dataset.kind.id)))
        } finally {
            withContext(NonCancellable) { unwinding.await() }
            writing--
        }
    }

    /** The press on "Download 7.6 MB", made from the screen. */
    private fun TestScope.pressDownload(on: DatasetTransfer = transfer) {
        screen.launch { on.start(manifest, DatasetKind.entries) }
        advanceUntilIdle()
    }

    /** A connection that starts billing: the transfer stops, slowly for [slow]. */
    private fun TestScope.billingStarts() {
        connection.meteredNow.value = true
        advanceUntilIdle()
    }

    @Test
    fun `a transfer carries on after the screen that started it has gone`() = runTest(dispatcher) {
        pressDownload()
        assertEquals(listOf(DatasetKind.Tiles), requested)

        screen.cancel()
        bytesArrive.complete(Unit)
        advanceUntilIdle()

        assertEquals(DatasetKind.entries, installed)
        assertFalse(transfer.state.value.isRunning)
    }

    @Test
    fun `a screen opened during the transfer finds it under way`() = runTest(dispatcher) {
        val shown = transferWith { dataset, onProgress ->
            requested += dataset.kind
            onProgress(DownloadProgress(dataset.kind.id, 0, dataset.sizeBytes))
            bytesArrive.await()
            Outcome.Success(listOf(File(dataset.kind.id)))
        }
        pressDownload(shown)
        screen.cancel()
        advanceUntilIdle()

        val state = shown.state.value
        assertTrue(state.isRunning)
        assertEquals(DatasetKind.Tiles.id, state.progress?.fileName)
        assertEquals(manifest, state.manifest)
    }

    @Test
    fun `nothing starts without a press, whatever the connection does`() = runTest(dispatcher) {
        connection.connected.value = false
        advanceUntilIdle()
        connection.connected.value = true
        connection.meteredNow.value = true
        advanceUntilIdle()
        connection.meteredNow.value = false
        unmeteredOnly.value = false
        advanceUntilIdle()

        assertTrue(requested.isEmpty())
        assertFalse(transfer.state.value.isRunning)
    }

    @Test
    fun `a connection that starts billing stops the transfer nobody is watching`() =
        runTest(dispatcher) {
            pressDownload()
            screen.cancel()

            billingStarts()
            bytesArrive.complete(Unit)
            advanceUntilIdle()

            assertTrue(installed.isEmpty())
            assertFalse(transfer.state.value.isRunning)
            assertTrue(transfer.state.value.heldBackByMetering)
        }

    @Test
    fun `a transfer stopped for billing does not start again when Wi-Fi returns`() =
        runTest(dispatcher) {
            pressDownload()
            screen.cancel()
            billingStarts()

            connection.meteredNow.value = false
            bytesArrive.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(DatasetKind.Tiles), requested)
            assertTrue(installed.isEmpty())
            assertFalse(transfer.state.value.isRunning)
        }

    @Test
    fun `changing city abandons the transfer before anything is installed`() = runTest(dispatcher) {
        pressDownload()
        screen.cancel()

        transfer.abandon()
        bytesArrive.complete(Unit)
        advanceUntilIdle()

        assertTrue(installed.isEmpty())
        assertEquals(TransferState(), transfer.state.value)
    }

    @Test
    fun `a press while a transfer stops waits for it, then runs with its exemption`() =
        runTest(dispatcher) {
            // "Download anyway" pressed while the transfer stopped for billing
            // was still writing: it used to be ignored without a word, or to
            // start beside the first one on the same partial file.
            pressDownload(slow)
            billingStarts()
            assertFalse("stopping is not under way", slow.isUnderWay)

            slow.exemptOneTransfer()
            pressDownload(slow)
            assertEquals("started beside the one stopping", listOf(DatasetKind.Tiles), requested)
            assertTrue(slow.state.value.isRunning)

            // The first one ends while the second waits on its first bytes, its
            // watch on billing running: an exemption spent by the first one's
            // end would stop it here.
            unwinding.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(DatasetKind.Tiles, DatasetKind.Tiles), requested)
            assertTrue("the exemption was spent by the transfer stopped", slow.mayRun(true, true))
            assertTrue(slow.state.value.isRunning)

            bytesArrive.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, mostAtOnce)
            // Still metered: only the exemption, kept for it, let it run.
            assertEquals(DatasetKind.entries, installed)
            assertFalse(slow.state.value.isRunning)
            assertFalse("the exemption outlived its transfer", slow.mayRun(true, true))
        }

    @Test
    fun `abandoning spends the exemption of a press that never ran`() = runTest(dispatcher) {
        pressDownload(slow)
        billingStarts()
        slow.exemptOneTransfer()
        pressDownload(slow)

        application.launch { slow.abandon() }
        advanceUntilIdle()
        unwinding.complete(Unit)
        advanceUntilIdle()

        assertFalse("the next transfer would run billed unasked", slow.mayRun(true, true))
    }

    @Test
    fun `a transfer that ends within its own launch is not left running`() = runTest(dispatcher) {
        // The application's dispatcher is the immediate main one: a transfer
        // with nothing to fetch ends inside launch(), before it could be
        // recorded as the last one started unless it is started afterwards.
        val immediate = DatasetTransfer(
            scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler)),
            download = { _, _, _ -> Outcome.Success(emptyList()) },
            install = { _, _, _ -> error("nothing to install") },
            workDirectory = downloads,
            connectionCost = connection,
            unmeteredOnly = unmeteredOnly,
            ioDispatcher = dispatcher,
        )

        immediate.start(manifest.copy(datasets = emptyList()), DatasetKind.entries)

        assertFalse(immediate.state.value.isRunning)
    }

    @Test
    fun `abandoning returns only once every transfer has stopped`() = runTest(dispatcher) {
        pressDownload(slow)
        billingStarts()
        slow.exemptOneTransfer()
        pressDownload(slow)

        val abandoned = application.launch { slow.abandon() }
        advanceUntilIdle()
        assertFalse("returned while a transfer was writing", abandoned.isCompleted)

        unwinding.complete(Unit)
        advanceUntilIdle()
        assertTrue(abandoned.isCompleted)
        assertEquals(0, writing)
        assertEquals(TransferState(), slow.state.value)
    }

    @Test
    fun `a press during a change of city does not outlive it`() = runTest(dispatcher) {
        pressDownload(slow)
        billingStarts()
        var changedWhileWriting = false
        val changed = application.launch {
            slow.abandonWhile { changedWhileWriting = writing > 0 }
        }
        advanceUntilIdle()

        slow.exemptOneTransfer()
        pressDownload(slow)
        unwinding.complete(Unit)
        advanceUntilIdle()
        bytesArrive.complete(Unit)
        advanceUntilIdle()

        assertTrue(changed.isCompleted)
        assertFalse("the city changed while a transfer wrote", changedWhileWriting)
        assertEquals("a transfer ran past the change", listOf(DatasetKind.Tiles), requested)
        assertTrue(installed.isEmpty())
        assertEquals(TransferState(), slow.state.value)
    }

    @Test
    fun `the partial files are deleted when nothing is running`() = runTest(dispatcher) {
        val leftover = partialIn(downloads)

        val ran = transfer.whileIdle(discardLeftovers = true) {}

        assertTrue(ran)
        assertFalse("the leftover is still there", leftover.exists())
    }

    @Test
    fun `the partial file of a running transfer is never deleted`() = runTest(dispatcher) {
        val partial = partialIn(downloads)
        pressDownload()

        val ran = transfer.whileIdle(discardLeftovers = true) {}

        assertFalse(ran)
        assertTrue("the transfer's partial file was deleted", partial.exists())
    }

    @Test
    fun `the partial file of a transfer still stopping is never deleted`() = runTest(dispatcher) {
        val partial = partialIn(downloads)
        pressDownload(slow)
        billingStarts()

        val ran = slow.whileIdle(discardLeftovers = true) {}

        assertFalse(ran)
        assertTrue("the transfer's partial file was deleted", partial.exists())
        unwinding.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `the partial files are deleted on the IO dispatcher`() = runTest(dispatcher) {
        val io = StandardTestDispatcher()
        val leftover = partialIn(downloads)
        val idle = transferWith(io) { _, _ -> Outcome.Success(emptyList()) }

        val discarding = application.launch { idle.whileIdle(discardLeftovers = true) {} }
        advanceUntilIdle()
        assertTrue("deleted before the IO dispatcher ran", leftover.exists())

        io.scheduler.advanceUntilIdle()
        advanceUntilIdle()
        assertFalse("the leftover is still there", leftover.exists())
        assertTrue(discarding.isCompleted)
    }

    @Test
    fun `deleting the city in service during its transfer leaves neither data nor partial`() =
        runTest(dispatcher) {
            // The directory used to be erased under the transfer, which then
            // installed its next set into it: the city came back with one set,
            // and the partial file stayed.
            val city = File(cacheRoot, "datasets/paris").apply { mkdirs() }
            File(city, "tiles.mbtiles").writeBytes(ByteArray(10))
            val partial = partialIn(downloads)
            var inService: String? = "paris"
            var deletedWhileWriting = false
            pressDownload(slow)

            val deleting = application.launch {
                deletion(slow, { inService }, { inService = null }) {
                    deletedWhileWriting = writing > 0
                    File(cacheRoot, "datasets/$it").deleteRecursively()
                }.delete("paris")
            }
            advanceUntilIdle()
            assertFalse("deleted before the transfer had stopped", deleting.isCompleted)

            unwinding.complete(Unit)
            bytesArrive.complete(Unit)
            advanceUntilIdle()

            assertTrue(deleting.isCompleted)
            assertFalse(deletedWhileWriting)
            assertFalse("the city's directory is back", city.exists())
            assertFalse("the partial file stayed", partial.exists())
            assertEquals(null, inService)
            assertTrue(installed.isEmpty())
        }

    @Test
    fun `deleting the city in service with nothing running takes everything`() =
        runTest(dispatcher) {
            val city = File(cacheRoot, "datasets/paris").apply { mkdirs() }
            val partial = partialIn(downloads)
            var inService: String? = "paris"

            deletion(transfer, { inService }, { inService = null }) {
                File(cacheRoot, "datasets/$it").deleteRecursively()
            }.delete("paris")

            assertFalse(city.exists())
            assertEquals(null, inService)
            assertFalse("the partial file stayed", partial.exists())
        }

    @Test
    fun `a screen left during the deletion does not cut it short`() = runTest(dispatcher) {
        val city = File(cacheRoot, "datasets/paris").apply { mkdirs() }
        val partial = partialIn(downloads)
        var inService: String? = "paris"
        var screenWentOn = false
        pressDownload(slow)
        screen.launch {
            deletion(slow, { inService }, { inService = null }) {
                File(cacheRoot, "datasets/$it").deleteRecursively()
            }.delete("paris")
            // A message, on a screen now gone.
            screenWentOn = true
        }
        advanceUntilIdle()

        // A rotation, while the deletion waits for the transfer to stop.
        screen.cancel()
        unwinding.complete(Unit)
        advanceUntilIdle()

        assertFalse("the city stayed", city.exists())
        assertEquals("the city stayed in service", null, inService)
        assertFalse("the partial file stayed", partial.exists())
        assertFalse("the screen gone went on after the deletion", screenWentOn)
    }

    @Test
    fun `a transfer pressed for just before a deletion is abandoned before it runs`() =
        runTest(dispatcher) {
            // Started, not yet at its lock: the lock alone said nothing ran.
            val city = File(cacheRoot, "datasets/paris").apply { mkdirs() }
            val partial = partialIn(downloads)
            var inService: String? = "paris"
            slow.start(manifest, DatasetKind.entries)

            deletion(slow, { inService }, { inService = null }) {
                File(cacheRoot, "datasets/$it").deleteRecursively()
            }.delete("paris")
            advanceUntilIdle()

            assertTrue("the transfer ran after the deletion", requested.isEmpty())
            assertFalse(city.exists())
            assertFalse("the partial file stayed", partial.exists())
            assertEquals(null, inService)
        }

    @Test
    fun `the city chosen during its own deletion is in service afterwards`() = runTest(dispatcher) {
        var inService: String? = "paris"
        pressDownload(slow)
        application.launch {
            deletion(slow, { inService }, { inService = null }) {}.delete("paris")
        }
        advanceUntilIdle()

        // Chosen again in the list while the deletion waits.
        val chosen = screen.launch {
            slow.switchCity(
                isServed = { inService == "paris" },
                serve = { inService = "paris" },
            )
        }
        advanceUntilIdle()
        assertFalse("the choice returned before the deletion", chosen.isCompleted)

        unwinding.complete(Unit)
        advanceUntilIdle()

        assertEquals("paris", inService)
    }

    @Test
    fun `choosing the city in service again leaves its transfer running`() = runTest(dispatcher) {
        var served = 0
        pressDownload()

        transfer.switchCity(isServed = { true }, serve = { served++ })
        bytesArrive.complete(Unit)
        advanceUntilIdle()

        assertEquals(0, served)
        assertEquals(DatasetKind.entries, installed)
    }

    @Test
    fun `a screen left during a change of city does not cut it short`() = runTest(dispatcher) {
        var inService: String? = "paris"
        var screenWentOn = false
        pressDownload(slow)
        screen.launch {
            slow.switchCity(isServed = { inService == "lille" }, serve = { inService = "lille" })
            // A fragment transaction, on a fragment now gone.
            screenWentOn = true
        }
        advanceUntilIdle()

        screen.cancel()
        unwinding.complete(Unit)
        advanceUntilIdle()

        assertEquals("lille", inService)
        assertTrue(installed.isEmpty())
        assertFalse("the screen gone went on after the change", screenWentOn)
    }

    @Test
    fun `the city chosen during its deletion and a new press is in service afterwards`() =
        runTest(dispatcher) {
            // A press on "Download" while the deletion waited made a transfer
            // under way: choosing the city then returned at once, as if that
            // transfer held the lock, and the deletion took the city out of
            // service after it.
            var inService: String? = "paris"
            pressDownload(slow)
            application.launch {
                deletion(slow, { inService }, { inService = null }) {}.delete("paris")
            }
            advanceUntilIdle()
            pressDownload(slow)

            screen.launch {
                slow.switchCity(
                    isServed = { inService == "paris" },
                    serve = { inService = "paris" },
                )
            }
            advanceUntilIdle()
            unwinding.complete(Unit)
            advanceUntilIdle()

            assertEquals("paris", inService)
        }

    @Test
    fun `deleting another city leaves the transfer and its partial file alone`() =
        runTest(dispatcher) {
            val other = File(cacheRoot, "datasets/lille").apply { mkdirs() }
            val partial = partialIn(downloads)
            var stopped = false
            pressDownload()

            deletion(transfer, { "paris" }, { stopped = true }) {
                File(cacheRoot, "datasets/$it").deleteRecursively()
            }.delete("lille")

            assertFalse(other.exists())
            assertTrue("the running transfer's partial file was deleted", partial.exists())
            assertFalse(stopped)
            bytesArrive.complete(Unit)
            advanceUntilIdle()
            assertEquals(DatasetKind.entries, installed)
        }

    private fun deletion(
        on: DatasetTransfer,
        inService: () -> String?,
        stopServing: () -> Unit,
        deleteData: (String) -> Unit,
    ) = CityDeletion(
        transfer = on,
        isInService = { inService() == it },
        deleteData = { deleteData(it) },
        stopServing = { stopServing() },
    )

    /** A partial file in the tiles' working directory under [directory]. */
    private fun partialIn(directory: File): File {
        val partial = File(directory, "tiles/${"a".repeat(64)}.partial")
        partial.parentFile?.mkdirs()
        partial.writeBytes(ByteArray(10))
        return partial
    }

    private fun transferWith(
        io: CoroutineDispatcher = dispatcher,
        download: suspend (ManifestDataset, (DownloadProgress) -> Unit) -> Outcome<List<File>>,
    ) = DatasetTransfer(
        scope = application,
        download = { dataset, _, onProgress -> download(dataset, onProgress) },
        install = { kind, _, fingerprint ->
            installed += kind
            DatasetImportResult.Installed(
                InstalledDataset(kind, 1L, fingerprint, Instant.EPOCH, null),
            )
        },
        workDirectory = downloads,
        connectionCost = connection,
        unmeteredOnly = unmeteredOnly,
        ioDispatcher = io,
    )

    private class FakeConnectionCost : ConnectionCost {
        val meteredNow = MutableStateFlow(false)
        override val connected = MutableStateFlow(true)
        override fun isMetered(): Boolean = meteredNow.value
        override val metered = meteredNow
    }

    private companion object {
        val manifest = DataManifest(
            formatVersion = 1,
            releaseTag = "data-2026-10",
            generatedAt = "2026-10-06T00:00:00Z",
            network = "acces-velo-saguenay",
            boundingBox = null,
            datasets = DatasetKind.entries.map { kind ->
                ManifestDataset(
                    kind = kind,
                    description = kind.id,
                    files = listOf(
                        ManifestFile(
                            name = "${kind.id}.bin",
                            url = "https://example.invalid/${kind.id}.bin",
                            sizeBytes = 2_500_000,
                            sha256 = "0".repeat(64),
                        ),
                    ),
                )
            },
        )
    }
}
