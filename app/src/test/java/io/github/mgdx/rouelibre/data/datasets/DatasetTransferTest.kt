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

    /** Stands for the cache directory: nothing here touches the module's own. */
    private val cacheRoot: File = Files.createTempDirectory("cache").toFile()

    @After
    fun deleteCache() {
        cacheRoot.deleteRecursively()
    }

    private val transfer = DatasetTransfer(
        scope = application,
        download = { dataset, _, onProgress ->
            requested += dataset.kind
            onProgress(DownloadProgress(dataset.kind.id, 0, dataset.sizeBytes))
            bytesArrive.await()
            Outcome.Success(listOf(File(dataset.kind.id)))
        },
        install = { kind, _, fingerprint ->
            installed += kind
            DatasetImportResult.Installed(
                InstalledDataset(kind, 1L, fingerprint, Instant.EPOCH, null),
            )
        },
        workDirectory = File(cacheRoot, "downloads"),
        connectionCost = connection,
        unmeteredOnly = unmeteredOnly,
        ioDispatcher = dispatcher,
    )

    /** The press on "Download 7.6 MB", made from the screen. */
    private fun TestScope.pressDownload() {
        screen.launch { transfer.start(manifest, DatasetKind.entries) }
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
        pressDownload()
        screen.cancel()
        advanceUntilIdle()

        val state = transfer.state.value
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

            connection.meteredNow.value = true
            advanceUntilIdle()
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
            connection.meteredNow.value = true
            advanceUntilIdle()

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
    fun `a transfer started while the last one winds down waits for it`() = runTest(dispatcher) {
        // A blocking read only sees the cancellation at its next buffer: the
        // transfer stopped for billing is no longer active, yet still writing.
        // "Download anyway" pressed in that window used to start a second
        // transfer on the same partial file, and the first one's ending then
        // spent the exemption just granted.
        val unwinding = CompletableDeferred<Unit>()
        var writing = 0
        var mostAtOnce = 0
        val slow = transferWith { dataset ->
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
        screen.launch { slow.start(manifest, DatasetKind.entries) }
        advanceUntilIdle()
        connection.meteredNow.value = true
        advanceUntilIdle()

        slow.exemptOneTransfer()
        screen.launch { slow.start(manifest, DatasetKind.entries) }
        advanceUntilIdle()
        assertEquals("started beside the one winding down", listOf(DatasetKind.Tiles), requested)
        assertTrue(slow.state.value.isRunning)

        unwinding.complete(Unit)
        bytesArrive.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, mostAtOnce)
        assertEquals(DatasetKind.entries, installed)
        assertFalse(slow.state.value.isRunning)
    }

    @Test
    fun `a change of city during the wait returns only once the last transfer has ended`() =
        runTest(dispatcher) {
            // The transfer waiting for its predecessor, cancelled by a change
            // of city: abandon() promises that nothing is still writing when it
            // returns, and the predecessor still was.
            val unwinding = CompletableDeferred<Unit>()
            var writing = 0
            val slow = transferWith { dataset ->
                writing++
                try {
                    bytesArrive.await()
                    Outcome.Success(listOf(File(dataset.kind.id)))
                } finally {
                    withContext(NonCancellable) { unwinding.await() }
                    writing--
                }
            }
            screen.launch { slow.start(manifest, DatasetKind.entries) }
            advanceUntilIdle()
            connection.meteredNow.value = true
            advanceUntilIdle()
            slow.exemptOneTransfer()
            screen.launch { slow.start(manifest, DatasetKind.entries) }
            advanceUntilIdle()

            val abandoned = application.launch { slow.abandon() }
            advanceUntilIdle()
            assertFalse("returned while the first one wrote", abandoned.isCompleted)

            unwinding.complete(Unit)
            advanceUntilIdle()
            assertTrue(abandoned.isCompleted)
            assertEquals(0, writing)
        }

    @Test
    fun `the leftovers of the downloads are discarded when nothing is running`() =
        runTest(dispatcher) {
            val root = Files.createTempDirectory("cache").toFile()
            try {
                val directory = File(root, "downloads")
                val leftover = partialIn(directory)
                val idle = transferWith(directory) { Outcome.Success(emptyList()) }

                idle.discardLeftovers()

                assertFalse("the leftover is still there", leftover.exists())
                assertEquals(emptyList<String>(), root.list().orEmpty().toList())
            } finally {
                root.deleteRecursively()
            }
        }

    @Test
    fun `what a killed process left aside is deleted the next time`() = runTest(dispatcher) {
        val root = Files.createTempDirectory("cache").toFile()
        try {
            val aside = File(root, "downloads.discarded-42")
            partialIn(aside)
            transferWith(File(root, "downloads")) { Outcome.Success(emptyList()) }
            advanceUntilIdle()

            assertFalse("the directory moved aside is still there", aside.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `the partial file of a running transfer is not discarded`() = runTest(dispatcher) {
        val root = Files.createTempDirectory("cache").toFile()
        try {
            val directory = File(root, "downloads")
            val partial = partialIn(directory)
            val running = transferWith(directory) {
                bytesArrive.await()
                Outcome.Success(emptyList())
            }
            screen.launch { running.start(manifest, DatasetKind.entries) }
            advanceUntilIdle()

            running.discardLeftovers()

            assertTrue("the transfer's partial file was deleted", partial.exists())
            bytesArrive.complete(Unit)
            advanceUntilIdle()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `the partial file of a transfer still stopping is not discarded`() = runTest(dispatcher) {
        // Cancelled for billing, no longer active, and still writing.
        val root = Files.createTempDirectory("cache").toFile()
        try {
            val directory = File(root, "downloads")
            val partial = partialIn(directory)
            val unwinding = CompletableDeferred<Unit>()
            val stopping = transferWith(directory) {
                try {
                    bytesArrive.await()
                    Outcome.Success(emptyList())
                } finally {
                    withContext(NonCancellable) { unwinding.await() }
                }
            }
            screen.launch { stopping.start(manifest, DatasetKind.entries) }
            advanceUntilIdle()
            connection.meteredNow.value = true
            advanceUntilIdle()

            stopping.discardLeftovers()

            assertTrue("the transfer's partial file was deleted", partial.exists())
            unwinding.complete(Unit)
            advanceUntilIdle()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a transfer started while a change of city waits does not outlive it`() =
        runTest(dispatcher) {
            // abandon() joins a transfer that waits for one still writing; a
            // press on "Download" in that window started another, which the
            // change of city then forgot, left to install into the new city.
            val unwinding = CompletableDeferred<Unit>()
            val slow = transferWith { dataset ->
                try {
                    bytesArrive.await()
                    Outcome.Success(listOf(File(dataset.kind.id)))
                } finally {
                    withContext(NonCancellable) { unwinding.await() }
                }
            }
            screen.launch { slow.start(manifest, DatasetKind.entries) }
            advanceUntilIdle()
            connection.meteredNow.value = true
            advanceUntilIdle()
            slow.exemptOneTransfer()
            screen.launch { slow.start(manifest, DatasetKind.entries) }
            advanceUntilIdle()

            val abandoned = application.launch { slow.abandon() }
            advanceUntilIdle()
            screen.launch { slow.start(manifest, DatasetKind.entries) }
            advanceUntilIdle()
            unwinding.complete(Unit)
            advanceUntilIdle()
            bytesArrive.complete(Unit)
            advanceUntilIdle()

            assertTrue(abandoned.isCompleted)
            assertTrue("a transfer survived the change of city", installed.isEmpty())
            assertEquals(TransferState(), slow.state.value)
        }

    @Test
    fun `the leftovers are deleted on the IO dispatcher, not on the transfer's`() =
        runTest(dispatcher) {
            val io = StandardTestDispatcher()
            val directory = File(cacheRoot, "downloads")
            val leftover = partialIn(directory)
            val idle = transferWith(directory, io) { Outcome.Success(emptyList()) }

            val discarding = application.launch { idle.discardLeftovers() }
            advanceUntilIdle()

            assertFalse("not moved aside", directory.exists())
            val asideBeforeIo = cacheRoot.list().orEmpty().toList()
            assertTrue("deleted before the IO dispatcher ran", asideBeforeIo.isNotEmpty())
            assertFalse(discarding.isCompleted)

            io.scheduler.advanceUntilIdle()
            advanceUntilIdle()

            assertFalse("the leftover is still there", leftover.exists())
            assertEquals(emptyList<String>(), cacheRoot.list().orEmpty().toList())
            assertTrue(discarding.isCompleted)
        }

    /** A partial file in the tiles' working directory under [directory]. */
    private fun partialIn(directory: File): File {
        val partial = File(directory, "tiles/${"a".repeat(64)}.partial")
        partial.parentFile?.mkdirs()
        partial.writeBytes(ByteArray(10))
        return partial
    }

    private fun transferWith(
        directory: File = File(cacheRoot, "downloads"),
        io: CoroutineDispatcher = dispatcher,
        download: suspend (ManifestDataset) -> Outcome<List<File>>,
    ) = DatasetTransfer(
        scope = application,
        download = { dataset, _, _ -> download(dataset) },
        install = { kind, _, fingerprint ->
            installed += kind
            DatasetImportResult.Installed(
                InstalledDataset(kind, 1L, fingerprint, Instant.EPOCH, null),
            )
        },
        workDirectory = directory,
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
