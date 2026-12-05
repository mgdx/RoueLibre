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
import io.github.mgdx.rouelibre.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val fromHistory = unreadableLink().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        ActivityScenario.launch<MainActivity>(fromHistory).use { screen ->
            // What every reader of `intent` sees, checked at once.
            screen.onActivity {
                assertEquals(Intent.ACTION_MAIN, it.intent.action)
                assertNull(it.intent.data)
            }
            // And what the user sees, as visible evidence.
            assertFalse(
                "an old link was answered again on reopening",
                seenWithin(screen, WAIT_MS),
            )
        }
    }

    private fun unreadableLink(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:999,999"))
        .setClass(context, MainActivity::class.java)

    /** Whether the sentence shows up on [screen] within [timeoutMs]. */
    private fun seenWithin(screen: ActivityScenario<MainActivity>, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var seen = false
            screen.onActivity { activity -> seen = activity.shows(unreadable) }
            if (seen) return true
            SystemClock.sleep(POLL_MS)
        }
        return false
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
