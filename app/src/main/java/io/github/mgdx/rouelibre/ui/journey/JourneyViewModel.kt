package io.github.mgdx.rouelibre.ui.journey

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.mgdx.rouelibre.core.config.FleetDescription
import io.github.mgdx.rouelibre.core.geo.BoundingBox
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.journey.JourneyOption
import io.github.mgdx.rouelibre.core.journey.JourneyPlan
import io.github.mgdx.rouelibre.core.journey.JourneyPlanner
import io.github.mgdx.rouelibre.core.journey.JourneySettings
import io.github.mgdx.rouelibre.core.journey.Router
import io.github.mgdx.rouelibre.core.journey.WalkingPace
import io.github.mgdx.rouelibre.core.station.BikeKindFilter
import io.github.mgdx.rouelibre.core.station.StationWithAvailability
import io.github.mgdx.rouelibre.core.station.WantedBikeKind
import io.github.mgdx.rouelibre.data.OwnBikeKind
import io.github.mgdx.rouelibre.data.StationRepository
import io.github.mgdx.rouelibre.data.asRiddenBike
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The state of the journey result screen.
 *
 * @property plan what the algorithm composed, or `null` while it computes.
 * @property isComputing a computation is under way.
 * @property hasStations false when no station is known: the network has to be
 *   fetched first, which is not the same thing as an impossible journey.
 * @property rideKind the kind of bike the journey is being, or was, worked out
 *   for — see [rideKindAsked] — or `null` for any. Set as soon as a computation
 *   starts, so the wait can draw it. The kind the computation applies, not the
 *   one asked for: a network that cannot honour a kind drops it (see
 *   `bikeKindFilter`), and its journey must not be drawn as made on a bike it
 *   was never narrowed to (SPEC §7.4).
 */
data class JourneyUiState(
    val plan: JourneyPlan? = null,
    val isComputing: Boolean = true,
    val hasStations: Boolean = true,
    val rideKind: WantedBikeKind? = null,
) {
    /** The journey shown, or `null` when none could be composed. */
    val chosen: JourneyOption?
        get() = (plan as? JourneyPlan.Found)?.best
}

/**
 * Composes the requested journey and keeps it current (SPEC §6, §7.4).
 *
 * The computation happens off the main thread, inside the business module's
 * algorithm, and it is cancellable: leaving the screen while it runs interrupts
 * it along with the model.
 *
 * Three questions can be asked of it. A [streetBike] settles it outright: the
 * journey from a bike the user chose on the map, which no other question can be
 * asked of (SPEC §7.2.1). Failing one, [usesOwnBike] says which of the other
 * two — the walk → bike → walk journey through the network's stations, or the
 * single ride of somebody on their own bike (SPEC §7.3).
 *
 * Nothing is kept: neither the journey nor its points. SPEC §8 wants computed
 * routes to live in memory, for the session only.
 *
 * @property wantedBikeKind the kind of bike asked for on the search screen, or
 *   `null` for no kind at all. It is honoured only where the network really
 *   lends both kinds — see [bikeKindFilter].
 * @property fleet what the network in service lends, read at each computation:
 *   the kinds are the rider's vocabulary and the identifiers the producer's, and
 *   only this table joins them (SPEC §4.1).
 * @property walkingPace how fast the user walks (SPEC §7.6). Read at each
 *   computation rather than captured when the screen opened, so a pace changed
 *   in the settings applies to the next journey without a restart.
 * @property ownBikeKind what the rider says their own bike is (SPEC §7.6), read
 *   the same way and for the same reason. It reaches the ride of somebody on
 *   their own bike and nothing else: what the network lends says nothing about
 *   the bike in one's hallway, and the reverse holds just as firmly.
 * @property streetBike the bike outside the stations this journey sets off
 *   from, or `null` for every other journey (SPEC §7.2.1). It overrides
 *   [usesOwnBike] and [wantedBikeKind] rather than combining with them: the
 *   departure is settled and the ride is traced on that bike's own kind, so
 *   there is nothing left for either to decide — and the search screen hides
 *   both of them for that very reason (SPEC §7.3).
 * @property coveredArea the box the city's data was cut from, read at each
 *   computation like the rest. It is what lets a journey with an end outside
 *   that box be refused before anything is computed (SPEC §4, §7.8), and it is
 *   handed to the algorithm rather than examined here: the question belongs to
 *   the business core, where the map screen can ask it in the same words. A
 *   flow yielding `null` refuses nothing.
 */
