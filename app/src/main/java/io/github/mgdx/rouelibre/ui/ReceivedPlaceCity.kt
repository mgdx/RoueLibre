package io.github.mgdx.rouelibre.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import io.github.mgdx.rouelibre.AppContainer
import io.github.mgdx.rouelibre.R
import io.github.mgdx.rouelibre.core.config.CityEntry
import io.github.mgdx.rouelibre.core.config.PlaceCoverage
import io.github.mgdx.rouelibre.core.config.coverageOf
import io.github.mgdx.rouelibre.core.config.inService
import io.github.mgdx.rouelibre.core.config.keepsTheInstall
import io.github.mgdx.rouelibre.core.intent.PlaceRequest
import io.github.mgdx.rouelibre.data.OpeningScreen
import io.github.mgdx.rouelibre.data.landingScreen
import io.github.mgdx.rouelibre.ui.journey.JourneyEndpoint
import io.github.mgdx.rouelibre.ui.map.MapFragment
import io.github.mgdx.rouelibre.ui.storage.StorageFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Takes a place received from another application up in the city that serves
 * it (SPEC §7.8).
 *
 * The city in service may not be the one the place lies in: another city
 * already installed is put into service on the spot, one still to install is
 * offered, and the link is then handled as one inside the city. The choice of
 * the city is `coverageOf`'s, and what follows from it [stepFor]'s, both pure;
 * this carries them out on the activity's screens and questions.
 *
 * @param activity the activity whose screens and questions these are.
 * @param container the application's container.
 * @param resolve turns a request into a named point, saying what was missing
 *   when it cannot.
 * @param openFor opens the screen that suits a named point: a journey, the
 *   search screen, or the map for a place outside.
 * @param show shows another screen over the one in front.
 * @param startOver drops every screen opened and puts a new first one.
 * @param openingFragment the first screen for an opening screen chosen.
 * @param sayOutside says the place lies outside the area covered.
 */
