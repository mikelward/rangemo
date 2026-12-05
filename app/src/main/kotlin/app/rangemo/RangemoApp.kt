package app.rangemo

import android.app.Application
import android.content.Context
import android.util.Log
import app.rangemo.core.RangemoLog
import app.rangemo.widget.WidgetUpdates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.mikelward.androidlog.DebugLog
import com.mikelward.androidlog.android.DebugFileSink
import com.mikelward.androidlog.android.LogcatSink
import com.mikelward.androidlog.android.ProcessExits

open class RangemoApp : Application() {
    lateinit var repository: GlucoseRepository
        private set

    private lateinit var _sharing: PrimarySyncManager
    open val sharing: PrimarySyncManager
        get() = _sharing

    private lateinit var _follower: FollowerSyncManager
    open val follower: FollowerSyncManager
        get() = _follower

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    open val updateChecker: UpdateChecker by lazy { createUpdateChecker() }

    /** The persisted debug log, for bug reports; null if it couldn't be set up. */
    var diagnosticSink: DebugFileSink? = null
        private set

    override fun onCreate() {
        super.onCreate()
        installDiagnosticLog()
        registerActivityLifecycleCallbacks(AppVisibility)
        FontSizePrefs.load(this)
        RangemoLog.pinnedEvent("app: started, version %s", BuildConfig.VERSION_NAME)
        val protector = createSecretProtector()
        val followerStore = FollowerStore(this, protector)
        val isFollower = followerStore.appMode() == AppMode.FOLLOWER
        val initialPerson = followerStore.loadFollower()?.personName?.ifBlank { null }
        _sharing = createSharing(SharingStore(this, protector))
        _sharing.retryPendingRevocation()
        val notifier = StatusNotifier(this)
        repository = GlucoseRepository(
            this,
            notifier,
            sharing = _sharing,
            initialFollowerMode = isFollower,
            initialFollowingName = initialPerson,
        )
        _follower = createFollower(followerStore, repository, notifier)
        logProcessExits()
        watchForWidgets()
        if (isFollower) {
            LauncherShortcuts.clear(this)
            followerStore.loadCachedSnapshot()?.let { cached ->
                repository.onFollowerSnapshot(cached, initialPerson)
            }
            _follower.pollNow()
        } else {
            watchSignal()
            LauncherShortcuts.publish(this, repository.state.value.mealPresets.grams)
            MealReminders.schedule(this)
            MealReminders.restoreSnooze(this)
            CalendarMealReminders.scan(this)
            CalendarMealReminders.watch(this)
            RestaurantReminders.restore(this)
            WeeklyReports.schedule(this)
            Recheck.restore(this, repository.state.value.treatments)
            ActiveModeExpiry.schedule(this, repository.state.value.activeMode)
        }
    }

    protected open fun createSecretProtector(): SecretProtector = KeystoreSecretProtector()

    protected open fun createSharing(store: SharingStore): PrimarySyncManager =
        PrimarySyncManager(this, store)

    protected open fun createFollower(
        store: FollowerStore,
        repository: GlucoseRepository,
        notifier: StatusNotifier,
    ): FollowerSyncManager = FollowerSyncManager(this, store, repository, notifier)

    /** Checks for a newer build on open (GitHub Releases in debug, Google Play in play; offline in release; SPEC.md §5). */
    protected open fun createUpdateChecker(): UpdateChecker = UpdateChecker(this, appScope)

    /**
     * Logcat plus the persisted file, before anything else runs, so a crash
     * anywhere after onCreate is captured. A failure to set up the log is
     * logged to logcat and swallowed: the log exists to diagnose the app, not
     * to take it down.
     */
    protected open fun installDiagnosticLog() {
        try {
            diagnosticSink = installDiagnosticSinks(RangemoLog, this)
        } catch (e: Exception) {
            // The debug log is what failed, so logcat is the only place left to say so.
            Log.w(TAG, "diagnostic log setup failed", e)
        }
    }

    /** Redraws placed widgets as readings arrive (WidgetUpdates). */
    protected open fun watchForWidgets() {
        appScope.launch {
            repository.state
                // statusTime too: a mode-only repost moves when the mode goes stale.
                .map {
                    listOf(
                        it.latest, it.trend, it.status?.autoMode, it.statusTime,
                        it.activeMode, it.unit, it.treatments, it.events, it.followerMode, it.followingName,
                        it.mealPresets,
                    )
                }
                .distinctUntilChanged()
                .collect { WidgetUpdates.onState(this@RangemoApp, repository.state.value) }
        }
    }

    /** Picks up the signal watch after a restart (the alarm doesn't survive a reboot). */
    protected open fun watchSignal() = SignalWatch.run(this)

    /** Redraws widgets now, e.g. once the disclaimer is accepted. */
    fun refreshWidgets() {
        appScope.launch { WidgetUpdates.onState(this@RangemoApp, repository.state.value) }
    }

    /** Why the previous processes ended (ANR, crash, update), off the main thread. */
    protected open fun logProcessExits() {
        Thread {
            try {
                ProcessExits.logRecent(this, RangemoLog)
            } catch (e: Exception) {
                RangemoLog.failure(e, "app: process exit collection failed")
            }
        }.start()
    }

    companion object {
        const val TAG = "Rangemo"
    }
}

/** Registers logcat and the persisted file on [log]; the file's rotation runs before this run's writes. */
internal fun installDiagnosticSinks(log: DebugLog, context: Context, installCrashHandler: Boolean = true): DebugFileSink {
    log.addSink(LogcatSink(RangemoApp.TAG), DebugLog.Destination.DEVICE)
    val fileSink = DebugFileSink(log, context)
    fileSink.start(installCrashHandler)
    log.addSink(fileSink, DebugLog.Destination.DEVICE)
    return fileSink
}

val Context.repository: GlucoseRepository
    get() = (applicationContext as RangemoApp).repository

val Context.sharing: PrimarySyncManager
    get() = (applicationContext as RangemoApp).sharing

val Context.follower: FollowerSyncManager
    get() = (applicationContext as RangemoApp).follower

val Context.updateChecker: UpdateChecker
    get() = (applicationContext as RangemoApp).updateChecker
