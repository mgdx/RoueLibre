package io.github.mgdx.rouelibre

import android.content.Context
import android.net.ConnectivityManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import io.github.mgdx.rouelibre.core.config.ActiveCity
import io.github.mgdx.rouelibre.core.config.CityConfiguration
import io.github.mgdx.rouelibre.core.data.DatasetKind
import io.github.mgdx.rouelibre.core.gbfs.GbfsParser
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.journey.Router
import io.github.mgdx.rouelibre.core.routing.DrivingSide
import io.github.mgdx.rouelibre.core.routing.RouteResult
import io.github.mgdx.rouelibre.core.routing.TravelMode
import io.github.mgdx.rouelibre.core.station.FullStationAnswer
import io.github.mgdx.rouelibre.data.AppPreferences
import io.github.mgdx.rouelibre.data.CityFleet
import io.github.mgdx.rouelibre.data.CityInServiceGate
import io.github.mgdx.rouelibre.data.FleetRepository
import io.github.mgdx.rouelibre.data.StationRepository
import io.github.mgdx.rouelibre.data.addresses.AddressIndex
import io.github.mgdx.rouelibre.data.addresses.AddressNormalizers
import io.github.mgdx.rouelibre.data.cities.ActiveCityMemo
import io.github.mgdx.rouelibre.data.cities.CatalogueRefresh
import io.github.mgdx.rouelibre.data.cities.CityCatalogueSource
import io.github.mgdx.rouelibre.data.datasets.CityDeletion
import io.github.mgdx.rouelibre.data.datasets.DatasetDownloader
import io.github.mgdx.rouelibre.data.datasets.DatasetStore
import io.github.mgdx.rouelibre.data.datasets.DatasetTransfer
import io.github.mgdx.rouelibre.data.local.StationDatabase
import io.github.mgdx.rouelibre.data.location.AutomaticLocationRequest
import io.github.mgdx.rouelibre.data.location.DeviceLocation
import io.github.mgdx.rouelibre.data.network.ConnectionCost
import io.github.mgdx.rouelibre.data.network.GbfsRemoteSource
import io.github.mgdx.rouelibre.data.network.SystemConnectionCost
import io.github.mgdx.rouelibre.data.network.roueLibreHttpClient
import io.github.mgdx.rouelibre.data.routing.OfflineRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

private val Context.preferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
)

/**
 * Assembles the application's dependencies, by hand.
 *
 * No Hilt and no Koin (SPEC §3): the dependency tree fits on one screen, and an
 * explicit container reads without knowing any framework — which counts for a
 * project meant to be audited and taken over.
 *
 * Everything is built lazily: nothing is initialised until a screen needs it.
 */
class AppContainer(private val context: Context) {

    /** The catalogue of cities served and their configurations (SPEC §15). */
    val cityCatalogueSource: CityCatalogueSource by lazy {
        CityCatalogueSource(context, httpClient, userAgent(), Dispatchers.IO)
    }

    /**
     * The active city's configuration, or `null` if none is served.
     *
     * The application assumes no default conurbation: until the welcome screen
     * has proposed one and it has been accepted, there is neither a map to
     * frame nor a feed to query. A city chosen and no longer served answers
     * `null` too, there being no feed to query either; the screens that must
     * tell the two apart ask [activeCityState].
     */
    suspend fun activeCity(): CityConfiguration? =
        (activeCityState() as? ActiveCity.Served)?.configuration

    /**
     * Where the application stands with the city the settings name: none, one
     * it serves, or one it serves no more (SPEC §15.1).
     *
     * The result is held in memory, keyed by the identifier read from the
     * settings: changing city therefore invalidates the cache by itself,
     * without any screen having to remember to clear it. A new catalogue put in
     * force by [refreshCatalogue] invalidates it too, the verdict depending on
     * the catalogue as much as on the identifier (see [ActiveCityMemo]).
     */
    suspend fun activeCityState(): ActiveCity {
        // Put into service here rather than only by watching the setting: a
        // screen that asks for the city and then reads its files in the same
        // breath must not depend on the order two coroutines happen to run in.
        // A city no longer served stays in service for its files: they are
        // what the storage screen lists, and offers to delete.
        val identifier = cityInService.current()
        if (identifier == null) return ActiveCity.None
        return activeCityMemo.of(identifier) { cityCatalogueSource.activeCity(it) }
    }

