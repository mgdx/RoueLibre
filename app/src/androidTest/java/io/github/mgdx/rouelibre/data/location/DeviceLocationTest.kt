// `Criteria` and `addTestProvider` only have a modern signature from API 30
// on; the application targets API 26, so it is the old one that has to be
// exercised.
@file:Suppress("DEPRECATION")

package io.github.mgdx.rouelibre.data.location

import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.ui.MainActivity
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration

/**
 * Exercises reading the position with a mock provider.
 *
 * A test provider, and not the real GPS: a test cannot depend on where the
 * device happens to be, nor wait for it to see the sky. The injected position
 * is in the centre of Lille, inside the data's bounding box.
 *
 * Mocking a position is a condition of the device rather than of the code, and
 * it takes three things — verified on a Fairphone 5 under Android 16 and a
 * Fairphone 3 under Android 15:
 *
 * ```
 * adb shell appops set io.github.mgdx.rouelibre.debug android:mock_location allow
 * adb shell pm grant io.github.mgdx.rouelibre.debug android.permission.ACCESS_FINE_LOCATION
 * adb shell pm grant io.github.mgdx.rouelibre.debug android.permission.ACCESS_COARSE_LOCATION
 * adb shell am instrument -r -w -e class io.github.mgdx.rouelibre.data.location.DeviceLocationTest \
 *     io.github.mgdx.rouelibre.debug.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * The last line matters as much as the first ones: `connectedAndroidTest`
 * reinstalls the application before every run, and installing resets the app
 * op. Run through Gradle, these tests will keep abstaining however carefully
 * the device was prepared. And `-r`, because without it an abstention prints
 * as a success.
 *
 * Without the app op, `addTestProvider` throws and the test abstains rather
 * than failing: it is the environment that is missing something, not the code.
 *
 * The application's screen is opened for the length of each test. The
 * location permission is granted "while using the app", and an instrumented
 * process with no activity is not using it: Android 15 then refuses it every
 * position — `getLastKnownLocation` answers null, no update arrives — although
 * the mock provider took them. On screen, the process is in the foreground the
 * permission asks for, as the application is whenever it reads the position.
 */
@RunWith(AndroidJUnit4::class)
class DeviceLocationTest {

    private lateinit var manager: LocationManager
    private lateinit var deviceLocation: DeviceLocation
    private var providerAdded = false
    private lateinit var screen: ActivityScenario<MainActivity>

