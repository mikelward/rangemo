package app.rangemo

import android.app.Application
import android.app.Notification
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.ActiveCamapsMode
import app.rangemo.core.AlertKind
import app.rangemo.core.AlertMessages
import app.rangemo.core.Bound
import app.rangemo.core.CamapsMode
import app.rangemo.core.CamapsStatus
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.Reading
import app.rangemo.core.Trend
import app.rangemo.core.TrendAlert
import app.rangemo.core.TrendArrow
import app.rangemo.widget.WidgetActionActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StatusNotifierTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val notifier = StatusNotifier(app, clock = { 7 * MINUTE })
    private val state = GlucoseState(
        readings = listOf(Reading(0, 8.0), Reading(5 * MINUTE, 8.9)),
        trend = Trend(0.12, TrendArrow.UP),
        status = CamapsStatus(8.9, null, GlucoseUnit.MMOL, "On"),
    )

    @Test
    fun `status shows the value, and the trend arrow as its icon`() {
        app.allowNotifications()
        notifier.showStatus(state)
        val n = app.posted(1)!!
        assertEquals(R.drawable.ic_trend_up, n.smallIcon.resId)
        assertEquals("8.9 mmol/L", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Rising · +0.12/min · Auto mode on", n.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(5 * MINUTE, n.`when`)
        // Fresh for 15 minutes from the reading, not from the post.
        assertEquals(StatusNotifier.STALE_MILLIS - 2 * MINUTE, n.timeoutAfter)
        assertEquals(StatusNotifier.CHANNEL_GLUCOSE, n.channelId)
        assertNull(n.actions)
    }

    @Test
    fun `status shows active Boost or Ease-off end time and drops it once expired`() {
        app.allowNotifications()
        val endsAt = 7 * MINUTE + 84 * MINUTE
        val until = android.text.format.DateFormat.getTimeFormat(app).format(java.util.Date(endsAt))
        val active = ActiveCamapsMode(CamapsMode.BOOST, endsAt)
        notifier.showStatus(state.copy(activeMode = active))
        val n = app.posted(1)!!
        assertEquals(
            "Boost until $until · Rising · +0.12/min · Auto mode on",
            n.extras.getString(Notification.EXTRA_TEXT),
        )

        // Avoids duplicating if Auto mode text itself says "Boost".
        notifier.showStatus(state.copy(status = state.status!!.copy(autoMode = "Boost"), activeMode = active))
        assertEquals(
            "Boost until $until · Rising · +0.12/min",
            app.posted(1)!!.extras.getString(Notification.EXTRA_TEXT),
        )

        // Expired mode disappears from the notification.
        val expired = ActiveCamapsMode(CamapsMode.EASE_OFF, 7 * MINUTE)
        notifier.showStatus(state.copy(activeMode = expired))
        assertEquals(
            "Rising · +0.12/min · Auto mode on",
            app.posted(1)!!.extras.getString(Notification.EXTRA_TEXT),
        )
    }

    private val low = state.copy(
        readings = listOf(Reading(0, 4.4), Reading(MINUTE, 3.8), Reading(6 * MINUTE, 3.6)),
        trend = Trend(-0.07, TrendArrow.DOWN_SLIGHT),
    )

    @Test
    fun `out of range is a Live Update with a chip and range bar`() {
        app.allowNotifications()
        notifier.showStatus(low, promote = true)
        val n = app.posted(1)!!
        assertTrue(n.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
        assertEquals("3.6", n.shortCriticalText)
        assertEquals(StatusNotifier.scale(3.6), n.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals("Low: 3.6 mmol/L", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(
            "Falling slowly · −0.07/min · Auto mode on. Below 3.9 for 5 min",
            n.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(listOf("Treated low", "Ease-off"), n.actions.map { it.title })
        val easeOff = org.robolectric.Shadows.shadowOf(n.actions[1].actionIntent).savedIntent
        assertEquals("rangemo://widget/camaps/ease-off", easeOff.dataString)
        assertEquals(0, easeOff.getIntExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, 0))
    }

    @Test
    fun `mg per dL shows in the title, text and chip`() {
        app.allowNotifications()
        notifier.showStatus(low.copy(unit = GlucoseUnit.MGDL), promote = true)
        val n = app.posted(1)!!
        assertEquals("65", n.shortCriticalText)
        assertEquals("Low: 65 mg/dL", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(
            "Falling slowly · −1.3/min · Auto mode on. Below 70 for 5 min",
            n.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
    }

    @Test
    fun `alerts count as silenced below Default`() {
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        StatusNotifier(app)
        assertFalse(StatusNotifier.alertsSilenced(app))
        manager.deleteNotificationChannel(StatusNotifier.CHANNEL_ALERTS)
        assertFalse(StatusNotifier.alertsSilenced(app))
        manager.createNotificationChannel(
            android.app.NotificationChannel(StatusNotifier.CHANNEL_ALERTS, "Alerts", android.app.NotificationManager.IMPORTANCE_LOW),
        )
        assertTrue(StatusNotifier.alertsSilenced(app))
    }

    @Test
    fun `not promoted unless asked`() {
        app.allowNotifications()
        notifier.showStatus(low)
        assertFalse(app.posted(1)!!.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
    }

    @Test
    fun `high says so, and a just-started run has no duration`() {
        app.allowNotifications()
        notifier.showStatus(state.copy(readings = listOf(Reading(7 * MINUTE, 12.0)), trend = null), promote = true)
        val n = app.posted(1)!!
        assertEquals("High: 12.0 mmol/L", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Auto mode on. Above 10.0", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(listOf("Boost"), n.actions.map { it.title })
        val boost = org.robolectric.Shadows.shadowOf(n.actions[0].actionIntent).savedIntent
        assertEquals("rangemo://widget/camaps/boost", boost.dataString)
        assertEquals(0, boost.getIntExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, 0))
    }

    @Test
    fun `the bar's scale is clamped to 2 to 14`() {
        assertEquals(0, StatusNotifier.scale(1.0))
        assertEquals(19, StatusNotifier.scale(3.9))
        assertEquals(StatusNotifier.SCALE_MAX, StatusNotifier.scale(25.0))
    }

    @Test
    fun `Live Update chip omits units and never exceeds 7 characters`() {
        app.allowNotifications()
        val cases = listOf(
            Reading(6 * MINUTE, 3.6) to GlucoseUnit.MMOL to "3.6",
            Reading(6 * MINUTE, 12.0) to GlucoseUnit.MMOL to "12.0",
            Reading(6 * MINUTE, 2.2, Bound.BELOW) to GlucoseUnit.MMOL to "<2.2",
            Reading(6 * MINUTE, 22.2, Bound.ABOVE) to GlucoseUnit.MMOL to ">22.2",
            Reading(6 * MINUTE, 2.1, Bound.AT_MOST) to GlucoseUnit.MMOL to "≤2.1",
            Reading(6 * MINUTE, 22.3, Bound.AT_LEAST) to GlucoseUnit.MMOL to "≥22.3",
            Reading(6 * MINUTE, 35.0, Bound.ABOVE) to GlucoseUnit.MMOL to ">35.0",
            Reading(6 * MINUTE, 3.6) to GlucoseUnit.MGDL to "65",
            Reading(6 * MINUTE, 2.2, Bound.BELOW) to GlucoseUnit.MGDL to "<40",
            Reading(6 * MINUTE, 22.2, Bound.ABOVE) to GlucoseUnit.MGDL to ">400",
            Reading(6 * MINUTE, 35.0, Bound.ABOVE) to GlucoseUnit.MGDL to ">631",
            // Even an abnormally large reading is capped at 7 chars with an ellipsis so it can't be misread.
            Reading(6 * MINUTE, 100_000.0) to GlucoseUnit.MMOL to "100000…",
            Reading(6 * MINUTE, 10_000.0, Bound.ABOVE) to GlucoseUnit.MMOL to ">10000…",
            Reading(6 * MINUTE, 1_000_000.0) to GlucoseUnit.MGDL to "180182…",
        )
        for ((input, expected) in cases) {
            val (reading, unit) = input
            notifier.showStatus(state.copy(readings = listOf(reading), unit = unit), promote = true)
            val chip = app.posted(1)!!.shortCriticalText!!
            assertEquals(expected, chip)
            assertTrue("Chip '$chip' exceeds ${StatusNotifier.MAX_CHIP_LENGTH} chars", chip.length <= StatusNotifier.MAX_CHIP_LENGTH)
            assertFalse("Chip '$chip' must omit units", chip.contains(unit.label, ignoreCase = true))
        }
    }

    @Test
    fun `no trend yet shows the dash icon`() {
        app.allowNotifications()
        notifier.showStatus(state.copy(trend = null, status = null))
        val n = app.posted(1)!!
        assertEquals(R.drawable.ic_trend_unknown, n.smallIcon.resId)
        assertEquals("", n.extras.getString(Notification.EXTRA_TEXT))
    }

    @Test
    fun `an old reading clears the notification instead of showing it`() {
        app.allowNotifications()
        notifier.showStatus(state)
        StatusNotifier(app, clock = { 5 * MINUTE + StatusNotifier.STALE_MILLIS }).showStatus(state)
        assertNull(app.posted(1))
    }

    @Test
    fun `an alert for an old reading is not shown`() {
        app.allowNotifications()
        StatusNotifier(app, clock = { StatusNotifier.STALE_MILLIS }).showAlert(
            TrendAlert(AlertKind.RISING_FAST, TrendArrow.DOUBLE_UP, "Rising fast", ""), 0,
        )
        assertNull(app.posted(2))
    }

    @Test
    fun `a bound shows its sign`() {
        app.allowNotifications()
        notifier.showStatus(state.copy(readings = listOf(Reading(5 * MINUTE, 2.2, Bound.BELOW)), trend = null))
        assertEquals("Low: <2.2 mmol/L", app.posted(1)!!.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun `nothing to show without a reading`() {
        app.allowNotifications()
        notifier.showStatus(GlucoseState())
        assertNull(app.posted(1))
    }

    @Test
    fun `nothing is posted without permission`() {
        notifier.showStatus(state)
        assertNull(app.posted(1))
    }

    @Test
    fun `alert uses its arrow and the alerts channel`() {
        app.allowNotifications()
        notifier.showAlert(TrendAlert(AlertKind.LOW_SOON, TrendArrow.DOWN, "Low in about 8 min", "5.1"), 6 * MINUTE)
        val n = app.posted(2)!!
        assertEquals(StatusNotifier.STALE_MILLIS - MINUTE, n.timeoutAfter)
        assertEquals(R.drawable.ic_trend_down, n.smallIcon.resId)
        assertEquals("Low in about 8 min", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(StatusNotifier.CHANNEL_ALERTS, n.channelId)
        assertEquals(listOf("Treated low", "Ease-off"), n.actions.map { it.title })
        val easeOff = org.robolectric.Shadows.shadowOf(n.actions[1].actionIntent).savedIntent
        assertEquals("rangemo://widget/camaps/ease-off", easeOff.dataString)
        assertEquals(StatusNotifier.ID_ALERT, easeOff.getIntExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, 0))
    }

    @Test
    fun `rising alert posts too`() {
        app.allowNotifications()
        notifier.showAlert(TrendAlert(AlertKind.RISING_FAST, TrendArrow.DOUBLE_UP, "Rising fast", ""), 7 * MINUTE)
        val n = app.posted(2)!!
        assertEquals(R.drawable.ic_trend_double_up, n.smallIcon.resId)
        assertEquals(listOf("Boost"), n.actions.map { it.title })
        val boost = org.robolectric.Shadows.shadowOf(n.actions[0].actionIntent).savedIntent
        assertEquals("rangemo://widget/camaps/boost", boost.dataString)
        assertEquals(StatusNotifier.ID_ALERT, boost.getIntExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, 0))
    }

    @Test
    fun `high notifications offer Bolus instead of Boost when Boost is already active`() {
        app.allowNotifications()
        val endsAt = 7 * MINUTE + 90 * MINUTE
        val until = android.text.format.DateFormat.getTimeFormat(app).format(java.util.Date(endsAt))

        // High status notification with active Boost -> Bolus; with Ease-off or expired Boost -> Boost.
        val highState = state.copy(readings = listOf(Reading(7 * MINUTE, 12.0)), trend = null)
        notifier.showStatus(highState.copy(activeMode = ActiveCamapsMode(CamapsMode.BOOST, endsAt)), promote = true)
        val statusBoost = app.posted(1)!!
        assertEquals(listOf("Bolus"), statusBoost.actions.map { it.title })
        val statusBolus = org.robolectric.Shadows.shadowOf(statusBoost.actions[0].actionIntent).savedIntent
        assertEquals("rangemo://widget/camaps/meal", statusBolus.dataString)
        assertEquals(0, statusBolus.getIntExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, 0))

        notifier.showStatus(highState.copy(activeMode = ActiveCamapsMode(CamapsMode.EASE_OFF, endsAt)), promote = true)
        assertEquals(listOf("Boost"), app.posted(1)!!.actions.map { it.title })

        // High trend alert with active Boost -> Bolus cancelling ID_ALERT.
        notifier.showAlert(TrendAlert(AlertKind.RISING_FAST, TrendArrow.DOUBLE_UP, "Rising fast", ""), 7 * MINUTE, boostActive = true)
        val alert = app.posted(StatusNotifier.ID_ALERT)!!
        assertEquals(listOf("Bolus"), alert.actions.map { it.title })
        val alertBolus = org.robolectric.Shadows.shadowOf(alert.actions[0].actionIntent).savedIntent
        assertEquals("rangemo://widget/camaps/meal", alertBolus.dataString)
        assertEquals(StatusNotifier.ID_ALERT, alertBolus.getIntExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, 0))

        // Very high with active Boost -> mentions Boost end time and offers Bolus cancelling ID_VERY_HIGH.
        val reading = Reading(7 * MINUTE, 16.5)
        notifier.showVeryHigh(reading, Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL, boostEndsAt = endsAt)
        val vh = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals(
            "Steady · Boost is on until $until — still very high. Check your site and ketones.",
            vh.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(listOf("Bolus", "Changed", "Help"), vh.actions.map { it.title })
        val vhBolus = org.robolectric.Shadows.shadowOf(vh.actions[0].actionIntent).savedIntent
        assertEquals("rangemo://widget/camaps/meal", vhBolus.dataString)
        assertEquals(StatusNotifier.ID_VERY_HIGH, vhBolus.getIntExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, 0))
        val vhChanged = org.robolectric.Shadows.shadowOf(vh.actions[1].actionIntent).savedIntent
        assertEquals(HighAckReceiver.ACTION_VERY_HIGH_CHANGED, vhChanged.action)

        // Expired boostEndsAt reverts Very high back to Boost; step 2 escalates the check hint.
        notifier.showVeryHigh(reading, Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL, boostEndsAt = 7 * MINUTE, alertStep = 2)
        val vhStep2 = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals(
            "Steady · Check your tubing, insulin and ketones. Swipe to snooze 5 min.",
            vhStep2.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(listOf("Boost", "Changed", "Help"), vhStep2.actions.map { it.title })

        // Stuck high up to helpAfterMinutes with active Boost -> mentions Boost end time and offers Bolus, Treated, Snooze 60 min.
        notifier.showHigh(Reading(7 * MINUTE, 12.4), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL, 11.1, 60L, boostEndsAt = endsAt, helpOnly = false)
        val high = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals(
            "Steady · Above 11.1 for 1 h (Boost on until $until). Check your site.",
            high.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(listOf("Bolus", "Treated", "Snooze 60 min"), high.actions.map { it.title })
        val highBolus = org.robolectric.Shadows.shadowOf(high.actions[0].actionIntent).savedIntent
        assertEquals("rangemo://widget/camaps/meal", highBolus.dataString)
        assertEquals(StatusNotifier.ID_HIGH, highBolus.getIntExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, 0))
        val highChanged = org.robolectric.Shadows.shadowOf(high.actions[1].actionIntent).savedIntent
        assertEquals(HighAckReceiver.ACTION_HIGH_CHANGED, highChanged.action)
        val highWait = org.robolectric.Shadows.shadowOf(high.actions[2].actionIntent).savedIntent
        assertEquals(HighAckReceiver.ACTION_HIGH_WAIT, highWait.action)

        // Past the Help-only threshold (> 2 hours), all three Stuck high buttons switch to Help.
        notifier.showHigh(Reading(7 * MINUTE, 12.4), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL, 11.1, 125L, boostEndsAt = 7 * MINUTE, alertStep = 2, helpOnly = true)
        val highStep2 = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals(
            "Steady · Above 11.1 for 2 h 5 min. Check your tubing, insulin and ketones.",
            highStep2.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(listOf("Help", "Help", "Help"), highStep2.actions.map { it.title })
    }

    @Test fun `custom AlertMessages replace default prompts while keeping glucose context intact`() {
        app.allowNotifications()
        val custom = AlertMessages(
            firstHigh = "Check cannula",
            secondHigh = "Swap tubing and vial",
            veryHigh = "Check ketones right away!",
            low = "Eat 4 glucose tabs.",
            urgentLow = "Juice box now",
        )
        notifier.showHigh(
            Reading(7 * MINUTE, 12.4), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL,
            thresholdMmol = 10.0, highMinutes = 60L, alertStep = 1, alertMessages = custom,
        )
        assertEquals(
            "Steady · Above 10.0 for 1 h. Check cannula",
            app.posted(StatusNotifier.ID_HIGH)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        notifier.showHigh(
            Reading(7 * MINUTE, 12.4), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL,
            thresholdMmol = 10.0, highMinutes = 120L, alertStep = 2, alertMessages = custom,
        )
        assertEquals(
            "Steady · Above 10.0 for 2 h. Swap tubing and vial",
            app.posted(StatusNotifier.ID_HIGH)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        notifier.showVeryHigh(
            Reading(7 * MINUTE, 16.5), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL,
            alertStep = 1, alertMessages = custom,
        )
        assertEquals(
            "Steady · Check ketones right away! Swipe to snooze 5 min.",
            app.posted(StatusNotifier.ID_VERY_HIGH)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        notifier.showVeryHigh(
            Reading(7 * MINUTE, 16.5), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL,
            alertStep = 2, alertMessages = custom,
        )
        assertEquals(
            "Steady · Swap tubing and vial. Swipe to snooze 5 min.",
            app.posted(StatusNotifier.ID_VERY_HIGH)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        notifier.showLow(
            Reading(7 * MINUTE, 3.6), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL,
            alertMessages = custom,
        )
        assertEquals(
            "Steady · Below 3.9. Eat 4 glucose tabs.",
            app.posted(StatusNotifier.ID_LOW)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        notifier.showUrgentLow(
            Reading(7 * MINUTE, 2.7), GlucoseUnit.MMOL,
            alertMessages = custom,
        )
        assertEquals(
            "Juice box now. Repeats until you tap Treated or Ease-off, or swipe to snooze 5 min.",
            app.posted(StatusNotifier.ID_URGENT)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        notifier.showUrgentLow(
            Reading(7 * MINUTE, 3.5), GlucoseUnit.MMOL,
            minutesUntilUrgent = 8, alertMessages = custom,
        )
        assertEquals(
            "Heading below 3.0 in about 8 min. Juice box now",
            app.posted(StatusNotifier.ID_URGENT)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
    }
}
