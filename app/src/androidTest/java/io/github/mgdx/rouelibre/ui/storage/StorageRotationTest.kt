package io.github.mgdx.rouelibre.ui.storage

import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.mgdx.rouelibre.R
import io.github.mgdx.rouelibre.ui.MainActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
 * asked of it: the address is the first thing the check reads, so it threw
 * at once, with a city in service or without. The process dies and the test
 * with it.
 */
@RunWith(AndroidJUnit4::class)
class StorageRotationTest {

    @Test
    fun aCheckAskedAfterARotationDoesNotCloseTheApplication() {
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            showStorageOnceSettled(screen)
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

    /**
     * Puts the storage screen up, and keeps it there until it stays.
     *
     * The activity lays its own first screen one frame after it starts, after
     * a read of the settings, and may lay a welcome over it a moment later:
     * either would replace a screen put up too early, and the test would
     * rotate the wrong one. So the activity's first screen is awaited, then
     * the storage screen is put in its place — again if something replaced
     * it — until it has held for [STEADY_MS].
     */
    private fun showStorageOnceSettled(screen: ActivityScenario<MainActivity>) {
        val deadline = SystemClock.uptimeMillis() + WAIT_MS
        var opened = false
        while (!opened && SystemClock.uptimeMillis() < deadline) {
            screen.onActivity { activity ->
                opened = activity.supportFragmentManager.findFragmentById(R.id.content) != null
            }
            if (!opened) SystemClock.sleep(POLL_MS)
        }
        assertTrue("the activity never put up its first screen", opened)
        var steadySince = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() < deadline) {
            var shown = false
            screen.onActivity { activity ->
                val manager = activity.supportFragmentManager
                shown = manager.findFragmentById(R.id.content) is StorageFragment
                if (!shown) {
                    manager.beginTransaction()
                        .replace(R.id.content, StorageFragment())
                        .commitNow()
                }
            }
            if (!shown) {
                steadySince = SystemClock.uptimeMillis()
            } else if (SystemClock.uptimeMillis() - steadySince >= STEADY_MS) {
                return
            }
            SystemClock.sleep(POLL_MS)
        }
        fail("the storage screen never stayed up")
    }

    private companion object {
        const val WAIT_MS = 15_000L
        const val STEADY_MS = 1_000L
        const val POLL_MS = 100L
    }
}