    /**
     * Downloads the catalogue again, unless the host says it has not changed —
     * see [CityCatalogueSource.refresh].
     *
     * Goes through here rather than to the source directly so that a new
     * catalogue in force is never read against a verdict settled from the old
     * one: a network brought back or withdrawn by this very refresh must read
     * so on every screen, without restarting the application.
     */
    suspend fun refreshCatalogue(): CatalogueRefresh =
        activeCityMemo.after(cityCatalogueSource.refresh())

    /**
     * The city in service and its files, read and changed in one piece — see
     * [CityInServiceGate].
     */
    private val cityInService by lazy {
        CityInServiceGate(
            read = { preferences.activeCityId() },
            write = { preferences.setActiveCityId(it) },
            serve = { datasetStore.useCity(it) },
        )
    }

    /**
     * Changes the city served.
     *
     * The station cache is emptied in the same movement: one conurbation's
     * stations have no business on another's map, and offline nothing would
     * come to replace them. The datasets, for their part, stay where they are —
     * every city has its own directory, and coming back must not make anything
     * download again.
     *
     * @param id the network's identifier, or `null` to serve none.
     */
    suspend fun switchToCity(id: String?) {
        // The transfer stopped and waited for, and none started again before
        // the new city is in service: a set arriving in between would be
        // installed into the new city's directory.
        datasetTransfer.switchCity(
            isServed = { preferences.activeCityId() == id },
            serve = { serve(id) },
        )
    }

    /**
     * Deletes all of city [id]'s data, its partial downloads with it, and
     * takes it out of service if it was in — see [CityDeletion].
     *
     * Not cancellable by the screen that asks for it: it may wait for a
     * transfer to stop, and must not be cut halfway by a rotation.
     */
    suspend fun deleteCity(id: String) {
        withContext(NonCancellable) {
            CityDeletion(
                transfer = datasetTransfer,
                isInService = { preferences.activeCityId() == it },
                deleteData = { datasetStore.deleteCity(it) },
                stopServing = { serve(null) },
            ).delete(id)
            // What the rider answered about this network goes with its data.
            preferences.forgetBikesPastCapacity(id)
        }
        // What the screen does next — a message, its list — is the screen's,
        // and does not run if it has gone.
        currentCoroutineContext().ensureActive()
    }

    /** Puts city [id] into service; only ever with the transfer's lock held. */
    private suspend fun serve(id: String?) {
        cityInService.switchTo(id)
        activeCityMemo.forget()
        stationRepository.forget()
        // One conurbation's fleet says nothing about another's: leaving a mixed
        // city for a mechanical one must not carry the cog over.
        fleetRepository.forget()
    }

    /**
     * Whether the base map is on the device, city and tiles both (SPEC §4.4).
     *
     * Asked before the first screen is built, so that the application never
     * lands on a map it cannot draw — see `landingScreen`. It reads the tiles
     * file and not the city's whole configuration: the question is whether
     * there is something to draw, and parsing the configuration under the
     * opening screen would be a file read nobody is waiting for.
     *
     * Without a chosen city there is no base map, whatever sits in the
     * directories: the map screen says exactly that, and answers it with the
     * city chooser rather than with tiles.
     */
    suspend fun hasBaseMap(): Boolean {
        // The store serves one city at a time, and nothing else has necessarily
        // put this one into service yet: this read happens before any screen.
        cityInService.current() ?: return false
        return datasetStore.fileOf(DatasetKind.Tiles) != null
    }

