package io.github.mgdx.rouelibre.ui.storage

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import io.github.mgdx.rouelibre.R
import io.github.mgdx.rouelibre.RoueLibreApplication
import io.github.mgdx.rouelibre.core.config.ActiveCity
import io.github.mgdx.rouelibre.core.data.DatasetKind
import io.github.mgdx.rouelibre.core.intent.PlaceRequest
import io.github.mgdx.rouelibre.data.datasets.DownloadProgress
import io.github.mgdx.rouelibre.databinding.FragmentStorageBinding
import io.github.mgdx.rouelibre.ui.ConfirmationDialogFragment
import io.github.mgdx.rouelibre.ui.cityLabel
import io.github.mgdx.rouelibre.ui.flaggedSubtitle
import io.github.mgdx.rouelibre.ui.map.MapFragment
import io.github.mgdx.rouelibre.ui.noLongerServedLabel
import io.github.mgdx.rouelibre.ui.readReceivedPoint
import io.github.mgdx.rouelibre.ui.writeTo
import kotlinx.coroutines.launch

/**
 * The storage screen (SPEC §4.4).
 *
 * Lists the three offline datasets with their size and their date, and allows
 * installing or deleting them. The user must always know what the application
 * occupies and be able to reclaim it.
 *
 * Importing goes through the system's document chooser, which requires no
 * storage permission and leaves the user in charge of the file they designate.
 */
class StorageFragment : Fragment() {

    private var binding: FragmentStorageBinding? = null

    /**
     * The application's container, through this fragment's activity.
     *
     * Never read from a lambda given to a model's factory: the model outlives
     * this fragment, and the lambda would call `requireActivity()` on it once
     * detached. Read it into a local first.
     */
    private val container
        get() = (requireActivity().application as RoueLibreApplication).container

    private val viewModel: StorageViewModel by viewModels {
        // Read once into a local: the lambdas below live on with the model
        // after a rotation, and through the property they would capture this
        // fragment and call requireActivity() on it once detached.
        val container = container
        StorageViewModel.Factory(
            store = container.datasetStore,
            downloader = container.datasetDownloader,
            transfer = container.datasetTransfer,
            manifestUrl = { container.dataManifestUrl() },
            supportedFormatVersion = { container.activeCity()?.dataRelease?.formatVersion },
            servedNetwork = { container.activeCity()?.network?.id },
            connectionCost = container.connectionCost,
            unmeteredOnly = container.preferences.downloadOnUnmeteredOnly,
            // From the arguments, which outlive the process: a screen opened
            // to check checks again when it comes back after the process died
            // (see `OpeningCheck`).
            openedToCheck = arguments?.getBoolean(ARGUMENT_CHECK_ON_OPEN) == true,
        )
    }

    /**
     * Whether the welcome sequence opened this screen (SPEC §7.9).
     *
     * Read from the arguments, which the system keeps across a rotation and the
     * death of the process: a sequence interrupted there is still the same
     * sequence when the screen comes back.
     */
    private val openedFromWelcome: Boolean
        get() = arguments?.getBoolean(ARGUMENT_FROM_WELCOME) == true

    /**
     * The place another application sent, waiting for this city's data to be
     * routed to (SPEC §7.8), `null` when the screen was opened for nothing of
     * the kind. Read from the arguments for the same reason as
     * [openedFromWelcome].
     */
    private val awaitedPlace: PlaceRequest.Point?
        get() = arguments?.getBundle(ARGUMENT_AWAITED_PLACE)?.readReceivedPoint()

    /**
     * The city in service before the one this screen installs was put in its
     * place for [awaitedPlace], `null` when there was none. Read from the
     * arguments for the same reason as [openedFromWelcome]: it is what leaving
     * the screen early goes back to, after a rotation or the death of the
     * process as much as before.
     */
    val cityLeft: String?
        get() = arguments?.getString(ARGUMENT_CITY_LEFT)

    /** Whether the screen was opened for a received place (SPEC §7.8). */
    val awaitsAPlace: Boolean
        get() = awaitedPlace != null

    /** The map has been asked for: a second state arriving must not ask again. */
    private var leftForTheMap = false

    /** The place has been given up: a second press must not give it up again. */
    private var gaveUp = false

    /**
     * Awaits [place] instead of the place the screen was opened for: a new
     * link into the city being installed, which keeps its download (SPEC §7.8).
     *
     * Written into the arguments, so that it outlasts the process as the first
     * one did.
     */
    fun awaitInstead(place: PlaceRequest.Point) {
        if (awaitedPlace == null) return
        requireArguments().putBundle(ARGUMENT_AWAITED_PLACE, Bundle().apply { place.writeTo(this) })
    }

