package app.rangemo

import android.content.Context
import app.rangemo.core.DeliveryApp
import app.rangemo.core.DeliveryPrompt
import app.rangemo.core.ReservationApp
import app.rangemo.core.ReservationPrompt
import app.rangemo.core.RangemoLog

/**
 * Suggests a pre-bolus when a delivery app says the rider is nearby
 * (SPEC.md §4.12), or a reservation app says the table is ready (§4.19).
 * What the app's notification says is read, never stored or logged: only the
 * app, and whether it matched, are.
 */
object DeliveryPrompts {
    private const val PREFS = "delivery"

    /** The last delivery notification's words, for a bug report the user sends; memory only. */
    @Volatile var lastSeen: String? = null
        private set

    fun onNotification(
        context: Context,
        app: DeliveryApp,
        texts: List<String>,
        postTime: Long,
        now: Long,
        notifier: StatusNotifier,
    ) = prompt(context, app.name, app.label, texts, postTime, now, DeliveryPrompt.nearby(texts), "rider nearby") {
        notifier.showPreBolus("Food nearly here", "${app.label} says your rider is nearby. Bolus now?")
    }

    /** A reservation app says the table is ready or the booking is now (SPEC.md §4.19). */
    fun onReservation(
        context: Context,
        app: ReservationApp,
        texts: List<String>,
        postTime: Long,
        now: Long,
        notifier: StatusNotifier,
    ) = prompt(context, app.name, app.label, texts, postTime, now, ReservationPrompt.soon(texts), "table soon") {
        notifier.showPreBolus("Time to eat", "${app.label} says your table is ready or due. Bolus before you eat?")
    }

    /** Shared by delivery and reservation apps: fresh posts only, at most one per app an hour. */
    private fun prompt(
        context: Context,
        key: String,
        label: String,
        texts: List<String>,
        postTime: Long,
        now: Long,
        matched: Boolean,
        what: String,
        show: () -> Unit,
    ) {
        lastSeen = "$label: ${texts.joinToString(" | ")}"
        if (!DeliveryPrompt.fresh(postTime, now)) {
            RangemoLog.event("pre-bolus: %s post is %s ms old; not prompting", label, now - postTime)
            return
        }
        if (!matched) {
            RangemoLog.event("pre-bolus: %s update, not %s", label, what)
            return
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(key, 0L).takeIf { it > 0 }
        if (!DeliveryPrompt.due(last, now)) {
            RangemoLog.event("pre-bolus: %s %s; prompted %s ms ago", label, what, now - last!!)
            return
        }
        RangemoLog.event("pre-bolus: %s %s; suggesting a pre-bolus", label, what)
        prefs.edit().putLong(key, now).apply()
        RestaurantReminders.recordMealActivity(context, now)
        show()
    }
}
