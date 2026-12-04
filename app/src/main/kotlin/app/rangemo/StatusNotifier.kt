package app.rangemo

import app.rangemo.core.RangemoLog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.annotation.RawRes
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.toBitmap
import app.rangemo.core.rate
import app.rangemo.core.reading
import app.rangemo.core.value
import app.rangemo.core.HIGH_MMOL
import app.rangemo.core.LOW_MMOL
import app.rangemo.core.RangeSide
import app.rangemo.core.Reading
import app.rangemo.core.Trend
import app.rangemo.core.URGENT_LOW_MMOL
import app.rangemo.core.belowThreshold
import app.rangemo.core.outOfRangeSince
import app.rangemo.core.side
import app.rangemo.core.TrendAlert
import app.rangemo.core.isLow
import app.rangemo.core.AlertKind
import app.rangemo.core.CamapsMode
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.TrendArrow
import app.rangemo.core.Treatment

/** Alert tiers that can be test-fired from Settings → Test alerts (SPEC.md §4.17). */
enum class TestAlert { URGENT_LOW, LOW, VERY_HIGH, HIGH }

/**
 * Rangemo's own notifications. The status bar icon is the trend arrow, so the
 * direction shows without pulling the shade down.
 */
class StatusNotifier(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        val alarmAudio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val notificationAudio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        // Replace earlier channels whose persisted sound URIs used compiled integer R.raw.* IDs
        // (which shift across app updates and fail MediaPlayer.prepare()) or older audio settings.
        LEGACY_CHANNELS.forEach(manager::deleteNotificationChannel)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_GLUCOSE, context.getString(R.string.channel_glucose), NotificationManager.IMPORTANCE_LOW)
                .apply { description = context.getString(R.string.channel_glucose_description); setShowBadge(false) },
        )
        manager.createNotificationChannel(
            // An alarm, so Do Not Disturb lets it through wherever it lets alarms through.
            NotificationChannel(CHANNEL_URGENT, context.getString(R.string.channel_urgent), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = context.getString(R.string.channel_urgent_description)
                    setSound(rawSoundUri(R.raw.alert_urgent_low), alarmAudio)
                    enableVibration(true)
                    setBypassDnd(true)
                },
        )
        manager.createNotificationChannel(
            // Separate alarm-stream channel for glucose below 3.9 mmol/L, distinct from Urgent low.
            NotificationChannel(CHANNEL_LOW, context.getString(R.string.channel_low), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = context.getString(R.string.channel_low_description)
                    setSound(rawSoundUri(R.raw.alert_low), alarmAudio)
                    enableVibration(true)
                    setBypassDnd(true)
                },
        )
        manager.createNotificationChannel(
            // Alarm-stream channel for very high glucose (ketone / site-failure risk): loops and bypasses DND.
            NotificationChannel(CHANNEL_VERY_HIGH, context.getString(R.string.channel_very_high), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = context.getString(R.string.channel_very_high_description)
                    setSound(rawSoundUri(R.raw.alert_very_high), alarmAudio)
                    enableVibration(true)
                    setBypassDnd(true)
                },
        )
        manager.createNotificationChannel(
            // Alarm-stream channel for stuck-high alerts, urgent like the others: loops and bypasses DND.
            NotificationChannel(CHANNEL_HIGH, context.getString(R.string.channel_high), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = context.getString(R.string.channel_high_description)
                    setSound(rawSoundUri(R.raw.alert_high), alarmAudio)
                    enableVibration(true)
                    setBypassDnd(true)
                },
        )
        manager.createNotificationChannel(
            // Silent channel used when the user disables alert sounds in Settings (SPEC.md §4.15).
            NotificationChannel(CHANNEL_SILENT_ALERTS, context.getString(R.string.channel_silent_alerts), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = context.getString(R.string.channel_silent_alerts_description)
                    setSound(null, null)
                    enableVibration(true)
                    setBypassDnd(true)
                },
        )
        manager.createNotificationChannel(
            // The quiet notification Android requires while Rangemo loops an alarm's sound itself.
            NotificationChannel(CHANNEL_ALARM_SOUND, context.getString(R.string.channel_alarm_sound), NotificationManager.IMPORTANCE_LOW)
                .apply { description = context.getString(R.string.channel_alarm_sound_description); setShowBadge(false) },
        )
        manager.createNotificationChannel(
            // Good news: a soft chord played once on the notification stream, obeying Do Not Disturb.
            NotificationChannel(CHANNEL_IN_RANGE, context.getString(R.string.channel_in_range), NotificationManager.IMPORTANCE_DEFAULT)
                .apply {
                    description = context.getString(R.string.channel_in_range_description)
                    setSound(rawSoundUri(R.raw.in_range), notificationAudio)
                },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDERS, context.getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = context.getString(R.string.channel_reminders_description) },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_INSIGHTS, context.getString(R.string.channel_insights), NotificationManager.IMPORTANCE_LOW)
                .apply {
                    description = context.getString(R.string.channel_insights_description)
                    setSound(null, null)
                    enableVibration(false)
                },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = context.getString(R.string.channel_alerts_description) },
        )
    }

    private fun rawSoundUri(@RawRes resId: Int): Uri = rawSoundUri(context, resId)

    /**
     * Shows the latest reading. With [promote] (out of range, or a low on the
     * way) it becomes an Android 16 Live Update: a status bar chip with the
     * value, and a bar placing it against the range (SPEC.md §4.3).
     */
    fun showStatus(state: GlucoseState, promote: Boolean = false) {
        val latest = state.latest ?: return
        // The notification lives only as long as its reading is fresh, however
        // late it was posted (a reconnect replay, a mode-only update).
        val now = clock()
        val remaining = STALE_MILLIS - (now - latest.timeMillis)
        if (remaining <= 0) {
            RangemoLog.event("notify: reading %s ms old; status cleared", now - latest.timeMillis)
            manager.cancel(ID_STATUS)
            return
        }
        val unit = state.unit
        val arrow = state.trend?.arrow
        val rate = state.trend?.mmolPerMinute
        val activeMode = state.activeMode?.takeIf { it.isActive(now) }
        val activeModeText = activeMode?.let {
            it.untilText(android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it.endsAtMillis)))
        }
        val autoMode = state.status?.autoMode?.takeUnless { activeMode != null && it.equals(activeMode.mode.label, ignoreCase = true) }
        val detail = listOfNotNull(
            activeModeText,
            arrow?.label,
            rate?.let { "${unit.rate(it)}/min" },
            autoMode?.let { "Auto mode ${it.lowercase()}" },
        ).joinToString(" · ")
        val color = rangeColor(latest.mmol).toArgb()
        val side = latest.side()
        val shown = "${unit.reading(latest)} ${unit.label}"
        val baseTitle = when (side) {
            RangeSide.LOW -> "Low: $shown"
            RangeSide.HIGH -> "High: $shown"
            RangeSide.IN_RANGE -> shown
        }
        val title = if (state.followerMode) {
            state.followingName?.takeIf { it.isNotBlank() }?.let { "$it · $baseTitle" } ?: baseTitle
        } else {
            baseTitle
        }
        val since = outOfRangeSince(state.readings)?.let { start ->
            val minutes = (latest.timeMillis - start) / 60_000
            val edge = if (side == RangeSide.LOW) "Below ${unit.value(LOW_MMOL)}" else "Above ${unit.value(HIGH_MMOL)}"
            if (minutes > 0) "$edge for $minutes min" else edge
        }
        val low = latest.belowThreshold(state.lowConfig.lowMmol)
        // A notification button can't be disabled: once treated, the button
        // gives way to the time, until the recheck (SPEC.md §4.10).
        val treatedAt = state.treatments.lastOrNull()?.takeIf { low && now - it in 0 until Treatment.RECHECK_MILLIS }
        val treated = treatedAt?.let { "Treated at ${android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it))}" }
        val text = listOfNotNull(detail.ifEmpty { null }, since, treated).joinToString(". ")
        val builder = Notification.Builder(context, CHANNEL_GLUCOSE)
            .setSmallIcon(arrow.drawable())
            .setLargeIcon(arrowBitmap(arrow, color))
            .setColor(color)
            .setContentTitle(title)
            .setContentText(text)
            .setWhen(latest.timeMillis)
            .setShowWhen(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            // A reading this old is no use; better gone than wrong.
            .setTimeoutAfter(remaining)
            .setContentIntent(openApp())
            .apply {
                if (!state.followerMode && (low || side == RangeSide.HIGH)) {
                    addAction(treatAction(requestCode = 27))
                }
            }
        val promoted = promote && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
        if (promoted) promote(builder, latest, unit)
        RangemoLog.verbose("notify: status %s, arrow %s, live update %s (asked %s)", latest.display, arrow, promoted, promote)
        post(ID_STATUS, builder.build())
    }

    fun cancelStatus() = manager.cancel(ID_STATUS)

    /** A Live Update: chip text, promotion request, and the range bar. */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun promote(builder: Notification.Builder, latest: Reading, unit: GlucoseUnit) {
        val low = LowColor.toArgb()
        val inRange = InRangeColor.toArgb()
        val high = HighColor.toArgb()
        builder
            .setShortCriticalText(chipText(latest, unit))
            .setStyle(
                Notification.ProgressStyle()
                    .setStyledByProgress(false)
                    .setProgressSegments(
                        listOf(
                            Notification.ProgressStyle.Segment(scale(LOW_MMOL)).setColor(low),
                            Notification.ProgressStyle.Segment(scale(HIGH_MMOL) - scale(LOW_MMOL)).setColor(inRange),
                            Notification.ProgressStyle.Segment(SCALE_MAX - scale(HIGH_MMOL)).setColor(high),
                        ),
                    )
                    .setProgress(scale(latest.mmol)),
            )
            .extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
    }

    /**
     * Shows [alert] until its reading, taken at [readingTime], is stale. [quiet]
     * updates one already showing (e.g. in a new unit) without sounding again.
     */
    fun showAlert(alert: TrendAlert, readingTime: Long, quiet: Boolean = false, boostActive: Boolean = false) {
        val remaining = STALE_MILLIS - (clock() - readingTime)
        if (remaining <= 0) {
            RangemoLog.event("notify: alert %s for a stale reading not shown", alert.kind)
            return
        }
        val soundConfig = AlertSoundPrefs.load(context)
        val color = (if (alert.arrow.name.contains("DOWN")) LowColor else HighColor).toArgb()
        val notification = Notification.Builder(context, alertChannel(CHANNEL_ALERTS, soundConfig))
            .setSmallIcon(alert.arrow.drawable())
            .setLargeIcon(arrowBitmap(alert.arrow, color))
            .setColor(color)
            .setContentTitle(alert.title)
            .setContentText(alert.text)
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setOnlyAlertOnce(quiet)
            .setTimeoutAfter(remaining)
            .setContentIntent(openApp())
            .addAction(treatAction(requestCode = 28, cancelId = ID_ALERT))
            .addExtras(android.os.Bundle().apply { putString(EXTRA_KIND, alert.kind.name) })
            .build()
        post(ID_ALERT, notification)
    }

    /**
     * The urgent low alarm (SPEC.md §4.8): loops until the user taps OK or
     * Treated, or glucose is no longer urgently low, and lasts only while
     * [latest] is fresh.
     */
    fun showUrgentLow(
        latest: Reading,
        unit: GlucoseUnit,
        minutesUntilUrgent: Int? = null,
        urgentLowMmol: Double = URGENT_LOW_MMOL,
        swipeSnoozeMinutes: Int = app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES,
        quiet: Boolean = false,
        fullScreen: Boolean = false,
        alertMessages: app.rangemo.core.AlertMessages = app.rangemo.core.AlertMessages(),
        waitMinutes: Int = app.rangemo.core.LowAlertConfig.DEFAULT_SNOOZE_MINUTES,
    ) {
        val remaining = STALE_MILLIS - (clock() - latest.timeMillis)
        if (remaining <= 0) return
        // Android also sends the delete intent when the alarm times out with its reading;
        // the expiry lets the receiver tell that from a swipe (SPEC.md §4.8).
        val dismissed = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, UrgentLowAckReceiver::class.java).setAction(UrgentLowAckReceiver.ACTION_DISMISSED)
                .putExtra(UrgentLowAckReceiver.EXTRA_EXPIRES, latest.timeMillis + STALE_MILLIS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val shown = "${unit.reading(latest)} ${unit.label}"
        val title = if (minutesUntilUrgent == null) "Urgent low: $shown" else "Urgent low soon: $shown"
        val urgentPrompt = alertMessages.urgentLowPrompt()
        val text = if (minutesUntilUrgent == null) {
            val tail = if (swipeSnoozeMinutes > 0) {
                "Repeats until you tap Treated or Ease-off, or swipe to snooze $swipeSnoozeMinutes min."
            } else {
                "Repeats until you tap Treated or Ease-off."
            }
            app.rangemo.core.AlertMessages.joinSentences(urgentPrompt, tail)
        } else {
            "Heading below ${unit.value(urgentLowMmol)} in about $minutesUntilUrgent min. $urgentPrompt"
        }
        val soundConfig = AlertSoundPrefs.load(context)
        val looping = soundConfig.shouldLoop(app.rangemo.core.AlertSoundTier.URGENT_LOW)
        val notification = Notification.Builder(context, alertChannel(CHANNEL_URGENT, soundConfig))
            .setSmallIcon(R.drawable.ic_trend_double_down)
            .setColor(LowColor.toArgb())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setTimeoutAfter(remaining)
            .setOngoing(looping && swipeSnoozeMinutes == 0)
            .setContentIntent(openApp())
            .setDeleteIntent(dismissed)
            .addAction(treatAction(requestCode = 31, cancelId = ID_URGENT))
            .addAction(waitAction(requestCode = 70, notificationId = ID_URGENT, minutes = waitMinutes))
            .addAction(helpAction(requestCode = 36, cancelId = ID_URGENT))
            .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_LOOPING, looping) })
            .setOnlyAlertOnce(quiet)
            .apply {
                // Ignored for a while: take over the screen, even when locked (SPEC.md §4.8).
                if (fullScreen) {
                    setFullScreenIntent(
                        PendingIntent.getActivity(
                            context, 3, Intent(context, UrgentLowActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                            PendingIntent.FLAG_IMMUTABLE,
                        ),
                        true,
                    )
                }
            }
            .build()
        RangemoLog.warning(
            "notify: urgent low %s%s%s",
            unit.reading(latest),
            minutesUntilUrgent?.let { " (in $it min)" } ?: "",
            if (fullScreen) " (full screen)" else "",
        )
        postAlarm(ID_URGENT, notification, looping)
    }

    fun cancelUrgentLow() = cancel(ID_URGENT)

    /**
     * Fires a test notification for [kind] so the user can check sound,
     * vibration and Do Not Disturb for each tier without touching real alarm
     * acknowledgement state (SPEC.md §4.17).
     */
    fun showTestAlert(kind: TestAlert) {
        val (id, channel, requestCode, icon, color, category, insistent, title, text) = when (kind) {
            TestAlert.URGENT_LOW -> TestSpec(
                ID_URGENT_TEST, CHANNEL_URGENT, 9, R.drawable.ic_trend_double_down, LowColor.toArgb(),
                Notification.CATEGORY_ALARM, true, "Test urgent low alarm",
                "If you heard this, urgent low alarms can reach you. Tap OK or swipe to stop.",
            )
            TestAlert.LOW -> TestSpec(
                ID_LOW_TEST, CHANNEL_LOW, 26, R.drawable.ic_trend_down, LowColor.toArgb(),
                Notification.CATEGORY_ALARM, true, "Test low alarm",
                "If you heard this, low alarms can reach you. Tap OK or swipe to stop.",
            )
            TestAlert.VERY_HIGH -> TestSpec(
                ID_VERY_HIGH_TEST, CHANNEL_VERY_HIGH, 27, R.drawable.ic_trend_double_up, HighColor.toArgb(),
                Notification.CATEGORY_ALARM, true, "Test very high alarm",
                "If you heard this, very high alarms can reach you. Tap OK or swipe to stop.",
            )
            TestAlert.HIGH -> TestSpec(
                ID_HIGH_TEST, CHANNEL_HIGH, 28, R.drawable.ic_trend_up, HighColor.toArgb(),
                Notification.CATEGORY_ALARM, true, "Test stuck high alarm",
                "If you heard this, stuck high alarms can reach you. Tap OK or swipe to stop.",
            )
        }
        val soundConfig = AlertSoundPrefs.load(context)
        val tier = when (kind) {
            TestAlert.URGENT_LOW -> app.rangemo.core.AlertSoundTier.URGENT_LOW
            TestAlert.LOW -> app.rangemo.core.AlertSoundTier.LOW
            TestAlert.VERY_HIGH -> app.rangemo.core.AlertSoundTier.VERY_HIGH
            TestAlert.HIGH -> app.rangemo.core.AlertSoundTier.HIGH
        }
        val looping = insistent && soundConfig.shouldLoop(tier)
        val ok = PendingIntent.getBroadcast(
            context, requestCode,
            Intent(context, UrgentLowAckReceiver::class.java)
                .setAction(UrgentLowAckReceiver.ACTION_TEST_OK)
                .putExtra(UrgentLowAckReceiver.EXTRA_TEST_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, alertChannel(channel, soundConfig))
            .setSmallIcon(icon)
            .setColor(color)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(category)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .setDeleteIntent(ok)
            .addAction(Notification.Action.Builder(null, "OK", ok).build())
            .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_LOOPING, looping) })
            .build()
        RangemoLog.event("notify: test alert %s", kind)
        postAlarm(id, notification, looping)
    }

    private data class TestSpec(
        val id: Int,
        val channel: String,
        val requestCode: Int,
        val icon: Int,
        val color: Int,
        val category: String,
        val insistent: Boolean,
        val title: String,
        val text: String,
    )

    /**
     * The low alarm when not urgent (SPEC.md §4.8): loops on its own
     * alarm-stream channel until OK or Treated, and lasts only while
     * [latest] is fresh.
     */
    fun showLow(
        latest: Reading,
        trend: Trend?,
        unit: GlucoseUnit,
        lowMmol: Double = LOW_MMOL,
        swipeSnoozeMinutes: Int = app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES,
        quiet: Boolean = false,
        alertMessages: app.rangemo.core.AlertMessages = app.rangemo.core.AlertMessages(),
        waitMinutes: Int = app.rangemo.core.LowAlertConfig.DEFAULT_SNOOZE_MINUTES,
    ): Boolean {
        val remaining = STALE_MILLIS - (clock() - latest.timeMillis)
        if (remaining <= 0) return false
        val dismissed = PendingIntent.getBroadcast(
            context, 8,
            Intent(context, LowAckReceiver::class.java).setAction(LowAckReceiver.ACTION_DISMISSED)
                .putExtra(LowAckReceiver.EXTRA_EXPIRES, latest.timeMillis + STALE_MILLIS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val arrow = trend?.arrow
        val text = listOfNotNull(
            arrow?.label,
            "Below ${unit.value(lowMmol)}. ${alertMessages.lowPrompt()}",
        ).joinToString(" · ")
        val soundConfig = AlertSoundPrefs.load(context)
        val looping = soundConfig.shouldLoop(app.rangemo.core.AlertSoundTier.LOW)
        val notification = Notification.Builder(context, alertChannel(CHANNEL_LOW, soundConfig))
            .setSmallIcon(arrow.drawable())
            .setLargeIcon(arrowBitmap(arrow, LowColor.toArgb()))
            .setColor(LowColor.toArgb())
            .setContentTitle("Low: ${unit.reading(latest)} ${unit.label}")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setTimeoutAfter(remaining)
            .setOngoing(looping && swipeSnoozeMinutes == 0)
            .setContentIntent(openApp())
            .setDeleteIntent(dismissed)
            .addAction(treatAction(requestCode = 30, cancelId = ID_LOW))
            .addAction(waitAction(requestCode = 71, notificationId = ID_LOW, minutes = waitMinutes))
            .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_LOOPING, looping) })
            .setOnlyAlertOnce(quiet)
            .build()
        RangemoLog.warning("notify: low %s", unit.reading(latest))
        return postAlarm(ID_LOW, notification, looping)
    }

    fun cancelLow() = cancel(ID_LOW)

    /**
     * "Back in range" (SPEC.md §4.20): once, after a low, and only while
     * [latest] is fresh.
     */
    fun showBackInRange(latest: Reading, trend: Trend?, unit: GlucoseUnit): Boolean {
        val remaining = STALE_MILLIS - (clock() - latest.timeMillis)
        if (remaining <= 0) return false
        val arrow = trend?.arrow
        val color = rangeColor(latest.mmol).toArgb()
        val notification = Notification.Builder(context, alertChannel(CHANNEL_IN_RANGE, AlertSoundPrefs.load(context)))
            .setSmallIcon(arrow.drawable())
            .setLargeIcon(arrowBitmap(arrow, color))
            .setColor(color)
            .setContentTitle("Back in range: ${unit.reading(latest)} ${unit.label}")
            .apply { arrow?.let { setContentText(it.label) } }
            .setWhen(latest.timeMillis)
            .setShowWhen(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setTimeoutAfter(remaining)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        RangemoLog.event("notify: back in range %s", unit.reading(latest))
        return post(ID_IN_RANGE, notification)
    }

    fun cancelBackInRange() = manager.cancel(ID_IN_RANGE)

    /**
     * The very high alarm (SPEC.md §4.18): loops on its own alarm-stream
     * channel until acted on or swiped, and lasts only while [latest] is fresh.
     */
    fun showVeryHigh(
        latest: Reading,
        trend: Trend?,
        unit: GlucoseUnit,
        swipeSnoozeMinutes: Int = app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES,
        quiet: Boolean = false,
        boostEndsAt: Long? = null,
        alertStep: Int = 1,
        alertMessages: app.rangemo.core.AlertMessages = app.rangemo.core.AlertMessages(),
        waitMinutes: Int = app.rangemo.core.HighAlertConfig.DEFAULT_SNOOZE_MINUTES,
        supplyNote: String? = null,
    ): Boolean {
        val now = clock()
        val remaining = STALE_MILLIS - (now - latest.timeMillis)
        if (remaining <= 0) return false
        val dismissed = PendingIntent.getBroadcast(
            context, 21,
            Intent(context, HighAckReceiver::class.java).setAction(HighAckReceiver.ACTION_VERY_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, latest.timeMillis + STALE_MILLIS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val boostUntil = boostEndsAt?.takeIf { it > now }?.let {
            android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it))
        }
        val arrow = trend?.arrow
        val baseHint = app.rangemo.core.HighAlert.checkHint(alertStep, veryHigh = true, messages = alertMessages)
        val checkHint = if (supplyNote != null) "$supplyNote $baseHint" else baseHint
        val actionHint = when {
            boostUntil != null -> "Boost is on until $boostUntil — still very high. $checkHint"
            swipeSnoozeMinutes > 0 -> app.rangemo.core.AlertMessages.joinSentences(
                checkHint,
                "Swipe to snooze $swipeSnoozeMinutes min.",
            )
            else -> checkHint
        }
        val text = listOfNotNull(
            arrow?.label,
            actionHint,
        ).joinToString(" · ")
        val soundConfig = AlertSoundPrefs.load(context)
        val looping = soundConfig.shouldLoop(app.rangemo.core.AlertSoundTier.VERY_HIGH)
        val notification = Notification.Builder(context, alertChannel(CHANNEL_VERY_HIGH, soundConfig))
            .setSmallIcon(arrow.drawable())
            .setLargeIcon(arrowBitmap(arrow, HighColor.toArgb()))
            .setColor(HighColor.toArgb())
            .setContentTitle("Very high: ${unit.reading(latest)} ${unit.label}")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setTimeoutAfter(remaining)
            .setOngoing(looping && swipeSnoozeMinutes == 0)
            .setContentIntent(openApp())
            .setDeleteIntent(dismissed)
            .addAction(treatAction(requestCode = 22, cancelId = ID_VERY_HIGH))
            .addAction(waitAction(requestCode = 72, notificationId = ID_VERY_HIGH, minutes = waitMinutes))
            .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_LOOPING, looping) })
            .setOnlyAlertOnce(quiet)
            .build()
        RangemoLog.warning("notify: very high %s", unit.reading(latest))
        return postAlarm(ID_VERY_HIGH, notification, looping)
    }

    fun cancelVeryHigh() = cancel(ID_VERY_HIGH)

    /**
     * The stuck-high alarm (SPEC.md §4.18): loops on the alarm stream until acted on or swiped,
     * when glucose has stayed above [thresholdMmol] for [highMinutes] without
     * falling, and lasts only while [latest] is fresh.
     */
    fun showHigh(
        latest: Reading,
        trend: Trend?,
        unit: GlucoseUnit,
        thresholdMmol: Double,
        highMinutes: Long,
        swipeSnoozeMinutes: Int = app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES,
        quiet: Boolean = false,
        boostEndsAt: Long? = null,
        alertStep: Int = 1,
        alertMessages: app.rangemo.core.AlertMessages = app.rangemo.core.AlertMessages(),
        waitMinutes: Int = app.rangemo.core.HighAlertConfig.DEFAULT_SNOOZE_MINUTES,
        helpOnly: Boolean = false,
        supplyNote: String? = null,
    ): Boolean {
        val now = clock()
        val remaining = STALE_MILLIS - (now - latest.timeMillis)
        if (remaining <= 0) return false
        val dismissed = PendingIntent.getBroadcast(
            context, 24,
            Intent(context, HighAckReceiver::class.java).setAction(HighAckReceiver.ACTION_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, latest.timeMillis + STALE_MILLIS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val boostUntil = boostEndsAt?.takeIf { it > now }?.let {
            android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it))
        }
        val arrow = trend?.arrow
        val detail = "Above ${unit.value(thresholdMmol)} for ${duration(highMinutes)}"
        val summary = if (boostUntil != null) "$detail (Boost on until $boostUntil)." else "$detail."
        val baseHint = app.rangemo.core.HighAlert.checkHint(alertStep, veryHigh = false, messages = alertMessages)
        val checkHint = if (supplyNote != null) "$supplyNote $baseHint" else baseHint
        val text = listOfNotNull(
            arrow?.label,
            "$summary $checkHint",
        ).joinToString(" · ")
        val soundConfig = AlertSoundPrefs.load(context)
        val looping = soundConfig.shouldLoop(app.rangemo.core.AlertSoundTier.HIGH, highMinutes = highMinutes)
        val notification = Notification.Builder(context, alertChannel(CHANNEL_HIGH, soundConfig))
            .setSmallIcon(arrow.drawable())
            .setLargeIcon(arrowBitmap(arrow, HighColor.toArgb()))
            .setColor(HighColor.toArgb())
            .setContentTitle("High: ${unit.reading(latest)} ${unit.label}")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setTimeoutAfter(remaining)
            .setOngoing(looping && swipeSnoozeMinutes == 0)
            .setContentIntent(openApp())
            .setDeleteIntent(dismissed)
            .apply {
                if (helpOnly) {
                    addAction(helpAction(requestCode = 39, cancelId = ID_HIGH))
                    addAction(helpAction(requestCode = 63, cancelId = ID_HIGH))
                    addAction(helpAction(requestCode = 64, cancelId = ID_HIGH))
                } else {
                    addAction(treatAction(requestCode = 25, cancelId = ID_HIGH))
                    addAction(waitAction(requestCode = 62, notificationId = ID_HIGH, minutes = waitMinutes))
                }
            }
            .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_LOOPING, looping) })
            .setOnlyAlertOnce(quiet)
            .build()
        RangemoLog.event("notify: stuck high %s (%s min, helpOnly=%s, looping=%s)", unit.reading(latest), highMinutes, helpOnly, looping)
        return postAlarm(ID_HIGH, notification, looping)
    }

    fun cancelHigh() = cancel(ID_HIGH)

    private fun treatAction(requestCode: Int, cancelId: Int = 0): Notification.Action =
        Notification.Action.Builder(
            null, "Treat",
            PendingIntent.getActivity(
                context, requestCode,
                TreatActivity.intent(context, cancelId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        ).setAuthenticationRequired(false).build()

    /** "Wait 15 min", "Wait 1 h": the snooze it gives, so nobody has to guess (SPEC.md §4.8, §4.18). */
    private fun waitAction(requestCode: Int, notificationId: Int, minutes: Int): Notification.Action =
        Notification.Action.Builder(
            null, "Wait ${app.rangemo.core.minutesText(minutes)}",
            PendingIntent.getBroadcast(
                context, requestCode,
                Intent(context, UrgentLowAckReceiver::class.java)
                    .setAction(UrgentLowAckReceiver.ACTION_WAIT)
                    .putExtra(UrgentLowAckReceiver.EXTRA_NOTIFICATION_ID, notificationId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        ).build()

    private fun helpAction(requestCode: Int, cancelId: Int): Notification.Action =
        Notification.Action.Builder(
            null, "Help",
            PendingIntent.getActivity(
                context, requestCode,
                Intent(context, EmergencyHelpActivity::class.java)
                    .putExtra(EmergencyHelpActivity.EXTRA_CANCEL_NOTIFICATION, cancelId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        ).setAuthenticationRequired(false).build()

    /** The daily meal reminder: Bolus, or remind again in 30 or 60 minutes (SPEC.md §4.13). */
    fun showMealReminder(event: String? = null) {
        if ((context.applicationContext as? RangemoApp)?.follower?.isFollowerMode() == true) {
            RangemoLog.event("notify: follower mode; skipping meal reminder")
            return
        }
        val bolus = PendingIntent.getActivity(
            context, 5,
            Intent(context, app.rangemo.widget.WidgetActionActivity::class.java)
                .setData(android.net.Uri.parse("${app.rangemo.widget.WidgetActionActivity.SCHEME}://widget/camaps/meal"))
                .putExtra(app.rangemo.widget.WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, ID_MEAL_REMINDER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun later(minutes: Int) = Notification.Action.Builder(
            null, "In $minutes min",
            PendingIntent.getBroadcast(
                context, 10 + minutes,
                Intent(context, MealReminderReceiver::class.java).putExtra(MealReminders.EXTRA_SNOOZE, minutes)
                    .putExtra(MealReminders.EXTRA_EVENT, event),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        ).build()
        val notification = Notification.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_shortcut_meal)
            .setContentTitle(if (event == null) "Time to bolus for your meal?" else "$event. Bolus before you eat?")
            .apply { if (event != null) extras.putBoolean(EXTRA_CALENDAR, true) }
            .setContentText("Bolus before you eat, so insulin is working by the time you do.")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(bolus)
            .addAction(Notification.Action.Builder(null, "Bolus", bolus).build())
            .apply { app.rangemo.core.MealReminder.SNOOZES_MINUTES.forEach { addAction(later(it)) } }
            .build()
        post(ID_MEAL_REMINDER, notification)
    }

    fun cancelMealReminder() = manager.cancel(ID_MEAL_REMINDER)

    /** Clears the meal reminder if it's a calendar meal's ([calendar]) or the daily one's, leaving the other. */
    fun cancelMealReminder(calendar: Boolean) {
        val shown = manager.activeNotifications.firstOrNull { it.id == ID_MEAL_REMINDER } ?: return
        if (shown.notification.extras.getBoolean(EXTRA_CALENDAR) == calendar) manager.cancel(ID_MEAL_REMINDER)
    }

    /** A delivery app says the rider is nearby: bolus now, so insulin is working by the time it's here. */
    fun showPreBolus(title: String, text: String) {
        if ((context.applicationContext as? RangemoApp)?.follower?.isFollowerMode() == true) {
            RangemoLog.event("notify: follower mode; skipping pre-bolus prompt")
            return
        }
        val bolus = PendingIntent.getActivity(
            context, 4,
            Intent(context, app.rangemo.widget.WidgetActionActivity::class.java)
                .setData(android.net.Uri.parse("${app.rangemo.widget.WidgetActionActivity.SCHEME}://widget/camaps/meal"))
                .putExtra(app.rangemo.widget.WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, ID_PRE_BOLUS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_shortcut_meal)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(bolus)
            .addAction(Notification.Action.Builder(null, "Bolus", bolus).build())
            .setTimeoutAfter(PRE_BOLUS_TIMEOUT_MILLIS)
            .build()
        post(ID_PRE_BOLUS, notification)
    }

    fun cancelPreBolus() = manager.cancel(ID_PRE_BOLUS)

    /** Suggests bolusing after dwelling at a cached restaurant (SPEC.md §4.22). */
    fun showRestaurantPrompt(
        placeId: Long,
        placeName: String,
        message: String = app.rangemo.core.RestaurantArrival.DEFAULT_PROMPT_MESSAGE,
    ) {
        if ((context.applicationContext as? RangemoApp)?.follower?.isFollowerMode() == true) {
            RangemoLog.event("notify: follower mode; skipping restaurant prompt")
            return
        }
        val bolus = PendingIntent.getActivity(
            context, 61,
            Intent(context, app.rangemo.widget.WidgetActionActivity::class.java)
                .setData(android.net.Uri.parse("${app.rangemo.widget.WidgetActionActivity.SCHEME}://widget/camaps/meal"))
                .putExtra(app.rangemo.widget.WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, ID_RESTAURANT_PROMPT)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val snooze = PendingIntent.getBroadcast(
            context, 65,
            Intent(context, RestaurantSnoozeReceiver::class.java)
                .setAction(RestaurantReminders.ACTION_SNOOZE)
                .putExtra(RestaurantReminders.EXTRA_PLACE_ID, placeId)
                .putExtra(RestaurantReminders.EXTRA_PLACE_NAME, placeName)
                .putExtra(RestaurantReminders.EXTRA_SNOOZE_MINUTES, app.rangemo.core.RestaurantArrival.SNOOZE_MINUTES),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val ignore = PendingIntent.getBroadcast(
            context, 62,
            Intent(context, RestaurantIgnoreReceiver::class.java)
                .setAction(RestaurantReminders.ACTION_IGNORE)
                .putExtra(RestaurantReminders.EXTRA_PLACE_ID, placeId)
                .putExtra(RestaurantReminders.EXTRA_PLACE_NAME, placeName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val body = app.rangemo.core.RestaurantArrival.resolvePromptMessage(message)
        val notification = Notification.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_shortcut_meal)
            .setContentTitle("At $placeName?")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(bolus)
            .addAction(Notification.Action.Builder(null, "Bolus", bolus).build())
            .addAction(Notification.Action.Builder(null, "In ${app.rangemo.core.RestaurantArrival.SNOOZE_MINUTES} min", snooze).build())
            .addAction(Notification.Action.Builder(null, "Ignore place", ignore).build())
            .setTimeoutAfter(PRE_BOLUS_TIMEOUT_MILLIS)
            .build()
        post(ID_RESTAURANT_PROMPT, notification)
    }

    fun cancelRestaurantPrompt() = manager.cancel(ID_RESTAURANT_PROMPT)

    /** Weekly summary of trends and recurring issues (SPEC.md §4.16). */
    fun showWeeklyReport(summary: app.rangemo.core.WeeklyReport.Summary, unit: GlucoseUnit) {
        val title = app.rangemo.core.WeeklyReport.notificationTitle(summary)
        val body = app.rangemo.core.WeeklyReport.notificationBody(summary, unit)
        val open = PendingIntent.getActivity(
            context, 6,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SCREEN, Screen.WEEKLY_REPORT.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon((null as TrendArrow?).drawable())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        post(ID_WEEKLY_REPORT, notification)
    }

    fun cancelWeeklyReport() = manager.cancel(ID_WEEKLY_REPORT)

    /** Quiet notification for a recurring low/high insight after recovery (SPEC.md §4.16). */
    fun showTimelyInsight(insight: app.rangemo.core.TimelyInsight) {
        val title = app.rangemo.core.TimelyInsights.notificationTitle(insight)
        val body = app.rangemo.core.TimelyInsights.notificationBody(insight)
        val open = PendingIntent.getActivity(
            context, 63,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SCREEN, Screen.WEEKLY_REPORT.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val dismiss = PendingIntent.getBroadcast(
            context, 64,
            Intent(context, TimelyInsightDismissReceiver::class.java)
                .setAction(TimelyInsightsStore.ACTION_DISMISS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_INSIGHTS)
            .setSmallIcon((null as TrendArrow?).drawable())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Dismiss", dismiss).build())
            .build()
        post(ID_TIMELY_INSIGHT, notification)
    }

    fun cancelTimelyInsight() = manager.cancel(ID_TIMELY_INSIGHT)

    fun cancel(id: Int) {
        manager.cancel(id)
        if (id in AlarmSound.ALARM_IDS) {
            AlarmRepeat.cancel(context, id)
            AlarmSound.stopIfIdle(context)
        }
    }

    /**
     * The kind of trend alert on screen, from the notification itself, so it
     * survives the process being restarted.
     */
    fun shownAlertKind(): AlertKind? = manager.activeNotifications.firstOrNull { it.id == ID_ALERT }
        ?.notification?.extras?.getString(EXTRA_KIND)?.let { name -> AlertKind.entries.firstOrNull { it.name == name } }

    /**
     * 15 minutes after "Treated": check glucose is coming back up. The latest
     * reading is given with its time, never as "now", and only if it is fresh.
     */
    fun showRecheck(latest: Reading?, unit: GlucoseUnit) {
        val age = latest?.let { clock() - it.timeMillis }
        val at = latest?.let { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it.timeMillis)) }
        val now = when {
            latest == null -> "No reading yet."
            age!! < STALE_MILLIS -> "Latest ${unit.reading(latest)} ${unit.label} at $at."
            else -> "No glucose from CamAPS FX since $at."
        }
        val notification = Notification.Builder(context, alertChannel(CHANNEL_LOW, AlertSoundPrefs.load(context)))
            .setSmallIcon((null as TrendArrow?).drawable())
            .setColor(LowColor.toArgb())
            .setContentTitle("Recheck your glucose")
            .setContentText("You treated a low 15 min ago. $now")
            .setCategory(Notification.CATEGORY_ALARM)
            .apply { if (latest != null) setWhen(latest.timeMillis).setShowWhen(true) }
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        post(ID_RECHECK, notification)
    }

    fun cancelRecheck() = manager.cancel(ID_RECHECK)

    /** Whether the urgent low alarm is still on screen (not acknowledged or timed out). */
    fun urgentLowShowing(): Boolean = manager.activeNotifications.any { it.id == ID_URGENT }

    /** Whether the low alarm is still on screen (not acknowledged or timed out). */
    fun lowShowing(): Boolean = manager.activeNotifications.any { it.id == ID_LOW }

    /** Whether the very high alarm is still on screen (not acknowledged or timed out). */
    fun veryHighShowing(): Boolean = manager.activeNotifications.any { it.id == ID_VERY_HIGH }

    /** Whether the stuck-high alert is still on screen (not acknowledged or timed out). */
    fun highShowing(): Boolean = manager.activeNotifications.any { it.id == ID_HIGH }

    /** Whether a trend alert is still on screen (not dismissed, tapped or timed out). */
    fun alertShowing(): Boolean = manager.activeNotifications.any { it.id == ID_ALERT }

    /**
     * Nothing from CamAPS FX for [quietMinutes] since [since]: sensor signal,
     * Bluetooth or CamAPS FX may be down, or Rangemo has lost [access] to its
     * notification. Stays until the next reading clears it.
     */
    fun showSignalLoss(quietMinutes: Long, since: Long, access: Boolean) {
        val at = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(since))
        val text = if (access) {
            "Nothing from CamAPS FX since $at. The sensor, Bluetooth or CamAPS FX may be down: check CamAPS FX."
        } else {
            "Rangemo can't read CamAPS FX: notification access is off. Open Rangemo to turn it back on."
        }
        val notification = Notification.Builder(context, alertChannel(CHANNEL_ALERTS, AlertSoundPrefs.load(context)))
            .setSmallIcon((null as TrendArrow?).drawable())
            .setContentTitle("No glucose for ${duration(quietMinutes)}")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setColor(HighColor.toArgb())
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        post(ID_SIGNAL, notification)
    }

    fun cancelSignalLoss() = manager.cancel(ID_SIGNAL)

    /**
     * Loops an escalated alert or Help request on the Follower phone, with Call
     * (`ACTION_DIAL`, when a phone number is saved) and local Dismiss only.
     * Returns the notification ID posted.
     */
    fun showFollowerEscalation(
        decision: app.rangemo.core.FollowerEscalationPolicy.Decision.Escalate,
        message: app.rangemo.core.FollowerEscalationPolicy.Message,
        patientPhone: String,
        readingTimeMillis: Long? = null,
    ): Int {
        val (id, channel, icon, color, fullScreen) = when (decision.tier) {
            app.rangemo.core.EscalationTier.HELP_REQUESTED,
            app.rangemo.core.EscalationTier.URGENT_LOW,
            -> FollowerAlarmSpec(ID_FOLLOWER_URGENT, CHANNEL_URGENT, R.drawable.ic_trend_double_down, LowColor.toArgb(), true)
            app.rangemo.core.EscalationTier.LOW ->
                FollowerAlarmSpec(ID_FOLLOWER_LOW, CHANNEL_LOW, R.drawable.ic_trend_down, LowColor.toArgb(), false)
            app.rangemo.core.EscalationTier.VERY_HIGH ->
                FollowerAlarmSpec(ID_FOLLOWER_VERY_HIGH, CHANNEL_VERY_HIGH, R.drawable.ic_trend_double_up, HighColor.toArgb(), false)
            app.rangemo.core.EscalationTier.STUCK_HIGH ->
                FollowerAlarmSpec(ID_FOLLOWER_HIGH, CHANNEL_HIGH, R.drawable.ic_trend_up, HighColor.toArgb(), false)
        }
        val alertKey = "${decision.tier.name}:${decision.alertSince}"
        val alreadyShowing = manager.activeNotifications.any { active ->
            active.id == id && active.notification.extras.getString(EXTRA_FOLLOWER_ALERT_KEY) == alertKey
        }
        val dismiss = PendingIntent.getBroadcast(
            context, 41 + decision.tier.ordinal,
            Intent(context, FollowerDismissReceiver::class.java)
                .setAction(FollowerSyncManager.ACTION_DISMISS)
                .putExtra(FollowerSyncManager.EXTRA_TIER, decision.tier.name)
                .putExtra(FollowerSyncManager.EXTRA_ALERT_SINCE, decision.alertSince),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val openAndDismiss = PendingIntent.getActivity(
            context, 60 + decision.tier.ordinal,
            Intent(context, FollowerOpenActivity::class.java)
                .putExtra(FollowerSyncManager.EXTRA_TIER, decision.tier.name)
                .putExtra(FollowerSyncManager.EXTRA_ALERT_SINCE, decision.alertSince)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val soundConfig = AlertSoundPrefs.load(context)
        val soundTier = when (decision.tier) {
            app.rangemo.core.EscalationTier.HELP_REQUESTED,
            app.rangemo.core.EscalationTier.URGENT_LOW,
            -> app.rangemo.core.AlertSoundTier.URGENT_LOW
            app.rangemo.core.EscalationTier.LOW -> app.rangemo.core.AlertSoundTier.LOW
            app.rangemo.core.EscalationTier.VERY_HIGH -> app.rangemo.core.AlertSoundTier.VERY_HIGH
            app.rangemo.core.EscalationTier.STUCK_HIGH -> app.rangemo.core.AlertSoundTier.HIGH
        }
        val looping = soundConfig.shouldLoop(soundTier)
        val notification = Notification.Builder(context, alertChannel(channel, soundConfig))
            .setSmallIcon(icon)
            .setColor(color)
            .setContentTitle(message.title)
            .setContentText(message.body)
            .setStyle(Notification.BigTextStyle().bigText(message.body))
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setOnlyAlertOnce(alreadyShowing)
            .setContentIntent(openAndDismiss)
            .setDeleteIntent(dismiss)
            .addExtras(
                android.os.Bundle().apply {
                    putString(EXTRA_FOLLOWER_ALERT_KEY, alertKey)
                    putBoolean(EXTRA_LOOPING, looping)
                },
            )
            .apply {
                if (readingTimeMillis != null) {
                    setWhen(readingTimeMillis)
                    setShowWhen(true)
                }
                val trimmedPhone = patientPhone.trim()
                if (trimmedPhone.isNotEmpty()) {
                    val call = PendingIntent.getActivity(
                        context, 50 + decision.tier.ordinal,
                        Intent(context, FollowerCallActivity::class.java)
                            .putExtra(FollowerSyncManager.EXTRA_PHONE, trimmedPhone)
                            .putExtra(FollowerSyncManager.EXTRA_TIER, decision.tier.name)
                            .putExtra(FollowerSyncManager.EXTRA_ALERT_SINCE, decision.alertSince)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    addAction(Notification.Action.Builder(null, "Call", call).setAuthenticationRequired(false).build())
                }
                addAction(Notification.Action.Builder(null, "Dismiss", dismiss).setAuthenticationRequired(false).build())
                if (fullScreen && !alreadyShowing) {
                    setFullScreenIntent(
                        PendingIntent.getActivity(
                            context, 55 + decision.tier.ordinal,
                            Intent(context, FollowerAlertActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        ),
                        true,
                    )
                }
            }
            .build()
        RangemoLog.warning("notify: follower escalation %s (looping=%s)", decision.tier, looping)
        postAlarm(id, notification, looping)
        return id
    }

    private data class FollowerAlarmSpec(
        val id: Int,
        val channel: String,
        val icon: Int,
        val color: Int,
        val fullScreen: Boolean,
    )

    fun cancelFollowerEscalations(exceptId: Int? = null) {
        FOLLOWER_ALARM_IDS
            .filter { it != exceptId }
            .forEach { cancel(it) }
    }

    /**
     * Follower-mode signal loss: distinguishes no new glucose from the primary
     * phone vs. this phone failing to reach the sharing relay.
     */
    fun showFollowerSignalLoss(
        quietMinutes: Long,
        since: Long?,
        personName: String,
        relayUnreachable: Boolean,
    ) {
        val who = personName.trim().ifEmpty { "your family member" }
        val at = since?.let { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it)) }
        val title = if (relayUnreachable) {
            "Can't reach sharing relay"
        } else {
            "No glucose from $who for ${duration(quietMinutes)}"
        }
        val text = when {
            relayUnreachable && at != null ->
                "Rangemo couldn't reach your sharing relay. Last reading from $who was at $at."
            relayUnreachable ->
                "Rangemo couldn't reach your sharing relay. No readings from $who yet."
            at != null ->
                "Nothing from $who since $at. Their sensor, Bluetooth, or phone may be offline."
            else ->
                "No readings from $who yet. Their phone may not have shared a reading yet."
        }
        val notification = Notification.Builder(context, alertChannel(CHANNEL_ALERTS, AlertSoundPrefs.load(context)))
            .setSmallIcon((null as TrendArrow?).drawable())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setColor(HighColor.toArgb())
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        post(ID_SIGNAL, notification)
    }

    fun cancelAlert() {
        RangemoLog.event("notify: alert cancelled")
        manager.cancel(ID_ALERT)
    }

    private fun alertChannel(channel: String, config: app.rangemo.core.AlertSoundConfig): String =
        if (config.soundsEnabled) channel else CHANNEL_SILENT_ALERTS

    private fun postAlarm(id: Int, notification: Notification, looping: Boolean): Boolean {
        if (looping) notification.flags = notification.flags or Notification.FLAG_INSISTENT
        val posted = post(id, notification)
        if (!looping) {
            if (posted && id in FOLLOWER_ALARM_IDS) {
                val now = clock()
                val expiresAt = if (notification.timeoutAfter > 0) now + notification.timeoutAfter else Long.MAX_VALUE
                AlarmRepeat.arm(context, id, expiresAt, now)
            } else {
                AlarmRepeat.cancel(context, id)
            }
            AlarmSound.stopIfIdle(context)
        }
        return posted
    }

    /**
     * Strips `FLAG_INSISTENT` and updates active follower/test alarm notifications whose tier
     * is no longer looping after a settings change (matters when exact alarms aren't allowed
     * and Android's own `FLAG_INSISTENT` is what loops the sound).
     */
    fun stopInsistentForNonLooping(config: app.rangemo.core.AlertSoundConfig) {
        val ids = FOLLOWER_ALARM_IDS + setOf(ID_URGENT_TEST, ID_LOW_TEST, ID_VERY_HIGH_TEST, ID_HIGH_TEST)
        manager.activeNotifications.forEach { sbn ->
            if (sbn.id !in ids) return@forEach
            val tier = AlarmSound.tierForNotificationId(sbn.id) ?: return@forEach
            if (config.shouldLoop(tier)) return@forEach
            val updated = Notification.Builder.recoverBuilder(context, sbn.notification)
                .setOnlyAlertOnce(true)
                .apply { if (!config.soundsEnabled) setChannelId(CHANNEL_SILENT_ALERTS) }
                .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_LOOPING, false) })
                .build()
            updated.flags = updated.flags and Notification.FLAG_INSISTENT.inv()
            manager.notify(sbn.id, updated)
        }
    }

    private fun post(id: Int, notification: Notification): Boolean {
        if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            RangemoLog.warning("notify: notifications aren't allowed; not posting %s", id)
            return false
        }
        // An alarm keeps sounding until it's answered, even if another app's sound cuts it off:
        // Rangemo loops it itself, so the notification sounds once, with re-posts every 30
        // seconds as a backup in case the loop can't run.
        val alarm = notification.flags and Notification.FLAG_INSISTENT != 0
        if (alarm && AlarmSound.start(context)) {
            notification.flags = notification.flags and Notification.FLAG_INSISTENT.inv()
        }
        manager.notify(id, notification)
        if (alarm) {
            val now = clock()
            val expiresAt = if (notification.timeoutAfter > 0) now + notification.timeoutAfter else Long.MAX_VALUE
            AlarmRepeat.arm(context, id, expiresAt, now)
        }
        return true
    }


    private fun arrowBitmap(arrow: TrendArrow?, color: Int): Bitmap {
        val drawable = context.getDrawable(arrow.drawable())!!.mutate()
        drawable.setTint(color)
        return drawable.toBitmap(ICON_PX, ICON_PX)
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    /** Warns when CamAPS FX Auto mode is Off or stuck Attempting (cleared once On). */
    fun showAutoModeAlert(
        issue: app.rangemo.core.AutoModeIssue,
        postTime: Long = clock(),
        quiet: Boolean = false,
    ): Boolean {
        val remaining = STALE_MILLIS - (clock() - postTime)
        if (remaining <= 0L) return false
        val (title, text) = when (issue) {
            app.rangemo.core.AutoModeIssue.OFF ->
                "Auto mode is off" to "CamAPS FX stopped adjusting insulin automatically. Open CamAPS FX to check."
            app.rangemo.core.AutoModeIssue.ATTEMPTING ->
                "Auto mode attempting" to "CamAPS FX hasn't resumed Auto mode for 15+ min. Check pump and sensor connection."
        }
        val openCamaps = PendingIntent.getActivity(
            context, 73,
            Intent(context, app.rangemo.widget.WidgetActionActivity::class.java)
                .setData(Uri.parse("${app.rangemo.widget.WidgetActionActivity.SCHEME}://widget/camaps"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, alertChannel(CHANNEL_ALERTS, AlertSoundPrefs.load(context)))
            .setSmallIcon(R.drawable.ic_trend_unknown)
            .setColor(HighColor.toArgb())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setTimeoutAfter(remaining)
            .setAutoCancel(true)
            .setOnlyAlertOnce(quiet)
            .setContentIntent(openApp())
            .addAction(Notification.Action.Builder(null, "Open CamAPS FX", openCamaps).build())
            .build()
        RangemoLog.warning("notify: auto mode %s", issue)
        return post(ID_AUTO_MODE, notification)
    }

    fun autoModeShowing(): Boolean = manager.activeNotifications.any { it.id == ID_AUTO_MODE }

    fun cancelAutoMode() = manager.cancel(ID_AUTO_MODE)

    companion object {
        const val CHANNEL_GLUCOSE = "glucose"
        private const val EXTRA_CALENDAR = "app.rangemo.calendar_meal"
        const val CHANNEL_ALERTS = "trend_alerts"
        private const val ID_STATUS = 1
        const val ID_ALERT = 2
        private const val ID_SIGNAL = 3
        const val ID_URGENT = 4
        private const val ID_RECHECK = 5
        private const val ID_PRE_BOLUS = 6
        private const val ID_MEAL_REMINDER = 7
        const val ID_WEEKLY_REPORT = 8
        const val ID_URGENT_TEST = 9
        const val ID_LOW = 10
        const val ID_VERY_HIGH = 11
        const val ID_HIGH = 12
        const val ID_LOW_TEST = 13
        const val ID_VERY_HIGH_TEST = 14
        const val ID_HIGH_TEST = 15
        const val ID_ALARM_SOUND = 16
        const val CHANNEL_ALARM_SOUND = "alarm_sound"
        const val ID_IN_RANGE = 17
        const val ID_FOLLOWER_URGENT = 18
        const val ID_FOLLOWER_LOW = 19
        const val ID_FOLLOWER_VERY_HIGH = 20
        const val ID_FOLLOWER_HIGH = 21
        const val ID_RESTAURANT_PROMPT = 22
        const val ID_TIMELY_INSIGHT = 23
        const val ID_AUTO_MODE = 24
        val FOLLOWER_ALARM_IDS = setOf(ID_FOLLOWER_URGENT, ID_FOLLOWER_LOW, ID_FOLLOWER_VERY_HIGH, ID_FOLLOWER_HIGH)
        const val CHANNEL_REMINDERS = "reminders"
        const val CHANNEL_INSIGHTS = "insights"

        /** A pre-bolus suggestion is no use once the food has long arrived. */
        const val PRE_BOLUS_TIMEOUT_MILLIS = 45 * 60_000L
        private const val EXTRA_KIND = "app.rangemo.alert_kind"
        internal const val EXTRA_FOLLOWER_ALERT_KEY = "app.rangemo.follower_alert_key"
        internal const val EXTRA_LOOPING = "app.rangemo.alert_looping"
        private val LEGACY_CHANNELS = listOf(
            "urgent_low",
            "urgent_low_v2",
            "low",
            "very_high",
            "high",
            "high_v2",
            "in_range",
        )
        const val CHANNEL_URGENT = "urgent_low_v3"
        const val CHANNEL_LOW = "low_v2"
        const val CHANNEL_VERY_HIGH = "very_high_v2"
        const val CHANNEL_HIGH = "high_v3"
        const val CHANNEL_SILENT_ALERTS = "alerts_silent"
        const val CHANNEL_IN_RANGE = "in_range_v2"

        /**
         * Stable resource URI by type and entry name (never the compiled integer
         * `R.raw.*` ID, which can shift across app updates and break persisted
         * notification channels).
         */
        internal fun rawSoundUri(context: Context, @RawRes resId: Int): Uri =
            Uri.parse(
                "${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/" +
                    "${context.resources.getResourceTypeName(resId)}/${context.resources.getResourceEntryName(resId)}",
            )

        /** Bundled alarm tone for [channelId], used as a fallback if a channel's persisted sound URI fails to play. */
        internal fun defaultAlarmSoundUri(context: Context, channelId: String): Uri? = when (channelId) {
            CHANNEL_URGENT -> rawSoundUri(context, R.raw.alert_urgent_low)
            CHANNEL_LOW -> rawSoundUri(context, R.raw.alert_low)
            CHANNEL_VERY_HIGH -> rawSoundUri(context, R.raw.alert_very_high)
            CHANNEL_HIGH -> rawSoundUri(context, R.raw.alert_high)
            else -> null
        }

        /** e.g. "15 min", "1 h 15 min". */
        fun duration(minutes: Long): String =
            if (minutes < 60) "$minutes min" else "${minutes / 60} h" + (minutes % 60).let { if (it > 0) " $it min" else "" }
        private const val ICON_PX = 128
        const val STALE_MILLIS = 15 * 60_000L

        /**
         * Whether the user has turned Rangemo's alerts channel below Default
         * (no sound) or off, so alerts, signal loss included, would go unheard.
         */
        fun alertsSilenced(context: Context): Boolean {
            val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_ALERTS)
            return channel != null && channel.importance < NotificationManager.IMPORTANCE_DEFAULT
        }

        /**
         * Whether the user has turned Rangemo's urgent low channel below Default
         * (no sound) or off, so urgent low alarms would go unheard.
         */
        fun urgentLowSilenced(context: Context): Boolean {
            val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_URGENT)
            return channel != null && channel.importance < NotificationManager.IMPORTANCE_DEFAULT
        }

        /**
         * Whether the user has turned Rangemo's low channel below Default
         * (no sound) or off, so low alarms would go unheard.
         */
        fun lowSilenced(context: Context): Boolean {
            val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_LOW)
            return channel != null && channel.importance < NotificationManager.IMPORTANCE_DEFAULT
        }

        /**
         * Whether the user has turned Rangemo's very high channel below Default
         * (no sound) or off, so very high alarms would go unheard.
         */
        fun veryHighSilenced(context: Context): Boolean {
            val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_VERY_HIGH)
            return channel != null && channel.importance < NotificationManager.IMPORTANCE_DEFAULT
        }

        /** Android 16 Live Update status chips show text in full up to 7 characters. */
        const val MAX_CHIP_LENGTH = 7

        /**
         * Live Update status bar chip text: the value (with any sensor bound sign)
         * without units, capped at [MAX_CHIP_LENGTH] characters so Android shows
         * the full text in the status bar pill (SPEC.md §4.3).
         */
        fun chipText(reading: Reading, unit: GlucoseUnit): String {
            val text = unit.reading(reading)
            return if (text.length <= MAX_CHIP_LENGTH) text else text.take(MAX_CHIP_LENGTH - 1) + "…"
        }

        /** The Live Update bar runs from 2 to 14 mmol/L in tenths. */
        const val SCALE_MAX = 120
        fun scale(mmol: Double): Int = ((mmol - 2.0) * 10).toInt().coerceIn(0, SCALE_MAX)
    }
}