    /** The Grand-Place in Lille. */
    private val lille = Location(LocationManager.GPS_PROVIDER).apply {
        latitude = 50.6371
        longitude = 3.0630
        accuracy = 12f
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    @Before
    fun installTestProvider() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        manager = context.getSystemService(LocationManager::class.java)
        deviceLocation = DeviceLocation(context)
        screen = ActivityScenario.launch(MainActivity::class.java)

        providerAdded = try {
            manager.addTestProvider(
                LocationManager.GPS_PROVIDER,
                false,
                false,
                false,
                false,
                true,
                true,
                true,
                Criteria.POWER_LOW,
                Criteria.ACCURACY_FINE,
            )
            manager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
            true
        } catch (_: SecurityException) {
            false
        }
        assumeTrue("mock location is not permitted on this device", providerAdded)

        // The system may accept the provider and still hand nothing back:
        // the location permission is then missing, or only granted to a
        // process in the foreground that this one is not.
        // The probe is aged: a fresh one would sit for ten seconds in the
        // cache `current` serves from, and the system keeps the newest last
        // position, so no older point published afterwards could replace it.
        manager.setTestProviderLocation(LocationManager.GPS_PROVIDER, aged(lille))
        assumeTrue(
            "grant the location permission and keep the screen unlocked",
            manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) != null,
        )
    }

    @After
    fun removeTestProvider() {
        if (::screen.isInitialized) screen.close()
        if (!providerAdded) return
        runCatching { manager.removeTestProvider(LocationManager.GPS_PROVIDER) }
    }

    @Test
    fun returns_the_mock_position() {
        manager.setTestProviderLocation(LocationManager.GPS_PROVIDER, lille)

        val position = deviceLocation.lastKnown()
        assertNotNull("mock position not read", position)

        assertEquals(lille.latitude, position!!.coordinates.latitude, TOLERANCE)
        assertEquals(lille.longitude, position.coordinates.longitude, TOLERANCE)
    }

    @Test
    fun waits_for_a_fix_rather_than_serve_a_position_already_known() = runBlocking {
        // "Locate me" asks where one IS. A position from a minute ago says
        // where one WAS, and serving it is what left the point standing still
        // while the user walked on: `current` must go and ask for a fix.
        manager.setTestProviderLocation(LocationManager.GPS_PROVIDER, aged(lille))
        val awaited = async { deviceLocation.current(Duration.ofSeconds(10)) }
        delay(FIX_DELAY_MILLIS)
        val moved = movedNorthBy(TRACK_STEP_METRES)
        manager.setTestProviderLocation(LocationManager.GPS_PROVIDER, moved)

        val position = awaited.await()
        assertNotNull("no fix obtained", position)
        assertEquals(
            "the position already known was served instead of a fresh fix",
            moved.latitude,
            position!!.coordinates.latitude,
            TOLERANCE,
        )
    }

    @Test
    fun the_followed_position_moves_with_the_device() = runBlocking {
        // The regression this whole file exists for: the point stayed put
        // while the device went on, every fix after the first being turned
        // down. Three points fifty metres apart, and all three must be seen.
        // Distances, not points: each point is stamped when it is published.
        // Built all at once, the three shared one timestamp, and a fix no
        // newer than the one shown is rightly turned down.
        val track = List(TRACK_POINTS) { step -> step * TRACK_STEP_METRES }
        val seen = mutableListOf<Coordinates>()
        val following = launch {
            deviceLocation.positions()
                .filterIsInstance<LocationReading.Fix>()
                .collect { seen += it.fix.coordinates }
        }

        track.forEach { metres ->
            manager.setTestProviderLocation(LocationManager.GPS_PROVIDER, movedNorthBy(metres))
            // Longer than the two seconds the subscription throttles at, so
            // that no fix is dropped for having come too soon after another.
            delay(FOLLOW_STEP_MILLIS)
        }
        following.cancel()

        val last = seen.lastOrNull()
        assertNotNull("no position followed at all", last)
        assertEquals(
            "the followed point stopped moving",
            movedNorthBy(track.last()).latitude,
            last!!.latitude,
            TOLERANCE,
        )
        assertEquals(
            "one fix per point of the track was expected",
            TRACK_POINTS,
            seen.distinct().size,
        )
    }

    @Test
    fun a_sharper_fix_on_the_spot_is_followed() = runBlocking {
        // Standing still while the accuracy improves: a distance threshold on
        // the subscription held these fixes back, and the 70 m circle of the
        // first one stayed on the map while the satellites had narrowed it
        // down to 6 m.
        val accuracies = listOf(70f, 30f, 6f)
        val seen = mutableListOf<Double?>()
        val following = launch {
            deviceLocation.positions()
                .filterIsInstance<LocationReading.Fix>()
                .collect { seen += it.fix.accuracyMetres }
        }

        accuracies.forEach { accuracy ->
            manager.setTestProviderLocation(
                LocationManager.GPS_PROVIDER,
                movedNorthBy(0.0).apply { this.accuracy = accuracy },
            )
            delay(FOLLOW_STEP_MILLIS)
        }
        following.cancel()

        assertEquals(
            "the circle did not shrink with the accuracy",
            accuracies.last().toDouble(),
            seen.lastOrNull() ?: Double.NaN,
            TOLERANCE,
        )
    }

    /** The same point, stamped as taken long enough ago to be worth nothing. */
    private fun aged(point: Location) = Location(point).apply {
        time = System.currentTimeMillis() - STALE_AGE_MILLIS
        elapsedRealtimeNanos =
            SystemClock.elapsedRealtimeNanos() - STALE_AGE_MILLIS * NANOSECONDS_PER_MILLISECOND
    }

    /** The Grand-Place, moved [metres] due north. */
    private fun movedNorthBy(metres: Double) = Location(LocationManager.GPS_PROVIDER).apply {
        latitude = lille.latitude + metres / METRES_PER_DEGREE_OF_LATITUDE
        longitude = lille.longitude
        accuracy = 12f
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    @Test
    fun returns_nothing_when_the_provider_is_off() {
        manager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false)

        // The device's other providers may well stay active: what is verified
        // here is that a provider switched off is not read.
        assertNull(
            "a provider switched off must return nothing",
            runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull(),
        )
    }

    private companion object {
        /** A hundred-thousandth of a degree: about a metre. */
        const val TOLERANCE = 1e-5

        /** The delay before publishing the fix, so the wait actually happens. */
        const val FIX_DELAY_MILLIS = 500L

        /** How many points of the followed track are published. */
        const val TRACK_POINTS = 3

        /** How far apart they are, in metres: a walk, not a jitter. */
        const val TRACK_STEP_METRES = 50.0

        /** And how far apart in time: past the two seconds of the throttle. */
        const val FOLLOW_STEP_MILLIS = 2_500L

        /** A degree of latitude, in metres. Constant, unlike a longitude's. */
        const val METRES_PER_DEGREE_OF_LATITUDE = 111_320.0

        /** How old a position has to be for the application to disown it. */
        const val STALE_AGE_MILLIS = 60_000L

        const val NANOSECONDS_PER_MILLISECOND = 1_000_000L
    }
}
