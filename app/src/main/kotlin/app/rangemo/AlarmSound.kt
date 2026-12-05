package app.rangemo

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import app.rangemo.core.AlertSoundConfig
import app.rangemo.core.AlertSoundTier
import app.rangemo.core.EscalationTier
import app.rangemo.core.RangemoLog

/**
 * Loops an unanswered alert's sound (SPEC.md §4.8, §4.18). Android stops a
 * notification's own sound for good when another notification plays one, so
 * while an Urgent low, Low, Very high or Stuck high alert is showing, Rangemo
 * plays its channel's sound itself, looping with the channel's own audio
 * settings, until it's answered (Treated, Ease-off, Boost, Bolus, OK), swiped
 * away or expires.
 *
 * It runs as a foreground service of type `systemExempted`, which Android
 * allows apps holding the exact-alarm permission to use to keep an alarm
 * going. Without that permission it doesn't start, and [AlarmRepeat]'s
 * re-posts are what keep the alarm sounding.
 */
object AlarmSound {
    /**
     * The alarms that loop, most urgent first: with more than one showing, the
     * first is the one heard. Real alarms always come before their tests.
     */
    val ALARM_IDS = listOf(
        StatusNotifier.ID_URGENT, StatusNotifier.ID_VERY_HIGH, StatusNotifier.ID_LOW, StatusNotifier.ID_HIGH,
        StatusNotifier.ID_FOLLOWER_URGENT, StatusNotifier.ID_FOLLOWER_VERY_HIGH,
        StatusNotifier.ID_FOLLOWER_LOW, StatusNotifier.ID_FOLLOWER_HIGH,
        StatusNotifier.ID_URGENT_TEST, StatusNotifier.ID_VERY_HIGH_TEST, StatusNotifier.ID_LOW_TEST,
        StatusNotifier.ID_HIGH_TEST,
    )

    internal const val ACTION_DISMISSED = "app.rangemo.ALARM_SOUND_DISMISSED"

    /** Whether the service is looping a sound now. */
    @Volatile var playing = false
        internal set

    /** Starts (or keeps) the loop; returns whether the service could be started. */
    fun start(context: Context): Boolean {
        if (!Alarms.exactAllowed(context)) {
            RangemoLog.event("alarm sound: exact alarms not allowed; relying on repeats")
            return false
        }
        return try {
            context.startForegroundService(Intent(context, AlarmSoundService::class.java))
            true
        } catch (e: IllegalStateException) {
            // Android may refuse a foreground service started from the background; the repeat
            // alarm, which Android does let start one, tries again within 30 seconds.
            RangemoLog.failure(e, "alarm sound: couldn't start the service")
            false
        } catch (e: SecurityException) {
            RangemoLog.failure(e, "alarm sound: not allowed to start the service")
            false
        }
    }

    internal fun tierForNotificationId(id: Int): AlertSoundTier? = when (id) {
        StatusNotifier.ID_URGENT, StatusNotifier.ID_FOLLOWER_URGENT, StatusNotifier.ID_URGENT_TEST -> AlertSoundTier.URGENT_LOW
        StatusNotifier.ID_LOW, StatusNotifier.ID_FOLLOWER_LOW, StatusNotifier.ID_LOW_TEST -> AlertSoundTier.LOW
        StatusNotifier.ID_VERY_HIGH, StatusNotifier.ID_FOLLOWER_VERY_HIGH, StatusNotifier.ID_VERY_HIGH_TEST -> AlertSoundTier.VERY_HIGH
        StatusNotifier.ID_HIGH, StatusNotifier.ID_FOLLOWER_HIGH, StatusNotifier.ID_HIGH_TEST -> AlertSoundTier.HIGH
        else -> null
    }