    /**
     * The user's position, but only if it falls inside the city served.
     *
     * Used to order the station list by proximity when it appears (SPEC §7.6).
     *
     * **It asks the device for a fix**, and until 24 August 2026 it read only
     * what the system already held — on the grounds that ordering a list is
     * not worth waking a radio for. On a phone where nothing else has asked
     * for a position recently, that is nothing at all: the list came up in the
     * alphabet for somebody standing in the middle of the network, every time,
     * and the order the screen exists to give had to be asked for by hand. The
     * cost accepted in exchange is a list that may reorder itself a few
     * seconds after it is opened.
     *
     * **It never asks for the permission** — that belongs to a button
     * (SPEC §10) — and answers `null` where it is missing or where location is
     * switched off, so a screen prompts nothing by appearing.
     *
     * @return the position, or `null` if it could not be obtained, is not
     *   permitted, or falls outside the served conurbation — cases where the
     *   alphabet serves better than a distance to somewhere else.
     */
    suspend fun positionInsideActiveCity(): Coordinates? {
        if (!deviceLocation.isPermitted() || !deviceLocation.isAvailable()) return null
        return insideActiveCity(deviceLocation.current()?.coordinates)
    }

    /**
     * The same, but only from what the system already holds.
     *
     * Immediate and free: it is the answer the station list orders itself on
     * the instant it appears, before the fix asked for by
     * [positionInsideActiveCity] has had time to come back. Coming from the
     * map that is the very point the map was drawing, so the list is in order
     * before the eye has settled on it; on a phone where nothing has asked for
     * a position in a while it is `null`, and the fix is what serves.
     *
     * Nothing is woken and no permission is asked for.
     */
    suspend fun knownPositionInsideActiveCity(): Coordinates? =
        insideActiveCity(deviceLocation.lastKnown()?.coordinates)

    /**
     * Keeps [position] if the conurbation served covers it.
     *
     * A city whose configuration declares no usable box covers everything: a
     * box that says nothing must exclude nobody, which is the rule the map
     * applies to the same question.
     */
    private suspend fun insideActiveCity(position: Coordinates?): Coordinates? {
        if (position == null) return null
        // Read after the position and not before: without a city there is
        // nothing to measure against, but the read costs a file and the caller
        // has usually just spent seconds on a fix.
        val city = activeCity() ?: return null
        val area = city.boundingBox?.takeIf { it.isUsable } ?: return position
        return position.takeIf { it in area }
    }

    /**
     * Says whether the city [id] may still be proposed, and notes that it was.
     *
     * The application offers the network of the conurbation one happens to be
     * in (SPEC §15.1). Offering it again at every screen, once refused, would
     * turn an offer into insistence — and it did: the dialogue came back at
     * every launch and at every press of "locate me", which left that button
     * unusable to anyone who wanted to keep the city they had chosen.
     *
     * Two memories answer that, because they answer two different questions.
     * The one held here, in memory, says "this city has been offered on this
     * run" and stops a second offer a minute later. The one in the settings
     * says "this city has been declined" and survives a restart, because a
     * refusal that only lasted until the application was closed was no refusal
     * at all — see [rememberCityRefusal].
     *
     * A refusal is dropped as soon as the user is somewhere the declined
     * network does not serve: having left the area that prompted the offer,
     * they may want it if they come back. Nothing about the cities passed
     * through is written down beyond that single identifier (SPEC §2, C3).
     *
     * @param id the network serving where the user stands, or `null` where none
     *   does — which proposes nothing, and forgets any refusal.
     * @return true if this city may be proposed now.
     */
    suspend fun rememberCityProposal(id: String?): Boolean {
        val declined = preferences.declinedCityProposalId()
        if (declined != null && declined != id) {
            preferences.setDeclinedCityProposalId(null)
            proposedCityIds.remove(declined)
        }
        if (id == null || declined == id) return false
        return proposedCityIds.add(id)
    }

    /**
     * Notes that the user declined the city offered.
     *
     * Kept in the settings, so that three launches in a row do not put the same
     * question three times.
     */
    suspend fun rememberCityRefusal(id: String) {
        preferences.setDeclinedCityProposalId(id)
    }

