package app.steadmo

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import app.steadmo.core.SteadmoLog

/**
 * Loops an unanswered alert's sound (SPEC.md §4.8, §4.18). Android stops a
 * notification's own sound for good when another notification plays one, so
 * while an Urgent low, Low, Very high or Stuck high alert is showing, Steadmo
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
    /** The alarms that loop, and their test versions. */
    val ALARM_IDS = listOf(
        StatusNotifier.ID_URGENT, StatusNotifier.ID_LOW, StatusNotifier.ID_VERY_HIGH, StatusNotifier.ID_HIGH,
        StatusNotifier.ID_URGENT_TEST, StatusNotifier.ID_LOW_TEST, StatusNotifier.ID_VERY_HIGH_TEST,
        StatusNotifier.ID_HIGH_TEST,
    )

    /** Whether the service is looping a sound now. */
    @Volatile var playing = false
        internal set

    /** Starts (or keeps) the loop; returns whether the service could be started. */
    fun start(context: Context): Boolean {
        if (!Alarms.exactAllowed(context)) {
            SteadmoLog.event("alarm sound: exact alarms not allowed; relying on repeats")
            return false
        }
        return try {
            context.startForegroundService(Intent(context, AlarmSoundService::class.java))
            true
        } catch (e: IllegalStateException) {
            // Android may refuse a foreground service started from the background; the repeat
            // alarm, which Android does let start one, tries again within 30 seconds.
            SteadmoLog.failure(e, "alarm sound: couldn't start the service")
            false
        } catch (e: SecurityException) {
            SteadmoLog.failure(e, "alarm sound: not allowed to start the service")
            false
        }
    }

    /**
     * Plays [uri] looping on the alarm stream, calling the third argument if it
     * fails while playing (e.g. the media server died); replaced in tests.
     */
    internal var player: (Context, Uri, AudioAttributes, () -> Unit) -> AutoCloseable? = { context, uri, audio, onError ->
        val player = MediaPlayer()
        try {
            player.setOnErrorListener { _, what, extra ->
                SteadmoLog.warning("alarm sound: player failed (%s, %s)", what, extra)
                onError()
                true
            }
            player.setAudioAttributes(audio)
            player.setDataSource(context, uri)
            player.isLooping = true
            player.prepare()
            player.start()
        } catch (e: Exception) {
            // Set-up failed: free what was allocated, then let the caller log and fall back.
            player.release()
            throw e
        }
        AutoCloseable { release(player) }
    }

    /** Stops and frees [player], even if it's in the error state, where stop() isn't allowed. */
    internal fun release(player: MediaPlayer) {
        try {
            player.stop()
        } catch (e: IllegalStateException) {
            // Expected after an error; releasing still frees it.
            SteadmoLog.verbose("alarm sound: player couldn't stop (%s); releasing", e.message)
        } finally {
            player.release()
        }
    }

    val ALARM_AUDIO: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** How often the service checks the alarm is still showing. */
    const val CHECK_MILLIS = 1_000L
}

class AlarmSoundService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var playing: AutoCloseable? = null
    private var playingChannel: String? = null
    private val check = Runnable { update() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(
                StatusNotifier.ID_ALARM_SOUND,
                Notification.Builder(this, StatusNotifier.CHANNEL_ALARM_SOUND)
                    .setSmallIcon(R.drawable.ic_trend_flat)
                    .setContentTitle(getString(R.string.alarm_sound_sounding))
                    .setOngoing(true)
                    .build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
            )
        } catch (e: RuntimeException) {
            // Not allowed (e.g. exact alarms revoked): the repeats keep the alarm sounding.
            SteadmoLog.failure(e, "alarm sound: couldn't run in the foreground; stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        SteadmoLog.event("alarm sound: started")
        handler.removeCallbacks(check)
        update()
        return START_NOT_STICKY
    }

    /** Plays the showing alarm's sound, switches if another replaced it, and stops once none is left. */
    private fun update() {
        val manager = getSystemService(NotificationManager::class.java)
        val shown = manager.activeNotifications.firstOrNull { it.id in AlarmSound.ALARM_IDS }
        if (shown == null) {
            SteadmoLog.event("alarm sound: no alarm showing; stopping")
            stopSelf()
            return
        }
        val channel = shown.notification.channelId
        if (channel != playingChannel) {
            stopPlaying()
            playingChannel = channel
            // The channel's sound as the user set it; none if they made it silent, by
            // removing its sound or lowering its importance below Default.
            val settings = manager.getNotificationChannel(channel)
            val sound = settings?.sound?.takeIf { settings.importance >= NotificationManager.IMPORTANCE_DEFAULT }
            playing = try {
                // The channel's own audio (alarm usage), as the user's channel settings have it.
                val audio = settings?.audioAttributes ?: AlarmSound.ALARM_AUDIO
                sound?.let { AlarmSound.player(this, it, audio) { handler.post { playerFailed() } } }
            } catch (e: Exception) {
                SteadmoLog.failure(e, "alarm sound: couldn't play the %s sound", channel)
                null
            }
            AlarmSound.playing = playing != null
            SteadmoLog.event("alarm sound: %s for %s", if (playing != null) "looping" else "silent", channel)
        }
        handler.postDelayed(check, AlarmSound.CHECK_MILLIS)
    }

    /** The player broke mid-alarm: drop it, so the next check starts a new one and the repeats sound meanwhile. */
    private fun playerFailed() {
        stopPlaying()
        playingChannel = null
    }

    private fun stopPlaying() {
        try {
            playing?.close()
        } catch (e: Exception) {
            SteadmoLog.failure(e, "alarm sound: couldn't stop the player")
        }
        playing = null
        AlarmSound.playing = false
    }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        stopPlaying()
        SteadmoLog.event("alarm sound: ended")
        super.onDestroy()
    }
}
