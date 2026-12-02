package app.rangemo

import android.app.Activity
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Release builds stay offline (SPEC.md §5): no update check runs and no menu item is shown. */
@Suppress("UNUSED_PARAMETER")
open class UpdateChecker(context: Context, scope: CoroutineScope) {
    open val updateAvailable: StateFlow<Boolean> = MutableStateFlow(false)
    open val alwaysShowMenuItem: Boolean get() = false
    open fun onAppOpen() = Unit
    open fun skipNextOpen() = Unit
    open fun check() = Unit
    open fun openUpdate(activity: Activity) = Unit
}
