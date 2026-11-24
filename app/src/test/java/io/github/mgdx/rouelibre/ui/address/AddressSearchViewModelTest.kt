package io.github.mgdx.rouelibre.ui.address

import io.github.mgdx.rouelibre.core.Outcome
import io.github.mgdx.rouelibre.core.address.AddressEntryKind
import io.github.mgdx.rouelibre.core.address.AddressResult
import io.github.mgdx.rouelibre.core.address.PositionPrecision
import io.github.mgdx.rouelibre.core.geo.Coordinates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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

    /** The index's availability, as the storage screen re-emits it. */
    private val indexInstalled = MutableStateFlow(true)

    private fun model() = AddressSearchViewModel(
        isIndexInstalled = { indexInstalled.value },
        indexInstalled = indexInstalled,
        lookUpAddresses = { pending.await() },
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
        indexInstalled.value = false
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
        indexInstalled.value = false
        val viewModel = model()
        advanceUntilIdle()

        // The screen reads the absence before anything is typed, and so would
        // still show it on the way back, had the model only read it once.
        assertFalse(viewModel.state.value.isIndexInstalled)

        // The index arrives while the screen is behind the storage screen: the
        // collect in the model runs on regardless of the screen being stopped,
        // so the state follows there, not on the way back.
        indexInstalled.value = true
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
        indexInstalled.value = false
        val viewModel = model()
        viewModel.onQueryChanged("Rue de la Gare")
        advanceUntilIdle()

        // The search was cancelled by the absent index and owes nothing now.
        assertFalse(viewModel.state.value.isSearching)
        assertFalse(viewModel.state.value.hasNoMatch)

        // The index arrives while the query is still in the field.
        pending = CompletableDeferred()
        indexInstalled.value = true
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
    fun `refreshIndexAvailability folds a fresh read into the state`() = runTest(dispatcher) {
        val viewModel = model()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.isIndexInstalled)

        indexInstalled.value = false
        advanceUntilIdle()
        assertFalse(viewModel.state.value.isIndexInstalled)

        // The way-back read asks the index directly, at once.
        indexInstalled.value = true
        launch { viewModel.refreshIndexAvailability() }
        advanceUntilIdle()
        assertTrue(viewModel.state.value.isIndexInstalled)
    }

    @Test
    fun `a query cancelled by the absent index is re-owed on the way back`() = runTest(dispatcher) {
        indexInstalled.value = false
        val viewModel = model()
        advanceUntilIdle()

        // Type while the index is absent: the guard aborts, so the screen owes
        // nothing and — the point of the fix — must not read the empty list as
        // an absence.
        viewModel.onQueryChanged("Rue de la Gare")
        advanceUntilIdle()
        assertFalse("the absent index aborts the search", viewModel.state.value.isSearching)
        assertFalse(
            "a cancelled query is not a fruitless search",
            viewModel.state.value.hasNoMatch,
        )

        // The index arrives and the screen returns: the way-back read re-reads
        // the flag and re-runs the cancelled query, so the empty list does not
        // read as "no match found" for a search that was never run.
        indexInstalled.value = true
        launch { viewModel.refreshIndexAvailability() }
        advanceUntilIdle()

        assertTrue(
            "the way-back read must re-owe the cancelled query",
            viewModel.state.value.isSearching,
        )
        assertFalse(
            "the return must not announce an absence for a search it has not run",
            viewModel.state.value.hasNoMatch,
        )

        answer(listOf(RESULT))
        advanceUntilIdle()
        assertTrue(viewModel.state.value.results.contains(RESULT))
    }

    @Test
    fun `a query already answered is not re-owed on the way back`() = runTest(dispatcher) {
        indexInstalled.value = false
        val viewModel = model()
        advanceUntilIdle()

        // Type while the index is absent: the guard aborts the scan.
        viewModel.onQueryChanged("Rue de la Gare")
        advanceUntilIdle()
        assertFalse("the absent index aborts the search", viewModel.state.value.isSearching)

        // The index arrives and the query is re-owed; here it answers with
        // nothing — a real absence, once answered.
        pending = CompletableDeferred()
        indexInstalled.value = true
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

        // The way-back read must not re-owe the same query: a second scan would
        // flicker NoMatch → Searching → NoMatch and burn a full index scan.
        launch { viewModel.refreshIndexAvailability() }
        advanceUntilIdle()
        assertFalse(
            "an already-answered query must not be re-owed",
            viewModel.state.value.isSearching,
        )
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
