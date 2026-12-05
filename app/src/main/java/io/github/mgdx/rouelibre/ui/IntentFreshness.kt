package io.github.mgdx.rouelibre.ui

import android.content.Intent

/**
 * Whether an intent reaching the activity was sent just now, and so is to be
 * read for the place it carries (SPEC §7.8).
 *
 * **A link is taken up when it is received, and only then.** The task a link
 * opened keeps that link as its base intent, and touching the task in the
 * recent applications, once its activity is gone, starts the activity again
 * with that very intent and [Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY] added.
 * Read as new, it reopened the journey of a link handled long before, or said
 * again that an old link could not be read; and a link that had changed the
 * city would have put back a city the user has left since, or offered once more
 * to install one. Reopened from the recent applications, the application opens
 * as it does from its icon.
 *
 * The recreation that cuts the opening short (issue #16) is not affected: the
 * intent it replays is the one first received, flags and all, and is still read.
 *
 * Kept to the flags so that it can be exercised on the JVM (SPEC §14).
 *
 * @param flags the intent's flags, [Intent.getFlags].
 */
fun isReceivedNow(flags: Int): Boolean = flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