internal class ReceivedPlaceCity(
    private val activity: AppCompatActivity,
    private val container: () -> AppContainer,
    private val resolve: suspend (PlaceRequest) -> JourneyEndpoint?,
    private val openFor: suspend (JourneyEndpoint) -> Unit,
    private val show: (Fragment) -> Unit,
    private val startOver: (Fragment) -> Unit,
    private val openingFragment: (OpeningScreen) -> Fragment,
    private val sayOutside: () -> Unit,
) {

    /**
     * Takes up a place received.
     *
     * A point is first matched against the catalogue. A place in words is
     * looked up in the index of the city in service, which is the only one on
     * hand to read it.
     */
    suspend fun receive(request: PlaceRequest) {
        if (request is PlaceRequest.Point && !bringInTheCityOf(request)) return
        val destination = resolve(request) ?: return
        openFor(destination)
    }

    /**
     * Puts away the offer still on screen, before another link is taken up.
     *
     * Put away, not refused: a refusal says the place lies outside, and that
     * place is no longer the one in question.
     */
    fun withdrawOffer() {
        ConfirmationDialogFragment.withdraw(activity.supportFragmentManager, PLACE_CITY_ANSWER)
    }

    /**
     * The storage screen installing a city for a received place, among the
     * screens the activity holds, `null` when there is none.
     *
     * Only among the fragments added: one replaced and kept in the back stack
     * is not listed by the fragment manager, which offers no way to reach it.
     * Nothing leads from the storage screen to another screen over it, so the
     * case does not arise today; a screen opened over it would hide it here.
     */
    fun storageAwaitingAPlace(): StorageFragment? = activity.supportFragmentManager.fragments
        .filterIsInstance<StorageFragment>()
        .firstOrNull { it.awaitsAPlace }

    /**
     * Takes up a link that arrives while [storage] installs a city for an
     * earlier one (SPEC §7.8).
     *
     * **A point in the city being installed takes the earlier place's turn**:
     * the download goes on and the screen stays, now awaiting this point. It
     * is what the user is about to have, and going back to the city left
     * only to be offered the same city again would throw a download away.
     *
     * **Anything else drops the install**: the city left comes back first, so
     * that the link is matched against the city the user had, and every screen
     * goes with the one installing.
     */
    suspend fun receiveDuringInstall(request: PlaceRequest, storage: StorageFragment) {
        val container = container()
        val installing = container.preferences.activeCityId()
            ?.let { container.cityCatalogueSource.catalogue().entry(it) }
        val point = request as? PlaceRequest.Point
        if (point != null && keepsTheInstall(point.coordinates, installing)) {
            storage.awaitInstead(point)
            return
        }
        giveUpTheInstall(storage.cityLeft)
        receive(request)
    }

    /**
     * Collects the answer to the city offered, and the place itself once that
     * city's data is in.
     *
     * Registered as the activity is built, and not where the question is put:
     * after a rotation the question is already back up, and its answer would
     * arrive with nobody listening for it.
     *
     * **Leaving the question is refusing it**: Back, or a touch beside it,
     * says the place lies outside, as the button does. Saying nothing there
     * left a map showing a place with no word of why nothing else happened.
     *
     * The place waits in the storage screen's arguments rather than here: the
     * screen, and the place with it, outlasts the process. Leaving that screen
     * before the end gives the place up, as leaving any screen does.
     */
    fun listenForAnswers() {
        val manager = activity.supportFragmentManager
        ConfirmationDialogFragment.onAnswer(
            manager,
            activity,
            PLACE_CITY_ANSWER,
        ) { confirmed, payload ->
            val cityId = payload.getString(CITY_ID) ?: return@onAnswer
            val point = payload.readReceivedPoint() ?: return@onAnswer
            if (confirmed) {
                activity.lifecycleScope.launch {
                    val left = container().preferences.activeCityId()
                    container().switchToCity(cityId)
                    show(StorageFragment.checkingForUpdates(awaitedPlace = point, cityLeft = left))
                }
            } else {
                sayOutside()
            }
        }
        manager.setFragmentResultListener(
            StorageFragment.AWAITED_PLACE_INSTALLED,
            activity,
        ) { _, result ->
            val point = result.readReceivedPoint() ?: return@setFragmentResultListener
            activity.lifecycleScope.launch { receive(point) }
        }
        manager.setFragmentResultListener(
            StorageFragment.AWAITED_PLACE_ABANDONED,
            activity,
        ) { _, result ->
            val point = result.readReceivedPoint() ?: return@setFragmentResultListener
            val left = result.getString(StorageFragment.CITY_LEFT)
            activity.lifecycleScope.launch { goBackFrom(point, left) }
        }
    }

    /**
     * Goes back to the city left for a place whose city was not installed to
     * the end, and shows the place as outside it (SPEC §7.8).
     *
     * Leaving the download before the end is a refusal arrived at later: the
     * city installed in part goes, the one the user had comes back, and the
     * place is laid on its map with the sentence saying it lies outside, as a
     * refusal leaves it. Every screen is built again, the map underneath
     * having been drawn for the city given up — and built on the framing the
     * main map was left on, which is where the user had left it (§7.8): a map
     * rebuilt from nothing opened on their position, at the street's zoom.
     */
    private suspend fun goBackFrom(point: PlaceRequest.Point, left: String?) {
        giveUpTheInstall(left)
        val destination = resolve(point) ?: return
        openFor(destination)
    }

    /**
     * Puts into service the city that covers a received point, when it is not
     * the one already in service.
     *
     * Fully installed, it is switched to without a question: the link asked
     * for that place, and the city that answers it is on the device. Every
     * screen opened is dropped and the first one built again for that city, as
     * the end of a download does: the map loads its city's style once and
     * keeps it, and a screen left underneath — the what's-new screen on a cold
     * start — would leave two maps over one another.
     *
     * @return true if the point is now to be handled by the city in service;
     *   false if a city has been offered instead.
     */
    private suspend fun bringInTheCityOf(point: PlaceRequest.Point): Boolean {
        val container = container()
        val inService = container.activeCityState().inService()
        val catalogue = container.cityCatalogueSource.catalogue()
        // The inventories are read off the disk, one per city over the place.
        val coverage = withContext(Dispatchers.IO) {
            catalogue.coverageOf(point.coordinates, inService) {
                container.datasetStore.installedKindsOf(it)
            }
        }
        return when (val step = stepFor(coverage)) {
            PlaceStep.Proceed -> true

            is PlaceStep.SwitchThenProceed -> {
                container.switchToCity(step.cityId)
                startOver(landingFragment())
                true
            }

            is PlaceStep.Offer -> {
                offerTheCityOf(point, step.city)
                false
            }
        }
    }

    /**
     * Shows a received point on the map, and offers to install the city that
     * serves it.
     *
     * The point is laid down first, exactly as a place beyond every city is.
     * The refusal is not written down, unlike the one §15.1 keeps: that offer
     * interrupts, where this one answers a link somebody followed on purpose.
     *
     * An offer already on screen is not put a second time over itself.
     */
    private suspend fun offerTheCityOf(point: PlaceRequest.Point, city: CityEntry) {
        val manager = activity.supportFragmentManager
        if (ConfirmationDialogFragment.isAsking(manager, PLACE_CITY_ANSWER)) return
        val destination = resolve(point) ?: return
        show(MapFragment.showing(destination))
        ConfirmationDialogFragment.ask(
            manager = manager,
            requestKey = PLACE_CITY_ANSWER,
            title = R.string.incoming_city_title,
            message = activity.getString(
                R.string.incoming_city_body,
                activity.cityLabel(city.displayName, city.mainCity),
            ),
            confirm = R.string.city_here_install,
            payload = Bundle().apply {
                putString(CITY_ID, city.id)
                point.writeTo(this)
            },
            leavingRefuses = true,
        )
    }

    /**
     * The screen the application lands on for the city now in service, as
     * the user chose it (SPEC §7.6) and as its installed data allows.
     */
    private suspend fun landingFragment(onLastMainFraming: Boolean = false): Fragment {
        val screen = landingScreen(
            container().preferences.openingScreen.first(),
            hasBaseMap = container().hasBaseMap(),
        )
        return if (screen == OpeningScreen.Map && onLastMainFraming) {
            MapFragment.onLastMainFraming()
        } else {
            openingFragment(screen)
        }
    }

    /**
     * Puts the city [left] back in service in place of the one being
     * installed, and builds every screen again for it.
     *
     * The city given up loses its directory if nothing reached it: serving
     * it created its folders, and a Back before the first byte left them
     * empty behind it. The main map opens where it was last left, read when it
     * is drawn rather than now.
     */
    private suspend fun giveUpTheInstall(left: String?) {
        val container = container()
        val givenUp = container.preferences.activeCityId()
        container.switchToCity(left)
        if (givenUp != null && givenUp != left) container.datasetStore.deleteIfEmpty(givenUp)
        startOver(landingFragment(onLastMainFraming = true))
    }

    companion object {
        /**
         * The key the city offered for a received place is answered under; the
         * question carries the city's identifier and the point.
         */
        const val PLACE_CITY_ANSWER: String = "activity-place-city"

        private const val CITY_ID = "city-id"
    }
}

/** What follows, for a received point, from the city that covers it. */
internal sealed interface PlaceStep {
    /** The city in service handles the point, inside its area or outside. */
    data object Proceed : PlaceStep

    /** Another city, fully installed, is put into service first. */
    data class SwitchThenProceed(val cityId: String) : PlaceStep

    /** Another city is offered for download, the point shown meanwhile. */
    data class Offer(val city: CityEntry) : PlaceStep
}

/**
 * Settles what follows from the city covering a received point.
 *
 * A place no city covers, and a place received before any city was chosen,
 * are handled as they always were: shown outside in the first case, routed in
 * the second (§7.9 being where a city is chosen). Pure, so that it can be
 * tested on the JVM (SPEC §14).
 */
internal fun stepFor(coverage: PlaceCoverage): PlaceStep = when (coverage) {
    PlaceCoverage.ServedHere, PlaceCoverage.NothingChosen, PlaceCoverage.NoCity -> PlaceStep.Proceed
    is PlaceCoverage.InstalledCity -> PlaceStep.SwitchThenProceed(coverage.city.id)
    is PlaceCoverage.CityToInstall -> PlaceStep.Offer(coverage.city)
}