class JourneyViewModel(
    private val router: Router,
    private val repository: StationRepository,
    origin: Coordinates,
    destination: Coordinates,
    private val usesOwnBike: Boolean = false,
    private val wantedBikeKind: WantedBikeKind? = null,
    private val fleet: Flow<FleetDescription?> = flowOf(null),
    private val walkingPace: Flow<WalkingPace> = flowOf(WalkingPace.Normal),
    private val ownBikeKind: Flow<OwnBikeKind> = flowOf(OwnBikeKind.Mechanical),
    private val coveredArea: Flow<BoundingBox?> = flowOf(null),
    private val streetBike: StreetBikeHandle? = null,
) : ViewModel() {

    /** The two ends, as the result screen may correct them without going back. */
    private var origin: Coordinates = origin
    private var destination: Coordinates = destination

    private val mutableState = MutableStateFlow(JourneyUiState())

    /** The computation under way, so a new request can replace it. */
    private var computation: Job? = null

    /** The screen's current state. */
    val state: StateFlow<JourneyUiState> = mutableState.asStateFlow()

    init {
        compute()
    }

    /**
     * Works the journey out again between two ends that have changed (SPEC §7.4).
     *
     * Correcting a point on the result screen is a new question, not a refresh:
     * the previous answer is dropped and the computation starts over. Two ends
     * identical to the current ones ask nothing, and cancel nothing.
     */
    fun planBetween(origin: Coordinates, destination: Coordinates) {
        if (origin == this.origin && destination == this.destination) return
        this.origin = origin
        this.destination = destination
        compute()
    }

    /**
     * Recomputes the journey (SPEC §7.4).
     *
     * Availability changes: the station chosen five minutes ago may have
     * emptied. The computation therefore starts again from the most recent
     * station state the repository holds, never from the one the previous
     * answer was built on.
     */
    fun compute() {
        // The previous computation, still running, would race this one for the
        // same state: were it to finish last, the older result would overwrite
        // the fresher one. Cancelling it is also the cancellability SPEC §6
        // asks of the algorithm.
        computation?.cancel()
        computation = viewModelScope.launch {
            mutableState.update { it.copy(isComputing = true) }
            // The filter is read once and used twice: what the algorithm was
            // narrowed by must be what the ride is timed on. A kind the network
            // cannot honour is dropped here (see below), and a journey open to
            // every station must not be worked out on a bike it was not
            // promised (SPEC §6). Read before anything is computed, so the bike
            // crossing the screen meanwhile is already the one being looked for
            // (SPEC §7.4).
            val filter = if (streetBike == null && !usesOwnBike) bikeKindFilter() else null
            mutableState.update {
                it.copy(rideKind = rideKindAsked(streetBike?.kind, filter?.wanted))
            }
            // On one's own bike the network is not consulted at all: no station
            // is chosen, so an empty station list is not a reason to give up on
            // the journey — a user who has never refreshed the feed still gets
            // their ride (SPEC §7.3). No kind is asked of the network either:
            // the bike is the rider's own, and what the network lends says
            // nothing about it. What the rider declared theirs to be does count,
            // and it is the one setting that reaches this ride: it decides the
            // profile it is traced with (SPEC §7.6). The walking pace is not
            // passed on, this journey being one leg and no step of it walked.
            // A journey asked from a bike chosen on the map answers before
            // either of the other two questions is put: the departure is that
            // bike, whatever the switch and the kind kept for the ordinary
            // journey happen to say — this one neither reads nor writes them
            // (SPEC §7.3). The stations are still needed, the journey ending at
            // one of them.
            val bike = streetBike
            if (bike != null) {
                val stations = stationsToPlanWith()
                if (stations.isEmpty()) {
                    mutableState.update {
                        it.copy(isComputing = false, hasStations = false, plan = null)
                    }
                    return@launch
                }
                // The walking pace reaches the walk that ends this journey and
                // the comparison with walking straight there, exactly as it
                // does on the ordinary path. The bike is not the rider's to
                // declare, so `ownBikeKind` says nothing here: the ride is
                // traced on the kind the network's table read (SPEC §6).
                val planner = JourneyPlanner(
                    router = router,
                    settings = JourneySettings(walkingPace = walkingPace.first()),
                    coveredArea = coveredArea.first(),
                )
                val fromTheBike = planner.planFromStreetBike(
                    bike = bike.toStreetBike(),
                    kind = bike.kind,
                    destination = destination,
                    stations = stations,
                )
                mutableState.update {
                    it.copy(plan = fromTheBike, isComputing = false, hasStations = true)
                }
                return@launch
            }
            if (usesOwnBike) {
                val settings = JourneySettings(riddenBike = ownBikeKind.first().asRiddenBike())
                val ride = JourneyPlanner(router, settings, coveredArea = coveredArea.first())
                    .planWithOwnBike(origin, destination)
                mutableState.update {
                    it.copy(plan = ride, isComputing = false, hasStations = true)
                }
                return@launch
            }
            val stations = stationsToPlanWith()
            if (stations.isEmpty()) {
                mutableState.update {
                    it.copy(isComputing = false, hasStations = false, plan = null)
                }
                return@launch
            }
            val planner = JourneyPlanner(
                router = router,
                settings = JourneySettings(
                    walkingPace = walkingPace.first(),
                    riddenBike = filter?.wanted.asRiddenBike(),
                ),
                wantedBike = filter,
                coveredArea = coveredArea.first(),
            )
            val plan = planner.plan(origin, destination, stations)
            mutableState.update {
                it.copy(plan = plan, isComputing = false, hasStations = true)
            }
        }
    }

    /**
     * The stations of the city in service, fetched first when none is known —
     * see [stationsOnceKnown].
     */
    private suspend fun stationsToPlanWith(): List<StationWithAvailability> = stationsOnceKnown(
        known = { repository.observeStations().first().stations },
        fetch = { repository.refresh() },
    )

    /**
     * The kind asked for, as the algorithm can use it, or `null` for no filter.
     *
     * Two things silence a kind, and both are read fresh at every computation
     * rather than captured when the screen opened.
     *
     * **A conurbation lending one kind only.** The choice is remembered across
     * cities, since it is a fact about the rider (SPEC §7.3), but a network with
     * one kind to lend cannot satisfy it and must not be filtered by it: the
     * journey would come back empty over a preference made somewhere else.
     * Nothing is erased, so coming back to a mixed city finds the choice again.
     *
     * **A table that says nothing.** Without the network's vehicle types no
     * identifier can be read as a kind, so no station could ever qualify.
     */
    private suspend fun bikeKindFilter(): BikeKindFilter? {
        val wanted = wantedBikeKind ?: return null
        val lent = fleet.first() ?: return null
        if (!lent.isMixed || lent.vehicleTypes.isEmpty()) return null
        return BikeKindFilter(wanted, lent.vehicleTypes)
    }

    /** Builds the model with its dependencies, without an injection framework. */
    class Factory(
        private val router: Router,
        private val repository: StationRepository,
        private val origin: Coordinates,
        private val destination: Coordinates,
        private val usesOwnBike: Boolean = false,
        private val wantedBikeKind: WantedBikeKind? = null,
        private val fleet: Flow<FleetDescription?> = flowOf(null),
        private val walkingPace: Flow<WalkingPace> = flowOf(WalkingPace.Normal),
        private val ownBikeKind: Flow<OwnBikeKind> = flowOf(OwnBikeKind.Mechanical),
        private val coveredArea: Flow<BoundingBox?> = flowOf(null),
        private val streetBike: StreetBikeHandle? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(JourneyViewModel::class.java)) {
                "unexpected model: ${modelClass.name}"
            }
            return JourneyViewModel(
                router,
                repository,
                origin,
                destination,
                usesOwnBike,
                wantedBikeKind,
                fleet,
                walkingPace,
                ownBikeKind,
                coveredArea,
                streetBike,
            ) as T
        }
    }
}

