package io.github.mgdx.rouelibre.ui.address

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.mgdx.rouelibre.core.DataError
import io.github.mgdx.rouelibre.core.Outcome
import io.github.mgdx.rouelibre.core.address.AddressResult
import io.github.mgdx.rouelibre.core.address.WordMatching
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.data.addresses.AddressIndex
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The state of the address search screen.
 *
 * @property query what is typed, raw.
 * @property results the addresses found, best first.
 * @property isSearching a search is owed or under way. True from the keystroke
 *   onwards, not from the moment the scan starts: what lies between the two is
 *   time during which the screen must conclude nothing.
 * @property isIndexInstalled false until the address index is on the device:
 *   the screen then explains what to do instead of finding nothing.
 * @property error the read failure to report, if there is one.
 * @property queryAnswered the index gave the current query a verdict: a list,
 *   even an empty one. A query cancelled by the absent index, or one whose read
 *   failed, has none, and is the one [AddressSearchViewModel] runs again when
 *   the index arrives or is replaced.
 */
data class AddressSearchUiState(
    val query: String = "",
    val results: List<AddressResult> = emptyList(),
    val isSearching: Boolean = false,
    val isIndexInstalled: Boolean = true,
    val error: DataError? = null,
    val queryAnswered: Boolean = false,
) {
    /** True when the query brings nothing back, once the search is done. */
    val hasNoMatch: Boolean
        get() = isIndexInstalled &&
            error == null &&
            !isSearching &&
            query.isNotBlank() &&
            results.isEmpty()
}

/**
 * Drives the offline address search (SPEC §4.3).
 *
 * Two rules govern this model.
 *
 * **No search on the main thread.** The fuzzy scan covers tens of thousands of
 * entries; it lives in [AddressIndex], on the IO dispatcher.
 *
 * **Every keystroke cancels the previous one.** A debounce lets a pause in
 * typing go by before searching, and `collectLatest` abandons the running
 * computation as soon as another letter arrives. Without that, a fifteen-letter
 * query would launch fifteen full scans, fourteen of which would be thrown
 * away.
 *
 * The index reaches this model as the two operations it uses, rather than as
 * the object holding them: what drives the screen is a state machine over a
 * query and an answer, and it is worth being able to run it on the JVM against
 * an answer that takes its time.
 *
 * @property indexInstalled the index's availability, emitted at once and then
 *   on every change to the index ([AddressIndex.isIndexInstalled]). It is the
 *   one source the state follows, the per-query guard included: collected in
 *   the model's scope, it reaches the model while the screen sits stopped
 *   behind the storage screen, as a device test confirmed.
 * @property lookUpAddresses runs one search and suspends until it answers.
 */
