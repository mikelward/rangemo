package app.rangemo

import app.rangemo.core.RangemoLog
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.rangemo.core.CamapsParser
import app.rangemo.core.DeliveryApp
import app.rangemo.core.ReservationApp

/** Reads CamAPS FX's notifications as the system posts them (SPEC.md §3). */
class CamapsListener : NotificationListenerService() {

    override fun onListenerConnected() {
        RangemoLog.event("listener: connected")
        repository.setListenerConnected(true)
        try {
            activeNotifications?.forEach(::handle)
        } catch (e: SecurityException) {
            RangemoLog.failure(e, "listener: couldn't read active notifications on connect")
        }
    }

    override fun onListenerDisconnected() {
        RangemoLog.warning("listener: disconnected; asking to rebind")
        repository.setListenerConnected(false)
        requestRebind(ComponentName(this, CamapsListener::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = handle(sbn)

    /**
     * The user changed a channel's settings (minimized CamAPS FX's, say): pick
     * up its new importance now, rather than at CamAPS FX's next post.
     */
    override fun onNotificationRankingUpdate(rankingMap: RankingMap) {
        val channel = repository.state.value.camapsChannelId ?: return
        val camaps = try {
            activeNotifications?.firstOrNull {
                it.packageName.startsWith(CamapsParser.PACKAGE_PREFIX) && it.notification.channelId == channel
            }
        } catch (e: SecurityException) {
            RangemoLog.failure(e, "listener: couldn't read active notifications on a ranking update")
            null
        } ?: return
        val importance = channelImportance(camaps, rankingMap) ?: return
        repository.onCamapsChannel(camaps.notification.channelId, importance)
    }

    /** How the user has set the posting channel, so Rangemo can suggest minimizing it. */
    private fun channelImportance(sbn: StatusBarNotification, rankings: RankingMap? = currentRanking): Int? {
        val ranking = Ranking()
        return if (rankings?.getRanking(sbn.key, ranking) == true) ranking.channel?.importance else null
    }

    private fun handle(sbn: StatusBarNotification) {
        if (repository.state.value.followerMode) return
        DeliveryApp.of(sbn.packageName)?.let { app ->
            try {
                val texts = NotificationDump.extrasTexts(sbn.notification)
                DeliveryPrompts.onNotification(this, app, texts, sbn.postTime, System.currentTimeMillis(), StatusNotifier(this))
            } catch (e: RuntimeException) {
                // A delivery app's post is only a hint; failing to read one costs a suggestion, nothing more.
                RangemoLog.failure(e, "listener: couldn't read a %s notification", app.label)
            }
            return
        }
        ReservationApp.of(sbn.packageName)?.let { app ->
            try {
                val texts = NotificationDump.extrasTexts(sbn.notification)
                DeliveryPrompts.onReservation(this, app, texts, sbn.postTime, System.currentTimeMillis(), StatusNotifier(this))
            } catch (e: RuntimeException) {
                // A reservation app's post is only a hint; failing to read one costs a suggestion, nothing more.
                RangemoLog.failure(e, "listener: couldn't read a %s notification", app.label)
            }
            return
        }
        if (!sbn.packageName.startsWith(CamapsParser.PACKAGE_PREFIX)) return
        try {
            val dump = NotificationDump.of(this, sbn, channelImportance(sbn))
            val status = CamapsParser.parse(dump.viewTexts) ?: CamapsParser.parse(dump.extrasTexts)
            if (status == null) {
                RangemoLog.event(
                    "listener: CamAPS post id %s channel %s not understood: views %s extras %s",
                    sbn.id, dump.channelId, dump.viewTexts, dump.extrasTexts,
                )
            } else {
                RangemoLog.event(
                    "listener: CamAPS post id %s channel %s importance %s: %s %s%s, auto mode %s",
                    sbn.id, dump.channelId, dump.channelImportance, status.bound?.symbol ?: "", status.mmol, status.unit.label,
                    status.autoMode,
                )
            }
            app.rangemo.core.CamapsBolusReader.parseNotification(dump.viewTexts + dump.extrasTexts, dump.postTime)
                ?.let { parsed -> CamapsShortcuts.bolusTracker.onNotification(parsed) }
                ?.let { observed -> repository.onCamapsBolusObserved(observed) }
            repository.onCamapsNotification(dump, status)
        } catch (e: RuntimeException) {
            // One unreadable post must not stop the next; the app shows the source as stale.
            RangemoLog.failure(e, "listener: couldn't read CamAPS FX notification id %s", sbn.id)
        }
    }
}
