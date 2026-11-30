package app.rangemo

import app.rangemo.core.RangemoLog

/**
 * The Application under Robolectric: the debug log records, but without the
 * file sink's crash handler (which would replace the test runner's) and
 * without the binder calls for process exits.
 */
class TestRangemoApp : RangemoApp() {
    var testUpdateChecker: UpdateChecker? = null
    var testSharing: PrimarySyncManager? = null
    var testFollower: FollowerSyncManager? = null

    override val updateChecker: UpdateChecker
        get() = testUpdateChecker ?: super.updateChecker

    override val sharing: PrimarySyncManager
        get() = testSharing ?: super.sharing

    override val follower: FollowerSyncManager
        get() = testFollower ?: super.follower

    override fun installDiagnosticLog() {
        RangemoLog.clearSinks()
    }

    override fun logProcessExits() = Unit

    override fun createUpdateChecker(): UpdateChecker = object : UpdateChecker(appScope) {
        override fun check() = Unit
    }

    override fun createSecretProtector(): SecretProtector = InMemorySecretProtector()
}
