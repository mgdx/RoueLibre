package io.github.mgdx.rouelibre.ui.storage

import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.mgdx.rouelibre.R
import io.github.mgdx.rouelibre.ui.MainActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The storage screen reads the manifest after the phone has turned over
 * (SPEC §4.4).
 *
 * Its model outlives the rotation, and with it everything its factory was
 * given. What it reads the manifest through — the address, the format, the
 * network served — once went through the first screen's activity, which a
 * rotation takes away: the check then threw from a screen no longer attached,
 * and the application closed. Here the screen is rebuilt before the check is
 * asked of it, so that every one of those reads lands after the rotation:
 * with no city they fail at once on the address, with one they fail when the
 * manifest arrives. Either way the process dies and the test with it.
 */
@RunWith(AndroidJUnit4::class)
class StorageRotationTest {

    @Test
    fun aCheckAskedAfterARotationDoesNotCloseTheApplication() {
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { activity ->
                activity.supportFragmentManager.beginTransaction()
                    .replace(R.id.content, StorageFragment())
                    .commitNow()
            }
            screen.recreate()
            screen.onActivity { activity ->
                val rebuilt = activity.supportFragmentManager.fragments
                    .filterIsInstance<StorageFragment>()
                    .singleOrNull()
                assertNotNull("the storage screen did not come back", rebuilt)
                checkNotNull(rebuilt).requireView().findViewById<View>(R.id.check_updates)
                    .performClick()
            }
            // The check runs to its end — an answer, or the network's refusal —
            // before the screen is looked at again.
            val deadline = SystemClock.uptimeMillis() + WAIT_MS
            var stillChecking = true
            while (stillChecking && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(POLL_MS)
                screen.onActivity { activity ->
                    stillChecking = activity.findViewById<View>(R.id.importing)?.isShown == true
                }
            }
            screen.onActivity { activity ->
                assertTrue(
                    "the storage screen is gone after the check",
                    activity.supportFragmentManager.fragments.any { it is StorageFragment },
                )
            }
        }
    }

    private companion object {
        const val WAIT_MS = 15_000L
        const val POLL_MS = 100L
    }
}
