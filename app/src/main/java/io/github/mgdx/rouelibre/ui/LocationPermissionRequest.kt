package io.github.mgdx.rouelibre.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar
import io.github.mgdx.rouelibre.R
import io.github.mgdx.rouelibre.core.message.MessageSubject
import io.github.mgdx.rouelibre.data.location.DeviceLocation

/**
 * The location permission request every screen makes the same way, telling a
 * refusal the user pronounced from one the system made alone (SPEC §10).
 *
 * The second kind is what a press meets after a "don't ask again": no dialog,
 * an immediate "no", and a button that looked broken. [onRefused] is told so
 * — see [refusalCallsForSettings] — and the screen then says that location is
 * not allowed and offers the application's settings page, the one place left
 * where it can still be granted.
 *
 * Must be built as a field of the fragment: it registers a permission request,
 * which Android only accepts before the fragment is started.
 *
 * @param fragment the screen asking.
 * @param onGranted at least one of the location permissions was granted.
 * @param onRefused none was; `callsForSettings` when the refusal answered a
 *   press without any dialog having been shown.
 */
internal class LocationPermissionRequest(
    private val fragment: Fragment,
    private val onGranted: () -> Unit,
    private val onRefused: (callsForSettings: Boolean) -> Unit,
) {

    /** Whether the request on its way answers a press. */
    private var pressed = false

    /** The rationale flag as it stood when the request went out. */
    private var rationaleBefore = false

    private val launcher = fragment.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted.values.any { it }) {
            onGranted()
        } else {
            onRefused(refusalCallsForSettings(pressed, rationaleBefore, showsRationale()))
        }
    }

    /**
     * Puts the request to the system.
     *
     * @param pressed whether a press asked for it; only then may a refusal
     *   point to the settings page.
     */
    fun launch(pressed: Boolean = true) {
        this.pressed = pressed
        rationaleBefore = showsRationale()
        launcher.launch(DeviceLocation.PERMISSIONS)
    }

    private fun showsRationale(): Boolean =
        DeviceLocation.PERMISSIONS.any(fragment::shouldShowRequestPermissionRationale)
}

/**
 * Says that location is not allowed, with a button to the application's
 * settings page — the answer to a press the system turned down without a
 * dialog (SPEC §10), on a screen whose banners are its own.
 *
 * @param root the view the banner is put up from.
 */
internal fun offerLocationSettings(root: View) {
    Snackbar.make(root, R.string.location_refused_for_good, Snackbar.LENGTH_LONG)
        .setAction(R.string.location_open_settings) { openApplicationSettings(root.context) }
        .show()
}

/**
 * The same, on a screen whose banner the activity holds and arbitrates: an
 * answer to a press, like the other answers given there.
 */
internal fun MainActivity.offerLocationSettings() {
    showMessage(
        getText(R.string.location_refused_for_good),
        MessageSubject.Answer,
        R.string.location_open_settings,
    ) { openApplicationSettings(this) }
}

/**
 * Opens the Android page of this application's details, where its permissions
 * are granted — the only way left after a "don't ask again" (SPEC §10).
 *
 * A system without that page leaves the press without effect rather than
 * crash: the sentence it came with has already said what is wrong.
 */
internal fun openApplicationSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // Nothing else to offer: see above.
    }
}