    private val proposedCityIds = mutableSetOf<String>()

    /**
     * Whether the map may still ask for the location permission unprompted,
     * and the memory of the refusals (SPEC §10).
     *
     * The map asks for the permission when it opens (SPEC §7.1): the point
     * that follows the device is the screen's own subject, and reaching it
     * through a button first is a detour. Asking again — at every return to
     * the map, or at the next launch after a refusal — would turn that request
     * into insistence, which SPEC §10 forbids. Hence once per session, held in
     * memory like the city proposal above, and never again once a refusal has
     * been written down, which the settings hold so it survives a restart.
     */
    val automaticLocationRequest: AutomaticLocationRequest by lazy {
        AutomaticLocationRequest(
            isRefusalRemembered = { preferences.locationRequestDeclined() },
            rememberRefusal = { preferences.setLocationRequestDeclined() },
        )
    }

    /** The active city as last settled, see [activeCityState]. */
    private val activeCityMemo = ActiveCityMemo()

    private val httpClient: OkHttpClient by lazy { roueLibreHttpClient() }

    /** Settings and favourites, shared by the screens that read them. */
    val preferences: AppPreferences by lazy {
        AppPreferences(context.preferencesDataStore)
    }

    private val database: StationDatabase by lazy {
        Room.databaseBuilder(
            context,
            StationDatabase::class.java,
            StationDatabase.FILE_NAME,
        ).addMigrations(
            StationDatabase.MIGRATION_1_2,
            StationDatabase.MIGRATION_2_3,
            StationDatabase.MIGRATION_3_4,
            StationDatabase.MIGRATION_4_5,
        ).build()
    }

    /**
     * The offline datasets installed on the device.
     *
     * Created early and shared: the map, the routing and the address search
     * will all read from it the file they depend on.
     */
    val datasetStore: DatasetStore by lazy {
        DatasetStore(context, Dispatchers.IO)
    }

    /**
     * Route computation on the device.
     *
     * The computation is purely processor-bound: it runs on the dispatcher
     * meant for that, not on the IO one.
     */
    val router: OfflineRouter by lazy {
        OfflineRouter(
            context,
            datasetStore,
            Dispatchers.Default,
            // Asked at every computation rather than wired once: the city can
            // change under a long-lived router, and the side of the road is
            // the active city's country's business (SPEC §5).
            ridesOnTheLeft = {
                DrivingSide.ofCountry(activeCity()?.country) == DrivingSide.Left
            },
        )
    }

    /**
     * The street-name normalisation rules, shared with the script that builds
     * the index (SPEC §4.3), one set per language (§15.1).
     *
     * The files are copied into the APK at build time from
     * `config/address-normalization/`, the single source on both sides: a
     * divergence would make streets impossible to find. Which set applies is
     * the index's business, not this container's — it is the file that was
     * built with them.
     */
    val addressNormalizers: AddressNormalizers by lazy { AddressNormalizers(context) }

    /**
     * Downloading of the published datasets (SPEC §4.4).
     *
     * Never called of its own accord: only the storage screen triggers it, on
     * an explicit action.
     */
    val datasetDownloader: DatasetDownloader by lazy {
        DatasetDownloader(httpClient, userAgent(), Dispatchers.IO)
    }

    /** Where to drop what is being downloaded, before verification. */
    private val downloadWorkDirectory: File
        get() = File(context.cacheDir, "downloads")

    /**
     * The dataset transfer, held here so that it outlives the storage screen
     * that starts it (SPEC §4.4).
     *
     * Leaving that screen used to cancel the download it had just started, with
     * nothing said. Started by a press, it now carries on until it ends, and
     * only the storage screen starts one — nothing here does of its own accord.
     */
    val datasetTransfer: DatasetTransfer by lazy {
        DatasetTransfer(
            // No screen cancels this scope: it lasts as long as the process.
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            download = datasetDownloader::download,
            install = datasetStore::install,
            workDirectory = downloadWorkDirectory,
            connectionCost = connectionCost,
            unmeteredOnly = preferences.downloadOnUnmeteredOnly,
        )
    }

