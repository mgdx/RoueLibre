package io.github.mgdx.rouelibre.ui.address

import io.github.mgdx.rouelibre.core.DataError
import io.github.mgdx.rouelibre.core.Outcome
import io.github.mgdx.rouelibre.core.address.AddressEntryKind
import io.github.mgdx.rouelibre.core.address.AddressResult
import io.github.mgdx.rouelibre.core.address.PositionPrecision
import io.github.mgdx.rouelibre.core.geo.Coordinates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tests of the address search screen's three states.
 *
 * The one that matters is the middle one. On Strasbourg's hundred and sixty-two
 * thousand streets a scan runs for seconds, and the screen used to spend them
 * asserting the opposite of what it was about to answer: "Nothing matches", for
 * three seconds, over a street it then found. The state machine is driven here
 * against a search that answers only when the test lets it, which is what makes
 * that window observable at all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AddressSearchViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    /** The search in flight, completed by the test when it chooses. */
    private var pending = CompletableDeferred<Outcome<List<AddressResult>>>()

    /**
     * The index's availability, as [AddressIndex.isIndexInstalled] emits it.
     *
     * A shared flow rather than a state flow: a replaced index emits `true`
     * over `true`, which a state flow would swallow.
     */
    private val indexInstalled = MutableSharedFlow<Boolean>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    ).apply { tryEmit(true) }

    /** Says the index is now [installed], or replaced if it already was. */
    private fun indexIs(installed: Boolean) {
        indexInstalled.tryEmit(installed)
    }

    /**
     * The searches asked for, each answered when the test completes its own
     * deferred: what tells an old query's late answer from a new one's.
     */
    private val asked = mutableMapOf<String, CompletableDeferred<Outcome<List<AddressResult>>>>()

    private fun model(
        lookUp: suspend (String) -> Outcome<List<AddressResult>> = { pending.await() },
    ) = AddressSearchViewModel(
        indexInstalled = indexInstalled,
        lookUpAddresses = lookUp,
    )

    /** A model whose every query waits on its own entry in [asked]. */
    private fun modelAnsweringPerQuery() = model(
        lookUp = { query -> asked.getOrPut(query) { CompletableDeferred() }.await() },
    )

    private fun answer(results: List<AddressResult>) {
        pending.complete(Outcome.Success(results))
    }

    @Before
    fun useTestDispatcher() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun releaseDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `nothing typed invites typing and asserts no absence`() = runTest(dispatcher) {
        val viewModel = model()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals("", state.query)
        assertFalse(state.isSearching)
        assertFalse("an untouched screen must claim nothing", state.hasNoMatch)
    }

    @Test
    fun `a search still running claims no absence`() = runTest(dispatcher) {
        val viewModel = model()
        viewModel.onQueryChanged("Rue Pierre de Martimprey")

        // From the keystroke onwards, before the debounce has even elapsed:
        // this is the instant the screen used to conclude from.
        assertTrue(viewModel.state.value.isSearching)
        assertFalse(viewModel.state.value.hasNoMatch)

        // And through the whole scan, which here is as long as the test likes.
        advanceTimeBy(5_000)
        assertTrue(viewModel.state.value.isSearching)
        assertFalse(
            "the screen must not answer for a search it has not run",
            viewModel.state.value.hasNoMatch,
        )

        answer(listOf(RESULT))
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.isSearching)
        assertFalse(state.hasNoMatch)
        assertEquals(listOf(RESULT), state.results)
    }

    @Test
    fun `a finished search that found nothing does say so`() = runTest(dispatcher) {
        val viewModel = model()
        viewModel.onQueryChanged("zzzzz")
        answer(emptyList())
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.isSearching)
        assertTrue("a real absence must still be announced", state.hasNoMatch)
    }

    @Test
    fun `a query typed over a finished empty one claims no absence again`() = runTest(dispatcher) {
        // The sequence that produced the fault: a first query answers nothing,
        // a second is typed, and the empty result of the first is still in the
        // state while the label already shows the second.
        val viewModel = model()
        viewModel.onQueryChanged("Rue")
        answer(emptyList())
        advanceUntilIdle()
        assertTrue(viewModel.state.value.hasNoMatch)

        pending = CompletableDeferred()
        viewModel.onQueryChanged("Rue Pierre de Martimprey")

        assertTrue(viewModel.state.value.isSearching)
        assertFalse(viewModel.state.value.hasNoMatch)
    }

    @Test
    fun `clearing the field leaves nothing asserted`() = runTest(dispatcher) {
        val viewModel = model()
        viewModel.onQueryChanged("zzzzz")
        answer(emptyList())
        advanceUntilIdle()

        viewModel.onQueryChanged("")
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.isSearching)
        assertFalse(state.hasNoMatch)
        assertEquals(emptyList<AddressResult>(), state.results)
    }

    @Test
    fun `an index that is not installed is not a fruitless search`() = runTest(dispatcher) {
        indexIs(false)
        val viewModel = model()
        viewModel.onQueryChanged("Rue de la Gare")
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.isIndexInstalled)
        assertFalse(state.isSearching)
        assertFalse(
            "an absent index calls for installing it, not for retyping",
            state.hasNoMatch,
        )
    }

    @Test
    fun `an index installed behind the screen is picked up without typing`() = runTest(dispatcher) {
        indexIs(false)
        val viewModel = model()
        advanceUntilIdle()

        // The screen reads the absence before anything is typed, and so would
        // still show it on the way back, had the model only read it once.
        assertFalse(viewModel.state.value.isIndexInstalled)

        // The index arrives while the screen is behind the storage screen: the
        // collect in the model runs on regardless of the screen being stopped,
        // so the state follows there, not on the way back.
        indexIs(true)
        advanceUntilIdle()

        // No keystroke and no re-opening: the state is already what it owes,
        // so the screen shows the prompt rather than "install the index".
        assertTrue(viewModel.state.value.isIndexInstalled)
        assertFalse(
            "nothing is typed, so nothing is asserted absent",
            viewModel.state.value.hasNoMatch,
        )
    }

    @Test
    fun `a cancelled query is re-run when the index arrives`() = runTest(dispatcher) {
        indexIs(false)
        val viewModel = model()
        viewModel.onQueryChanged("Rue de la Gare")
        advanceUntilIdle()

        // The search was cancelled by the absent index and owes nothing now.
        assertFalse(viewModel.state.value.isSearching)
        assertFalse(viewModel.state.value.hasNoMatch)

        // The index arrives while the query is still in the field.
        pending = CompletableDeferred()
        indexIs(true)
        advanceUntilIdle()

        // The query is owed again, not left as a false "no match".
        assertTrue(
            "the query must be re-run, not read as a fruitless search",
            viewModel.state.value.isSearching,
        )

        answer(listOf(RESULT))
        advanceUntilIdle()
        assertTrue(viewModel.state.value.results.contains(RESULT))
    }

    @Test
    fun `an answered query is not re-run when the index is replaced`() = runTest(dispatcher) {
        indexIs(false)
        val viewModel = model()
        advanceUntilIdle()

        // Type while the index is absent: the guard aborts the scan.
        viewModel.onQueryChanged("Rue de la Gare")
        advanceUntilIdle()
        assertFalse("the absent index aborts the search", viewModel.state.value.isSearching)

        // The index arrives and the query is re-owed; here it answers with
        // nothing — a real absence, once answered.
        pending = CompletableDeferred()
        indexIs(true)
        advanceUntilIdle()
        answer(emptyList())
        advanceUntilIdle()
        assertFalse(
            "an answered search is not still running",
            viewModel.state.value.isSearching,
        )
        assertTrue(
            "the query has been answered, even with no result",
            viewModel.state.value.queryAnswered,
        )

        // A replaced index must not re-owe the same query: a second scan would
        // flicker NoMatch → Searching → NoMatch and burn a full index scan.
        indexIs(true)
        advanceUntilIdle()
        assertFalse(
            "an already-answered query must not be re-owed",
            viewModel.state.value.isSearching,
        )
    }

    @Test
    fun `a re-run overtaken by typing does not answer for the new query`() = runTest(dispatcher) {
        indexIs(false)
        val viewModel = modelAnsweringPerQuery()
        viewModel.onQueryChanged("Rue de la Gare")
        advanceUntilIdle()

        // The index arrives: the cancelled query is re-run, and is in flight.
        indexIs(true)
        advanceUntilIdle()
        assertTrue("the re-run is under way", asked.containsKey("Rue de la Gare"))

        // A letter is typed before it answers, and the new query is in flight.
        viewModel.onQueryChanged("Rue de la Garenne")
        advanceUntilIdle()
        assertTrue(asked.containsKey("Rue de la Garenne"))

        // The old query answers late, and with nothing: that must neither end
        // the new search nor announce an absence for it.
        asked.getValue("Rue de la Gare").complete(Outcome.Success(emptyList()))
        advanceUntilIdle()
        assertTrue(
            "the new query is still owed",
            viewModel.state.value.isSearching,
        )
        assertFalse(
            "an old query's empty answer is not the new query's absence",
            viewModel.state.value.hasNoMatch,
        )

        // Nor may an old query's rows stand for the new one.
        asked.getValue("Rue de la Garenne").complete(Outcome.Success(listOf(RESULT)))
        advanceUntilIdle()
        assertEquals(listOf(RESULT), viewModel.state.value.results)
        assertFalse(viewModel.state.value.isSearching)
    }

    @Test
    fun `a failed query is run again when the index is replaced`() = runTest(dispatcher) {
        val viewModel = model()
        viewModel.onQueryChanged("Rue de la Gare")
        pending.complete(Outcome.Failure(DataError.LocalStorageFailure("unreadable")))
        advanceUntilIdle()

        // The read failed: an error, and no verdict on the street.
        assertTrue(viewModel.state.value.error != null)
        assertFalse("a failure is no verdict", viewModel.state.value.queryAnswered)

        // The faulty index is replaced from the storage screen.
        pending = CompletableDeferred()
        indexIs(true)
        advanceUntilIdle()

        // The query is asked of the new index, the old error put away.
        assertTrue("the failed query is owed again", viewModel.state.value.isSearching)
        assertEquals(null, viewModel.state.value.error)
        answer(listOf(RESULT))
        advanceUntilIdle()
        assertEquals(listOf(RESULT), viewModel.state.value.results)
    }

    @Test
    fun `an index removed while the screen is open is asked for again`() = runTest(dispatcher) {
        val viewModel = model()
        viewModel.onQueryChanged("Rue de la Gare")
        answer(emptyList())
        advanceUntilIdle()
        assertTrue(viewModel.state.value.hasNoMatch)

        indexIs(false)
        advanceUntilIdle()

        // Not "no match found" against an index that is gone: install it.
        assertFalse(viewModel.state.value.isIndexInstalled)
        assertFalse(viewModel.state.value.hasNoMatch)
    }

    private companion object {
        val RESULT = AddressResult(
            streetId = 1,
            houseNumber = null,
            houseNumberSuffix = "",
            streetName = "Rue Pierre de Martimprey",
            city = "Aisonville-et-Bernoville",
            postcode = "02110",
            kind = AddressEntryKind.Street,
            position = Coordinates(49.90, 3.60),
            precision = PositionPrecision.StreetOnly,
            distanceInMetres = null,
            language = "fr",
        )
    }
}