    internal fun isLooping(context: Context, sbn: android.service.notification.StatusBarNotification): Boolean {
        val config = AlertSoundPrefs.load(context)
        if (!config.soundsEnabled) return false
        val tier = tierForNotificationId(sbn.id)
        if (tier != null && tier !in config.loopingTiers) return false
        return sbn.notification.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, true)
    }

    /** Stops the service immediately when no looping alarm notification remains active. */
    fun stopIfIdle(context: Context) {
        val active = context.getSystemService(NotificationManager::class.java).activeNotifications
        if (ALARM_IDS.none { id -> active.any { it.id == id && isLooping(context, it) } }) {
            context.stopService(Intent(context, AlarmSoundService::class.java))
        }
    }

    /**
     * Plays [uri] on the alarm stream again and again with [LOOP_GAP_MILLIS] of silence
     * between, calling the third argument if it fails while playing (e.g. the media server
     * died); replaced in tests.
     */
    internal var player: (Context, Uri, AudioAttributes, () -> Unit) -> AutoCloseable? = { context, uri, audio, onError ->
        val player = MediaPlayer()
        val loop: AutoCloseable
        try {
            player.setOnErrorListener { _, what, extra ->
                RangemoLog.warning("alarm sound: player failed (%s, %s)", what, extra)
                onError()
                true
            }
            player.setAudioAttributes(audio)
            player.setDataSource(context, uri)
            player.prepare()
            loop = loopWithGap(player, Handler(Looper.getMainLooper()), onError) { gapMillis(context) }
            player.start()
        } catch (e: Exception) {
            // Set-up failed: free what was allocated, then let the caller log and fall back.
            player.release()
            throw e
        }
        loop
    }

    /**
     * The silence between plays now (SPEC.md §4.8): [OPEN_GAP_MILLIS] while Rangemo is open on
     * an unlocked screen, where the user is already looking at it, and [LOOP_GAP_MILLIS]
     * otherwise, so leaving the app or locking the phone brings back the usual pace.
     */
    fun gapMillis(context: Context): Long {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
        val watching = AppVisibility.visible && power?.isInteractive == true && keyguard?.isKeyguardLocked != true
        return if (watching) OPEN_GAP_MILLIS else LOOP_GAP_MILLIS
    }

    /**
     * Plays [player] again once [gapMillis] has passed since it last finished, until the
     * returned handle is closed, which stops and frees it. The gap is checked every
     * [GAP_CHECK_MILLIS], so it shortens as soon as the user leaves the app. A gap of
     * silence makes a repeating alarm easier to bear without letting it stop.
     */
    internal fun loopWithGap(
        player: MediaPlayer,
        handler: Handler,
        onError: () -> Unit,
        gapMillis: () -> Long = { LOOP_GAP_MILLIS },
    ): AutoCloseable {
        var closed = false
        var finishedAt = 0L
        lateinit var tick: Runnable
        tick = Runnable {
            if (closed) return@Runnable
            if (android.os.SystemClock.uptimeMillis() - finishedAt < gapMillis()) {
                handler.postDelayed(tick, GAP_CHECK_MILLIS)
                return@Runnable
            }
            try {
                player.seekTo(0)
                player.start()
            } catch (e: IllegalStateException) {
                RangemoLog.failure(e, "alarm sound: couldn't play again after the gap")
                onError()
            }
        }
        player.isLooping = false
        player.setOnCompletionListener {
            if (closed) return@setOnCompletionListener
            finishedAt = android.os.SystemClock.uptimeMillis()
            handler.postDelayed(tick, minOf(GAP_CHECK_MILLIS, gapMillis()))
        }
        return AutoCloseable {
            closed = true
            handler.removeCallbacks(tick)
            release(player)
        }
    }

    /** Stops and frees [player], even if it's in the error state, where stop() isn't allowed. */
    internal fun release(player: MediaPlayer) {
        try {
            player.stop()
        } catch (e: IllegalStateException) {
            // Expected after an error; releasing still frees it.
            RangemoLog.failure(e, "alarm sound: player couldn't stop; releasing it")
        } finally {
            player.release()
        }
    }

    val ALARM_AUDIO: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** Silence between plays of a looping alarm's sound (maintainer, 2026-12-04; to become a setting). */
    const val LOOP_GAP_MILLIS = 5_000L

    /** Silence between plays while Rangemo is open on an unlocked screen (maintainer, 2026-12-05). */
    const val OPEN_GAP_MILLIS = 60_000L

    /** How often a silent gap checks whether it should end sooner, e.g. the user left the app. */
    const val GAP_CHECK_MILLIS = 500L

    /** How often the service checks the alarm is still showing. */
    const val CHECK_MILLIS = 1_000L

    /** How long each check keeps the CPU awake: a few checks, so one late check doesn't let it sleep. */
    const val WAKE_MILLIS = 10 * CHECK_MILLIS
}