    /**
     * What the connection in use bills, which decides whether a dataset may
     * travel on it (SPEC §4.4).
     */
    val connectionCost: ConnectionCost by lazy {
        SystemConnectionCost(
            checkNotNull(context.getSystemService(ConnectivityManager::class.java)) {
                "no connectivity service on this device"
            },
        )
    }

    /**
     * The manifest's address, read from the active city's configuration
     * (SPEC §4.4). `null` if there is no city yet.
     */
    suspend fun dataManifestUrl(): String? = activeCity()?.dataRelease?.manifestUrl

    /**
     * The device's position, asked for at the moment of use only.
     *
     * Stateless: every call queries the system. Nothing is cached, so nothing
     * survives the session (SPEC §2, C3).
     */
    val deviceLocation: DeviceLocation by lazy { DeviceLocation(context) }

    /**
     * Offline address search.
     *
     * On the IO dispatcher: the first search opens the file and reads its
     * corpus, the following ones walk through it.
     */
    val addressIndex: AddressIndex by lazy {
        AddressIndex(datasetStore, addressNormalizers, Dispatchers.IO)
    }

    /**
     * The device's engine, as the journey algorithm sees it.
     *
     * This adapter exists so the algorithm stays in pure Kotlin: it knows only
     * an interface taking two points and a mode, never BRouter (SPEC §14).
     *
     * The planner itself is not built here: its settings — the fixed handling
     * times of §6 — depend on what the user chose, and therefore change between
     * two computations.
     */
    val journeyRouter: Router by lazy {
        object : Router {
            override suspend fun route(
                from: Coordinates,
                to: Coordinates,
                mode: TravelMode,
            ): RouteResult = router.route(from, to, mode)
        }
    }

    /** The single source of the stations and their availability. */
    val stationRepository: StationRepository by lazy {
        StationRepository(
            remote = GbfsRemoteSource(
                client = httpClient,
                parser = GbfsParser(),
                userAgent = userAgent(),
                // Read at each fetch and not captured here: the label must be
                // in the language in force when the feed is read.
                unnamedStationLabel = { context.getString(R.string.station_unnamed) },
                ioDispatcher = Dispatchers.IO,
            ),
            dao = database.stationDao(),
            refreshTimestamps = preferences,
            // Read on every call rather than captured: changing the city must
            // take effect without a restart (SPEC §4.1).
            discoveryUrlProvider = { activeCity()?.gbfs?.discoveryUrl },
            // The operators the city keeps, read with the URL and for the same
            // reason (SPEC §15).
            providerIdsProvider = { activeCity()?.gbfs?.providerIds.orEmpty() },
            recordFleet = { fleetRepository.record(it) },
            // The rider's answer for the city in service (SPEC §4.1, fourth
            // case), followed so that changing it reads the stations again.
            fullStationAnswer = combine(
                preferences.activeCityIdFlow,
                preferences.fullStationAnswers,
            ) { cityId, answers -> answers[cityId] ?: FullStationAnswer.Automatic },
        )
    }

    /**
     * What the city in service lends, as the bikes at its stations say it
     * (SPEC §4.1, §7).
     *
     * Seeded by the configuration so a first launch has an answer, then
     * refined by every refresh of the stations.
     */
    val fleetRepository: FleetRepository by lazy {
        FleetRepository(
            store = preferences,
            activeCityFleet = {
                activeCity()?.let { CityFleet(id = it.network.id, configured = it.fleet) }
            },
        )
    }

    /**
     * Identifies the application and its version to the data producers, with no
     * identifier specific to the user or the device (SPEC §4.4).
     */
    private fun userAgent(): String = "RoueLibre/${BuildConfig.VERSION_NAME} (+$REPOSITORY_URL)"

    private companion object {
        const val REPOSITORY_URL = "https://github.com/mgdx/RoueLibre"
    }
}