    /** The set awaiting a file, between the press and the chooser's return. */
    private var awaitingImportFor: DatasetKind? = null

    private val pickDocument = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val kind = awaitingImportFor
        awaitingImportFor = null
        if (uri != null && kind != null) {
            viewModel.import(kind, uri)
        }
    }

    private val adapter = DatasetAdapter(
        onImport = ::requestImport,
        onDelete = ::confirmDelete,
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val created = FragmentStorageBinding.inflate(inflater, container, false)
        binding = created
        return created.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val views = checkNotNull(binding)

        listenForLeavingEarly()
        views.toolbar.setNavigationOnClickListener {
            if (backGivesUpTheCity(awaitsAPlace, leftForTheMap)) {
                giveUp()
                return@setNavigationOnClickListener
            }
            parentFragmentManager.popBackStack()
        }
        showServedCity(views)
        views.datasets.layoutManager = LinearLayoutManager(requireContext())
        views.datasets.adapter = adapter
        views.datasets.addItemDecoration(
            DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL),
        )

        views.checkUpdates.setOnClickListener { onUpdateButtonClicked() }

        listenForAnswers()
        // Opened to check — from the welcome screen, the city choice, a
        // received place — this one checks straight away: the user has just
        // pressed a download button, and asking them to confirm it again here
        // would be one more door. A city with nothing installed is checked on
        // opening whatever the way in. The model decides both, once per
        // opening, on the store's own reading (see `OpeningCheck`).
        observeState()
        observeMessages()
    }

    /**
     * Collects the answers to the two questions this screen asks.
     *
     * Registered as the screen is built, and not where each question is put:
     * a question the phone turned over on is already back up by then, and its
     * answer would arrive with nobody listening for it.
     */
    private fun listenForAnswers() {
        ConfirmationDialogFragment.onAnswer(
            childFragmentManager,
            viewLifecycleOwner,
            DELETION_ANSWER,
        ) { confirmed, payload ->
            val kind = payload.getString(DATASET_KIND) ?: return@onAnswer
            if (confirmed) viewModel.delete(DatasetKind.valueOf(kind))
        }
        ConfirmationDialogFragment.onAnswer(
            childFragmentManager,
            viewLifecycleOwner,
            METERING_ANSWER,
        ) { confirmed, _ ->
            if (confirmed) viewModel.downloadAnyway()
        }
    }

    /**
     * The same button checks, then downloads.
     *
     * Two separate buttons would force the user to understand the difference
     * before acting. Here the first press asks what is published, and the
     * second — whose label then announces the size — fetches it.
     */
    private fun onUpdateButtonClicked() {
        val state = viewModel.state.value
        if (state.manifest != null && state.outdated.isNotEmpty()) {
            // The old warning belongs to the setting being off: with it on, the
            // model refuses the transfer and offers it anyway, and two words
            // about the same connection would only muddle the screen.
            if (!state.unmeteredOnly) warnIfNotOnWifi()
            viewModel.downloadPending()
        } else {
            viewModel.checkForUpdates()
        }
    }

    /**
     * Warns if we are not on Wi-Fi (SPEC §4.4).
     *
     * A warning, not an obstacle: somebody on a generous data plan does not
     * have to ask their application for permission. Shown only when the setting
     * of §7.6 is off, which is exactly the case it was written for — with the
     * setting on, a billed connection is answered by a question rather than by
     * a remark in passing.
     */
    private fun warnIfNotOnWifi() {
        val manager = requireContext().getSystemService(ConnectivityManager::class.java) ?: return
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
        val onWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (onWifi) return
        showMessage(getString(R.string.storage_wifi_warning))
    }

    /**
     * Says what has just happened, at the foot of the screen.
     *
     * Its messages carry a dataset's name in front of them — "Routing data:
     * …" — and run past the two lines Material gives a snackbar: the house
     * snackbar style lets them, see `Widget.RoueLibre.Snackbar.TextView`.
     */
    private fun showMessage(message: CharSequence) {
        val views = binding ?: return
        // At the foot of the screen, unanchored: the download button it once
        // stood above has moved to the top (issue #13), and anchored there the
        // message would have covered the header it comments on.
        Snackbar.make(views.root, message, Snackbar.LENGTH_LONG).show()
    }

    override fun onDestroyView() {
        binding?.datasets?.adapter = null
        binding = null
        super.onDestroyView()
    }

    /**
     * Intercepts Back on a screen opened for a received place, so that it
     * gives the place up — see [giveUp] — rather than popping the screen.
     */
    private fun listenForLeavingEarly() {
        if (!awaitsAPlace) return
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (backGivesUpTheCity(awaitsAPlace, leftForTheMap)) {
                        giveUp()
                    } else {
                        isEnabled = false
                        requireActivity().onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )
    }

    /**
     * Hands the awaited place back as given up, when Back is pressed before
     * its city is complete (SPEC §7.8): the city this screen installs was put
     * into service for that place alone, and left half installed it would
     * greet the user with a map saying its tiles are missing.
     *
     * **The screen is not popped here**: whoever takes the place back puts the
     * city left back first and then drops every screen at once. Popped first,
     * the map underneath came back to the front under the city given up — its
     * framing lost to a map with no tiles, its buttons those of the other
     * network, its stations being fetched from it — until the city left came
     * back a second or two later.
     */
    private fun giveUp() {
        val place = awaitedPlace ?: return
        if (gaveUp) return
        gaveUp = true
        parentFragmentManager.setFragmentResult(
            AWAITED_PLACE_ABANDONED,
            Bundle().apply {
                place.writeTo(this)
                putString(CITY_LEFT, cityLeft)
            },
        )
    }

    /**
     * Asks for confirmation before erasing an installed set (SPEC §4.4).
     *
     * The same question the city screen asks before erasing a whole city, for
     * the same reason: up to a hundred megabytes that only the network can put
     * back, behind a button that sits one press away in a list one scrolls. The
     * size is named in the question — what is at stake here is the download it
     * would take to undo, and that is what the figure says.
     */
    private fun confirmDelete(kind: DatasetKind) {
        val installed = viewModel.state.value.datasets
            .firstOrNull { it.kind == kind }
            ?.installed
            ?: return
        ConfirmationDialogFragment.ask(
            manager = childFragmentManager,
            requestKey = DELETION_ANSWER,
            title = R.string.dataset_delete_title,
            message = getString(
                R.string.dataset_delete_body,
                getString(kind.nameResource()),
                formatBytes(requireContext(), installed.sizeBytes),
            ),
            confirm = R.string.dataset_delete,
            payload = Bundle().apply { putString(DATASET_KIND, kind.name) },
        )
    }

    /**
     * Says why nothing is coming down, and offers to download anyway
     * (SPEC §4.4).
     *
     * **Never a dead end**: somebody in a hotel with no Wi-Fi must be able to
     * install their city. The question is headed by the situation — a download
     * on a mobile network — rather than by what the application is doing about
     * it, names what the transfer weighs, which is what is at stake where the
     * megabyte may be billed, and tells what to do about it rather than stating
     * a fact. Answering yes covers this transfer only: the setting is not
     * touched, and the next download asks again.
     */
    private fun offerToDownloadAnyway(held: StorageMessage.HeldBackByMetering) {
        ConfirmationDialogFragment.ask(
            manager = childFragmentManager,
            requestKey = METERING_ANSWER,
            title = if (held.wasUnderWay) {
                R.string.download_stopped_title
            } else {
                R.string.download_held_back_title
            },
            message = getString(
                if (held.wasUnderWay) {
                    R.string.download_stopped_body
                } else {
                    R.string.download_held_back_body
                },
                formatBytes(requireContext(), held.pendingBytes),
            ),
            confirm = R.string.download_anyway,
        )
    }

    /**
     * Opens the document chooser.
     *
     * The MIME type stays generic: neither MBTiles, nor rd5, nor SQLite has a
     * recognised one, and filtering on the extension would hide legitimate
     * files instead of helping. Validation happens on import.
     */
    private fun requestImport(kind: DatasetKind) {
        awaitingImportFor = kind
        pickDocument.launch(arrayOf("*/*"))
    }

    companion object {
        private const val ARGUMENT_CHECK_ON_OPEN = "check-on-open"
        private const val ARGUMENT_FROM_WELCOME = "from-welcome"
        private const val ARGUMENT_AWAITED_PLACE = "awaited-place"

        /**
         * The key the place this screen was waiting for is handed back under,
         * once the data that serves it is installed — see [checkingForUpdates].
         * The point travels in the result, written by `PlaceRequest.Point.writeTo`.
         */
        const val AWAITED_PLACE_INSTALLED: String = "awaited-place-installed"

        /**
         * The key the awaited place is handed back under when the screen is
         * left before its city is complete. The point travels in the result as
         * under [AWAITED_PLACE_INSTALLED], and the city to go back to under
         * [CITY_LEFT].
         */
        const val AWAITED_PLACE_ABANDONED: String = "awaited-place-abandoned"

        /** The city in service before this screen's, in the abandon result. */
        const val CITY_LEFT: String = "city-left"

        private const val ARGUMENT_CITY_LEFT = "city-left"

        /** The keys the two questions of this screen answer under. */
        private const val DELETION_ANSWER = "dataset-deletion"
        private const val METERING_ANSWER = "download-anyway"

        /** Which set a deletion was asked about, across a rebuild. */
        private const val DATASET_KIND = "dataset-kind"

        /**
         * Opens the screen and checks the manifest immediately (SPEC §7.8,
         * §7.9, §15.1), once per opening: a rotation does not check again, a
         * screen brought back after the death of the process does (see
         * `OpeningCheck`). Opened any other way, the check stays a press —
         * unless the city has nothing installed, in which case opening the
         * screen checks on its own.
         *
         * @param fromWelcome the welcome sequence is opening it: once every set
         *   is installed, the screen hands over to the map on its own (see
         *   [handsOverToTheMap]).
         * @param awaitedPlace a place another application sent, which lies in
         *   this city (SPEC §7.8): once every set is installed, the screen hands
         *   over to the map as at the end of the welcome sequence, and hands the
         *   place back under [AWAITED_PLACE_INSTALLED] to be taken up again.
         *   Left before then, it hands it back under [AWAITED_PLACE_ABANDONED].
         * @param cityLeft the city in service before this one was put in its
         *   place for [awaitedPlace], which leaving early goes back to.
         */
        fun checkingForUpdates(
            fromWelcome: Boolean = false,
            awaitedPlace: PlaceRequest.Point? = null,
            cityLeft: String? = null,
        ): StorageFragment = StorageFragment().apply {
            arguments = Bundle().apply {
                putBoolean(ARGUMENT_CHECK_ON_OPEN, true)
                putBoolean(ARGUMENT_FROM_WELCOME, fromWelcome)
                awaitedPlace?.let { place ->
                    putBundle(ARGUMENT_AWAITED_PLACE, Bundle().apply { place.writeTo(this) })
                }
                putString(ARGUMENT_CITY_LEFT, cityLeft)
            }
        }
    }

    private fun observeState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    val views = binding ?: return@collect
                    adapter.submitList(state.datasets)
                    views.importing.isVisible = state.isImporting || state.isChecking
                    showDownload(state)
                    views.checkUpdates.setText(
                        if (state.manifest != null && state.outdated.isNotEmpty()) {
                            R.string.storage_download_pending
                        } else {
                            R.string.storage_check_updates
                        },
                    )
                    if (state.manifest != null && state.outdated.isNotEmpty()) {
                        views.checkUpdates.text = getString(
                            R.string.storage_download_pending,
                            formatBytes(requireContext(), state.pendingBytes),
                        )
                    }
                    // For the whole of a transfer, and not only from its first
                    // byte: a second press would find the job already running
                    // and do nothing at all, which is what a dead button looks
                    // like.
                    views.checkUpdates.isEnabled = !state.isChecking && !state.isDownloading
                    views.storageTotal.text = state.totalBytes
                        ?.let {
                            getString(
                                R.string.storage_total,
                                formatBytes(requireContext(), it),
                            )
                        }
                        ?: getString(R.string.storage_nothing_installed)
                    // A place waiting for this city ends on the map as the
                    // welcome sequence does: the download was made for it.
                    val endsASequence = openedFromWelcome || awaitedPlace != null
                    if (state.handsOverToTheMap(endsASequence)) openTheMap()
                }
            }
        }
    }

    /**
     * Ends on the map the sequence this screen was opened for: the welcome
     * sequence (SPEC §7.9), or a received place waiting for this city's data
     * (SPEC §7.8), which is then handed back to be taken up over the map.
     *
     * The screens of the sequence are dropped, as the welcome screen drops its
     * own on the way out: Back from the map leaves the application rather than
     * bringing the city list, or the map of the city given up, back again. A
     * new map rather than the one left underneath: the map loads its city's
     * style once and keeps it, and that one was put there for no city, or for
     * another one.
     *
     * Not while the state is saved: on the older versions of Android that save it
     * before stopping, the collection still runs for that instant and a
     * transaction would be refused. The state is replayed when the screen comes
     * back to the front, and the map is opened then.
     */
    private fun openTheMap() {
        val manager = parentFragmentManager
        if (leftForTheMap || manager.isStateSaved) return
        leftForTheMap = true
        manager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        manager.beginTransaction()
            .setReorderingAllowed(true)
            .replace(R.id.content, MapFragment())
            .commit()
        // Handed back after the map, so that the place's own screen lands
        // over it rather than under it.
        awaitedPlace?.let { place ->
            manager.setFragmentResult(
                AWAITED_PLACE_INSTALLED,
                Bundle().apply { place.writeTo(this) },
            )
        }
    }

    /**
     * Names the city whose data this screen manages.
     *
     * The sets are stored per city: without this subtitle, "42.5 MB occupied"
     * would suggest that is all the application occupies, when other cities may
     * occupy as much beside it (SPEC §11.9).
     */
    private fun showServedCity(views: FragmentStorageBinding) {
        viewLifecycleOwner.lifecycleScope.launch {
            val context = requireContext()
            val city = container.activeCityState()
            // A network withdrawn publishes nothing more to check for: the
            // button could only answer that no city is selected, which is
            // false. Its sets stay listed, and deletable, below.
            views.checkUpdates.isVisible = city !is ActiveCity.NoLongerServed
            views.toolbar.flaggedSubtitle = when (city) {
                is ActiveCity.Served -> city.configuration.network.let {
                    context.cityLabel(it.displayName, it.city, city.configuration.country)
                }
                // The sets listed below are that network's, still on the device
                // and still deletable from here: "No city selected" above them
                // contradicted the list it headed (SPEC §15.1).
                is ActiveCity.NoLongerServed -> context.noLongerServedLabel(city)
                ActiveCity.None -> getString(R.string.storage_no_city)
            }
        }
    }

    /**
     * Shows where the transfer stands, from the press onwards.
     *
     * **From the press, and not from the first byte.** A download asked for
     * with no network showed nothing at all until the request gave up: no line,
     * no bar, no button that had moved, for the ten seconds a connection takes
     * to fail. The screen now says a transfer has begun as soon as one has, and
     * an indeterminate bar carries the wait until the first byte turns it into
     * a real proportion.
     */
    private fun showDownload(state: StorageUiState) {
        val views = binding ?: return
        val progress = state.downloading
        val line = state.transferLine()

        // Settled before the bar is shown: Material refuses to switch a visible
        // indicator between its two modes.
        val indeterminate = progress == null || progress.totalBytes <= 0
        if (views.downloadProgress.isIndeterminate != indeterminate) {
            views.downloadProgress.isVisible = false
            views.downloadProgress.isIndeterminate = indeterminate
        }
        views.downloadState.isVisible = line != TransferLine.None
        views.downloadProgress.isVisible =
            line == TransferLine.Starting ||
            line == TransferLine.UnderWay

        when (line) {
            TransferLine.None -> Unit

            // A check lasts only a moment, but it goes over the network:
            // saying so avoids the impression that the press was lost.
            TransferLine.Checking -> views.downloadState.setText(R.string.storage_checking)

            TransferLine.Starting ->
                views.downloadState.setText(R.string.storage_download_starting)

            // The line stays for as long as the wait does: a bar that has gone
            // away leaves a screen that looks idle for no stated reason.
            TransferLine.WaitingForUnmetered -> views.downloadState.text = getString(
                R.string.download_waiting_for_unmetered,
                formatBytes(requireContext(), state.pendingBytes),
            )

            TransferLine.UnderWay -> progress?.let { showProgress(views, it) }
        }
    }

    /** Names the file coming down and how much of it has arrived. */
    private fun showProgress(views: FragmentStorageBinding, progress: DownloadProgress) {
        views.downloadState.text = getString(
            R.string.storage_downloading,
            progress.fileName,
            formatBytes(requireContext(), progress.downloadedBytes),
            formatBytes(requireContext(), progress.totalBytes),
        )
        if (progress.totalBytes > 0) {
            views.downloadProgress.setProgressCompat(
                ((progress.downloadedBytes * 100) / progress.totalBytes).toInt(),
                true,
            )
        }
    }

    private fun observeMessages() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.messages.collect { message ->
                    // A refusal asks a question — it is the one message here
                    // that expects an answer, and a bar that goes away by
                    // itself would take the way out with it.
                    if (message is StorageMessage.HeldBackByMetering) {
                        offerToDownloadAnyway(message)
                    } else {
                        showMessage(message.toText(requireContext()))
                    }
                }
            }
        }
    }
}
