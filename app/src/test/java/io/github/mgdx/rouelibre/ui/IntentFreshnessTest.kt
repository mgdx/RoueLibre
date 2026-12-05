package io.github.mgdx.rouelibre.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A link is read when it arrives, not when its task is reopened (SPEC §7.8).
 *
 * The flags are the ones the system log showed on the Fairphone 3: an
 * application sending a `geo:` link starts this one with `0x10000000`, and the
 * recent applications start it again with `0x10100000`.
 */
class IntentFreshnessTest {

    @Test
    fun `a link sent by another application is read`() {
        assertTrue(isReceivedNow(NEW_TASK))
        // Started from within the sender's own task, without any flag.
        assertTrue(isReceivedNow(0))
    }

    @Test
    fun `the same link brought back from the recent applications is not`() {
        assertFalse(isReceivedNow(NEW_TASK or LAUNCHED_FROM_HISTORY))
        assertFalse(isReceivedNow(LAUNCHED_FROM_HISTORY))
    }

    @Test
    fun `a recreation cutting the opening short still replays the link it received`() {
        // Issue #16: the rebuilt activity is given back the intent its
        // predecessor received, with the same flags, and must still read it.
        val received = NEW_TASK
        val replayed = received
        assertTrue(isReceivedNow(replayed))
    }

    private companion object {
        /** `Intent.FLAG_ACTIVITY_NEW_TASK`. */
        const val NEW_TASK = 0x10000000

        /** `Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`. */
        const val LAUNCHED_FROM_HISTORY = 0x00100000
    }
}