class AddressSearchViewModel(
    private val indexInstalled: Flow<Boolean>,
    private val lookUpAddresses: suspend (query: String) -> Outcome<List<AddressResult>>,
) : ViewModel() {

    private val mutableState = MutableStateFlow(AddressSearchUiState())

    /** The screen's current state. */
    val state: StateFlow<AddressSearchUiState> = mutableState.asStateFlow()

    /**
     * The searches asked for, one after another, all run by the one pipeline in
     * [init]: a keystroke and a re-run go the same way, so a later request
     * always cancels an earlier one and no answer lands over a newer query.
     */
    private val requested = MutableStateFlow(SearchRequest(query = "", attempt = 0))

    init {
        // The index's availability is observed rather than read once, so an
        // index that arrives while the screen is behind the storage screen
        // reaches it, and the query it finds waiting is run then.
        viewModelScope.launch {
            indexInstalled.collect { installed ->
                mutableState.update { it.copy(isIndexInstalled = installed) }
                if (installed) reRunPendingQuery()
            }
        }
        viewModelScope.launch {
            // `debounce` is still marked as preview by kotlinx.coroutines
            // although it has been stable in practice for years; the 150 ms
            // debounce is a requirement of SPEC §4.3, not a comfort choice.
            @OptIn(FlowPreview::class)
            requested.debounce(TYPING_PAUSE_MILLIS).collectLatest { search(it.query) }
        }
    }

    /**
     * Runs again a query the index left without a verdict, once the index is
     * there.
     *
     * Two kinds of query are left so. One the absence of the index cancelled:
     * the [search] guard aborted it, and the screen showed "install the index"
     * rather than a list. When the index then arrives, that empty list would
     * read as "no match found" for a search that was never run — a false
     * absence. And one whose read failed: the index replaced, the error it
     * reported may no longer hold. Re-running either turns it into the real
     * answer, or a real absence if the street genuinely is not there.
     *
     * A query already owed ([AddressSearchUiState.isSearching]) or already
     * answered ([AddressSearchUiState.queryAnswered], even with an empty list)
     * is left alone, so a no-match query cannot flicker and rescan.
     *
     * The query is not searched here but asked of the typing pipeline again,
     * under a new [SearchRequest.attempt]. Searched here, it would run outside
     * `collectLatest`: a letter typed meanwhile would not cancel it, and its
     * late answer would land over the newer query — stale rows, or a false
     * "no match found" for a search still owed. And run from the caller's
     * scope, a screen that went away mid-scan would leave the state searching
     * for good, with nothing left to finish it. The search is owed from this
     * instant, as for a keystroke ([onQueryChanged]).
     */
    private fun reRunPendingQuery() {
        var owed: String? = null
        mutableState.update { state ->
            if (state.isSearching || state.queryAnswered || state.query.isBlank()) {
                owed = null
                state
            } else {
                owed = state.query
                state.copy(isSearching = true, error = null)
            }
        }
        val query = owed ?: return
        requested.update { SearchRequest(query, it.attempt + 1) }
    }

    /**
     * Takes a new query into account.
     *
     * The search is owed from this instant, not from the one where it manages
     * to start, and that is why [AddressSearchUiState.isSearching] is raised
     * here rather than in [search]. Between the two lie the debounce and, far
     * longer, the wait for the previous scan: `collectLatest` cancels it, but a
     * scan already inside SQLite only gives the coroutine back when it returns.
     * On Strasbourg's hundred and sixty-two thousand streets that took some
     * three seconds, during which the state still held the empty result of an
     * earlier query while showing the new one — and the screen concluded "no
     * address found" about a query it had not yet run.
     *
     * The results of the previous query are kept meanwhile: a list that empties
     * itself on every keystroke flickers, and stale rows on screen are a
     * smaller lie than an announced absence.
     */
    fun onQueryChanged(query: String) {
        if (mutableState.value.query == query) return
        mutableState.update {
            it.copy(
                query = query,
                error = null,
                isSearching = query.isNotBlank(),
                queryAnswered = false,
            )
        }
        requested.update { it.copy(query = query) }
    }

    private suspend fun search(query: String) {
        if (query.isBlank()) {
            mutableState.update {
                it.copy(results = emptyList(), isSearching = false, error = null)
            }
            return
        }
        if (!mutableState.value.isIndexInstalled) {
            mutableState.update { it.copy(isSearching = false) }
            return
        }

        mutableState.update { it.copy(isSearching = true) }
        // Typed letter by letter: a word begun stands for the word meant, and
        // the list it produces is a proposal the user still chooses from.
        when (val outcome = lookUpAddresses(query)) {
            is Outcome.Success -> mutableState.update {
                it.copy(
                    results = outcome.value,
                    isSearching = false,
                    error = null,
                    queryAnswered = true,
                )
            }

            // A failure is no verdict on the query: it stays owed, and is run
            // again if the index is replaced (see [reRunPendingQuery]).
            is Outcome.Failure -> mutableState.update {
                it.copy(
                    results = emptyList(),
                    isSearching = false,
                    error = outcome.error,
                    queryAnswered = false,
                )
            }
        }
    }

    /**
     * Builds the model with its dependencies, without an injection framework.
     *
     * @property index the offline index queried.
     * @property origin the reference point for proximity ranking — the map's
     *   centre at the moment the screen opens. No location permission is
     *   requested for that (SPEC §10).
     */
    class Factory(private val index: AddressIndex, private val origin: Coordinates?) :
        ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(AddressSearchViewModel::class.java)) {
                "unexpected model: ${modelClass.name}"
            }
            return AddressSearchViewModel(
                indexInstalled = index.isIndexInstalled,
                lookUpAddresses = { index.search(it, origin, WordMatching.Prefixes) },
            ) as T
        }
    }

    /**
     * One search asked of the pipeline.
     *
     * @property query the query to search.
     * @property attempt bumped to ask for the same query again: the pipeline
     *   is a [StateFlow], which would let an equal request go by unheard.
     */
    private data class SearchRequest(val query: String, val attempt: Int)

    private companion object {
        /**
         * The pause in typing before searching, in milliseconds.
         *
         * A hundred and fifty, as SPEC §4.3 asks: short enough for the list to
         * follow the typing, long enough that continuous typing triggers only
         * one search.
         */
        const val TYPING_PAUSE_MILLIS = 150L
    }
}
