package io.github.mgdx.rouelibre.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.mgdx.rouelibre.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A link is taken up when it is received, not when its task is reopened from
 * the recent applications (SPEC §7.8).
 *
 * The recent applications start the activity again with the link the task was
 * born of and [Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY]. The rule bears on
 * what every reader of the activity's `intent` sees: reopened from history, it
 * holds the launcher's intent and no link at all — not only the welcome of the
 * link, but the city proposal and anything else reading it, stay clear of the
 * old one. An unreadable link then makes the difference visible without any
 * city installed: received, it is answered by a sentence; brought back from
 * history, it must not be.
 */
@RunWith(AndroidJUnit4::class)
class ReopenedFromRecentsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val unreadable = context.getString(R.string.incoming_unreadable_link)

    @Test
    fun anUnreadableLinkJustReceivedIsAnswered() {
        ActivityScenario.launch<MainActivity>(unreadableLink()).use { screen ->
            assertTrue(
                "the sentence for an unreadable link was never shown",
                seenWithin(screen, WAIT_MS),
            )
        }
    }

    @Test
    fun theSameLinkReopenedFromTheRecentsIsNot() {
        // Not through ActivityScenario: it recognises the activity it started
        // by its intent, which this very activity replaces in onCreate, and
        // would never see it come up. The new MainActivity is found instead
        // by the lifecycle monitor, whatever intent it ends up holding.
        val fromHistory = unreadableLink().addFlags(
            Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK,
        )
        val before = onMain { mainActivities(*Stage.values()) }
        context.startActivity(fromHistory)
        val reopened = resumedWithin(before, WAIT_MS)
        assertNotNull("the activity reopened from the recents never came up", reopened)
        val activity = reopened!!
        try {
            // What every reader of `intent` sees, checked at once.
            val (action, data) = onMain { activity.intent.action to activity.intent.data }
            assertEquals(Intent.ACTION_MAIN, action)
            assertNull(data)
            // And what the user sees, as visible evidence.
            assertFalse(
                "an old link was answered again on reopening",
                seenWithin(WAIT_MS) { activity },
            )
        } finally {
            onMain { activity.finish() }
            destroyedWithin(activity, WAIT_MS)
        }
    }

    private fun unreadableLink(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:999,999"))
        .setClass(context, MainActivity::class.java)

    /** Whether the sentence shows up on [screen] within [timeoutMs]. */
    private fun seenWithin(screen: ActivityScenario<MainActivity>, timeoutMs: Long): Boolean {
        var current: MainActivity? = null
        return seenWithin(timeoutMs) {
            screen.onActivity { current = it }
            current!!
        }
    }

    /** Whether the sentence shows up on the activity [shown] gives within [timeoutMs]. */
    private fun seenWithin(timeoutMs: Long, shown: () -> Activity): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val activity = shown()
            if (onMain { activity.shows(unreadable) }) return true
            SystemClock.sleep(POLL_MS)
        }
        return false
    }

    /** The MainActivity resumed within [timeoutMs] that is none of [before]. */
    private fun resumedWithin(before: Collection<MainActivity>, timeoutMs: Long): MainActivity? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val fresh = onMain { mainActivities(Stage.RESUMED) }.firstOrNull { it !in before }
            if (fresh != null) return fresh
            SystemClock.sleep(POLL_MS)
        }
        return null
    }

    /** Waits, within [timeoutMs], for [activity] to be destroyed. */
    private fun destroyedWithin(activity: Activity, timeoutMs: Long) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain { activity in monitor().getActivitiesInStage(Stage.DESTROYED) }) return
            SystemClock.sleep(POLL_MS)
        }
    }

    /** The MainActivity instances in any of [stages]; to be called on the main thread. */
    private fun mainActivities(vararg stages: Stage): List<MainActivity> =
        stages.flatMap { monitor().getActivitiesInStage(it) }.filterIsInstance<MainActivity>()

    private fun monitor() = ActivityLifecycleMonitorRegistry.getInstance()

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun Activity.shows(text: String): Boolean = window.decorView.contains(text)

    private fun View.contains(text: String): Boolean = when {
        this is TextView && this.text?.toString() == text -> true
        this is ViewGroup -> (0 until childCount).any { getChildAt(it).contains(text) }
        else -> false
    }

    private companion object {
        /** Past the opening's six hundred milliseconds and a slow cold start. */
        const val WAIT_MS = 10_000L
        const val POLL_MS = 100L
    }
}