/**
 * The stations a journey is planned with, fetched first when none is known.
 *
 * **A journey asked right after a change of city found none**: changing city
 * empties the station cache (the old network's stations have no business on
 * the new one's journeys), and a link that put another city into service
 * opened its journey before anything had fetched the new network's — the
 * screen said no station was known, and said it until the journey was asked
 * again (SPEC §7.8). The cache emptied is the sign: it is then filled from the
 * network, once, and read again. The old city's stations cannot come back in
 * the meantime: the cache is emptied under the same lock the refreshes take,
 * and every refresh after it reads the new city's feed.
 *
 * **A cache already holding stations is used as it is**, with no request: the
 * ordinary opening of a journey waits for nothing, availability being kept
 * fresh by the screens that show it (SPEC §4.1).
 *
 * The wait is bounded by [STATIONS_FETCH_TIMEOUT_MILLIS], and offline it ends
 * as soon as the request fails: an empty answer then says, as before, that no
 * station is known and that the list wants refreshing.
 *
 * @param known the stations the cache holds now.
 * @param fetch asks the network for them; what it answers is read through
 *   [known] afterwards, a failure included.
 */
internal suspend fun <T> stationsOnceKnown(
    known: suspend () -> List<T>,
    fetch: suspend () -> Unit,
    timeoutMillis: Long = STATIONS_FETCH_TIMEOUT_MILLIS,
): List<T> {
    val cached = known()
    if (cached.isNotEmpty()) return cached
    withTimeoutOrNull(timeoutMillis) { fetch() }
    return known()
}

/**
 * How long a journey waits for the stations of a city whose cache is empty.
 *
 * Fifteen seconds: the largest networks served — Paris's 1,519 stations —
 * arrive in a few seconds on a mobile connection, and the screen shows that a
 * computation is under way for all of it. Past that, the connection is not
 * one a journey can wait on, and saying so beats a wait with no end.
 */
internal const val STATIONS_FETCH_TIMEOUT_MILLIS = 15_000L