/**
 * Handles swiping away the "Alarm sounding" foreground notification (Android 14+ lets users
 * swipe ongoing notifications): routes the swipe to the currently sounding alarm so swiping
 * "Alarm sounding" snoozes/dismisses it instead of leaving it blaring.
 */
class AlarmSoundDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmSound.ACTION_DISMISSED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val active = manager.activeNotifications
        val shown = AlarmSound.ALARM_IDS.firstNotNullOfOrNull { id ->
            active.firstOrNull { it.id == id && AlarmSound.isLooping(context, it) }
        } ?: return
        when (shown.id) {
            StatusNotifier.ID_URGENT, StatusNotifier.ID_LOW, StatusNotifier.ID_VERY_HIGH, StatusNotifier.ID_HIGH -> {
                RangemoLog.event("alarm sound: swiped; forwarding to alert %s", shown.id)
                context.repository.onAlertSwiped(shown.id)
            }
            StatusNotifier.ID_URGENT_TEST, StatusNotifier.ID_LOW_TEST, StatusNotifier.ID_VERY_HIGH_TEST, StatusNotifier.ID_HIGH_TEST -> {
                RangemoLog.event("alarm sound: swiped; stopping test alert %s", shown.id)
                StatusNotifier(context).cancel(shown.id)
            }
            in StatusNotifier.FOLLOWER_ALARM_IDS -> {
                val key = shown.notification.extras.getString(StatusNotifier.EXTRA_FOLLOWER_ALERT_KEY) ?: return
                val parts = key.split(':')
                val tier = parts.getOrNull(0)?.let { name -> EscalationTier.entries.firstOrNull { it.name == name } } ?: return
                val since = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L } ?: return
                RangemoLog.event("alarm sound: swiped; dismissing follower escalation %s", tier)
                context.follower.dismissEscalation(tier, since)
            }
        }
    }
}

