package io.github.mgdx.rouelibre.ui

import android.content.ComponentName
import android.content.Context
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
 * as it does from its icon: MainActivity swaps such an intent for
 * [launcherIntent].
 *
 * The recreation that cuts the opening short (issue #16) replays the intent
 * first received, flags and all, so a link sent just now is still read. One
 * case is given up, knowingly: should the process die inside that window,
 * before the link was handled, and the task then be reopened from the recent
 * applications, the intent comes back marked as from history and the link is
 * lost — the user sends it again.
 *
 * Kept to the flags so that it can be exercised on the JVM (SPEC §14).
 *
 * @param flags the intent's flags, [Intent.getFlags].
 */
fun isReceivedNow(flags: Int): Boolean = flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

/**
 * The intent the launcher starts MainActivity with: what an activity reopened
 * from the recent applications is made to hold instead of an old link.
 */
internal fun Context.launcherIntent(): Intent =
    Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