class AlarmSoundService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var playing: AutoCloseable? = null
    /** The channel, sound and audio settings the player was started with. */
    private var playingKey: Triple<String, Uri?, AudioAttributes>? = null
    private val check = Runnable { update() }
    /** Keeps the CPU awake while an alarm shows, so the sound and its checks run with the screen off. */
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rangemo:alarm_sound")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val openApp = PendingIntent.getActivity(
            this, 251,
            Intent(this, FollowerOpenActivity::class.java)
                .putExtra(FollowerSyncManager.EXTRA_DISMISS_ACTIVE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val dismissed = PendingIntent.getBroadcast(
            this, 250,
            Intent(this, AlarmSoundDismissReceiver::class.java).setAction(AlarmSound.ACTION_DISMISSED),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        try {
            startForeground(
                StatusNotifier.ID_ALARM_SOUND,
                Notification.Builder(this, StatusNotifier.CHANNEL_ALARM_SOUND)
                    .setSmallIcon(R.drawable.ic_trend_flat)
                    .setContentTitle(getString(R.string.alarm_sound_sounding))
                    .setOngoing(true)
                    .setContentIntent(openApp)
                    .setDeleteIntent(dismissed)
                    .build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
            )
        } catch (e: RuntimeException) {
            // Not allowed (e.g. exact alarms revoked): the repeats keep the alarm sounding.
            RangemoLog.failure(e, "alarm sound: couldn't run in the foreground; stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        RangemoLog.event("alarm sound: started")
        handler.removeCallbacks(check)
        update()
        return START_NOT_STICKY
    }

    /** Plays the showing alarm's sound, switches if another replaced it, and stops once none is left. */
    private fun update() {
        val manager = getSystemService(NotificationManager::class.java)
        val active = manager.activeNotifications
        val shown = AlarmSound.ALARM_IDS.firstNotNullOfOrNull { id ->
            active.firstOrNull { it.id == id && AlarmSound.isLooping(this, it) }
        }
        if (shown == null) {
            RangemoLog.event("alarm sound: no alarm showing; stopping")
            stopSelf()
            return
        }
        // Renewed on every check; times out on its own if the checks ever stop.
        wakeLock.acquire(AlarmSound.WAKE_MILLIS)
        val channel = shown.notification.channelId
        // The channel's sound as the user set it, read on every check so a change while it
        // sounds takes effect: none if they made it silent, by removing its sound or lowering
        // its importance below Default. Its own audio (alarm usage) as their settings have it.
        val settings = manager.getNotificationChannel(channel)
        val sound = settings?.sound?.takeIf { settings.importance >= NotificationManager.IMPORTANCE_DEFAULT }
        val audio = settings?.audioAttributes ?: AlarmSound.ALARM_AUDIO
        val wanted = Triple(channel, sound, audio)
        if (wanted != playingKey) {
            stopPlaying()
            playingKey = wanted
            val candidates = soundCandidates(channel, sound)
            var usedFallback = false
            var started: AutoCloseable? = null
            for ((index, candidate) in candidates.withIndex()) {
                try {
                    started = AlarmSound.player(this, candidate, audio) { handler.post { playerFailed() } }
                    usedFallback = index > 0
                    break
                } catch (e: Exception) {
                    if (index < candidates.lastIndex) {
                        RangemoLog.failure(e, "alarm sound: couldn't play %s sound; trying fallback", channel)
                    } else {
                        RangemoLog.failure(e, "alarm sound: couldn't play the %s sound; retrying at the next check", channel)
                    }
                }
            }
            playing = started
            if (candidates.isNotEmpty() && playing == null) playingKey = null
            AlarmSound.playing = playing != null
            RangemoLog.event(
                "alarm sound: %s for %s",
                when {
                    playing == null -> "silent"
                    usedFallback -> "looping fallback"
                    else -> "looping"
                },
                channel,
            )
        }
        handler.postDelayed(check, AlarmSound.CHECK_MILLIS)
    }

    private fun soundCandidates(channel: String, configured: Uri?): List<Uri> {
        if (configured == null) return emptyList()
        return listOfNotNull(
            configured,
            StatusNotifier.defaultAlarmSoundUri(this, channel),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
        ).distinct()
    }

    /** The player broke mid-alarm: drop it, so the next check starts a new one and the repeats sound meanwhile. */
    private fun playerFailed() {
        stopPlaying()
        playingKey = null
    }

    private fun stopPlaying() {
        try {
            playing?.close()
        } catch (e: Exception) {
            RangemoLog.failure(e, "alarm sound: couldn't stop the player")
        }
        playing = null
        AlarmSound.playing = false
    }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        stopPlaying()
        if (wakeLock.isHeld) wakeLock.release()
        RangemoLog.event("alarm sound: ended")
        super.onDestroy()
    }
}

/** Persists user-configured alert sound and looping preferences (SPEC.md §4.15). */
object AlertSoundPrefs {
    private const val PREFS = "alert_sounds"
    private const val KEY_SOUNDS_ENABLED = "sounds_enabled"
    private const val KEY_LOOPING_TIERS = "looping_tiers"

    fun load(context: Context): AlertSoundConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_SOUNDS_ENABLED, true)
        val raw = if (prefs.contains(KEY_LOOPING_TIERS)) prefs.getString(KEY_LOOPING_TIERS, "") else null
        return AlertSoundConfig(enabled, AlertSoundConfig.decodeLooping(raw))
    }

    fun save(context: Context, config: AlertSoundConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SOUNDS_ENABLED, config.soundsEnabled)
            .putString(KEY_LOOPING_TIERS, config.encodeLooping())
            .apply()
    }
}
