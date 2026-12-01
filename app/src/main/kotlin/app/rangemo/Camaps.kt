package app.rangemo

import app.rangemo.core.CamapsGoal
import app.rangemo.core.RangemoLog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast

/**
 * Opens CamAPS FX. Rangemo never doses: every bolus, Boost and Ease-off is set
 * and confirmed in CamAPS FX (SPEC.md §2, D2).
 */
object Camaps {
    private val packages = listOf(
        "com.camdiab.fx_alert.mmoll",
        "com.camdiab.fx_alert.mgdl",
        "com.camdiab.fx_alert.hx.mmoll",
        "com.camdiab.fx_alert.hx.mgdl",
    )

    fun open(context: Context, seenPackage: String?): Boolean {
        val candidates = listOfNotNull(seenPackage) + packages
        val intent = candidates.firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) }
        if (intent == null) {
            RangemoLog.warning("camaps: not installed, or not visible to Rangemo")
            Toast.makeText(context, "CamAPS FX isn't installed", Toast.LENGTH_SHORT).show()
            return false
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        RangemoLog.event("camaps: opened %s", intent.`package`)
        return true
    }

    private fun resolvedPackage(context: Context, seenPackage: String?): String =
        seenPackage
            ?: packages.firstOrNull { context.packageManager.getLaunchIntentForPackage(it) != null }
            ?: packages.first()

    /**
     * Opens CamAPS FX's app-level Android notification settings (where all its
     * channels can be silenced or re-enabled; SPEC.md §1).
     */
    fun openNotificationSettings(context: Context, seenPackage: String?) {
        val target = resolvedPackage(context, seenPackage)
        RangemoLog.event("camaps: opening app notification settings for %s", target)
        try {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, target)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "camaps: no app notification settings page")
            Toast.makeText(context, "Couldn't open CamAPS FX's notification settings.", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Opens the settings for CamAPS FX's notification channel [channelId], or
     * its app notification settings if the channel page won't open.
     */
    fun openChannelSettings(context: Context, pkg: String?, channelId: String?) {
        val target = resolvedPackage(context, pkg)
        RangemoLog.event("camaps: opening channel settings for %s channel %s", target, channelId)
        val channel = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, target)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(channel)
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "camaps: no channel settings page; opening app notification settings")
            openNotificationSettings(context, target)
        }
    }

    /**
     * Copies [grams] so it can be pasted into CamAPS FX's meal entry, then opens
     * it. With CamAPS FX shortcuts on, Rangemo also types them in (SPEC.md §4.6); the
     * copy stays as the fallback.
     */
    fun openForMeal(context: Context, seenPackage: String?, grams: Int) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Carbs", grams.toString()))
        RangemoLog.event("camaps: meal %s g copied", grams)
        val shortcuts = CamapsShortcuts.enabled(context)
        val started = shortcuts && CamapsShortcuts.begin(context, CamapsGoal.Meal(grams))
        if (open(context, seenPackage)) {
            val text = when {
                started -> "Entering $grams g in CamAPS FX…"
                shortcuts -> "A meal was entered under a minute ago, so Rangemo won't enter this one. $grams g is copied."
                else -> "$grams g copied. Enter it in CamAPS FX."
            }
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        } else {
            if (started) CamapsShortcuts.pending?.let { CamapsShortcuts.forget(context, it) }
            CamapsShortcuts.clear()
        }
    }

    /**
     * The Other button: opens CamAPS FX and, with shortcuts on, its meal entry,
     * for the user to type the grams (SPEC.md §4.6). Nothing is typed, so no
     * repeat guard applies.
     */
    fun openForMealEntry(context: Context, seenPackage: String?) {
        val shortcuts = CamapsShortcuts.enabled(context)
        if (shortcuts) CamapsShortcuts.start(CamapsGoal.MealEntry)
        if (!open(context, seenPackage)) CamapsShortcuts.clear()
    }

    /**
     * Opens CamAPS FX and, with shortcuts on, its [mode] (Boost or Ease-off)
     * dialog, for the user to set and confirm there (SPEC.md §4.6).
     */
    fun openForMode(context: Context, seenPackage: String?, mode: CamapsGoal.Mode) {
        val shortcuts = CamapsShortcuts.enabled(context)
        val started = shortcuts && CamapsShortcuts.begin(context, mode)
        if (!open(context, seenPackage)) {
            if (started) CamapsShortcuts.pending?.let { CamapsShortcuts.forget(context, it) }
            CamapsShortcuts.clear()
        } else if (shortcuts && !started) {
            Toast.makeText(context, "${mode.name} was opened under a minute ago. Opening CamAPS FX only.", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Opens CamAPS FX's Add meal → [kind] screen (Hypoglycaemia treatment,
     * Slowly absorbed meal, or Meal or snack), optionally copying and prefilling
     * [grams] without ever confirming (SPEC.md §4.6).
     */
    fun openForAddMeal(
        context: Context,
        seenPackage: String?,
        kind: app.rangemo.core.AddMealKind,
        grams: Int? = null,
    ) {
        if (grams != null) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Carbs", grams.toString()))
            RangemoLog.event("camaps: %s %s g copied", kind.label, grams)
        }
        val shortcuts = CamapsShortcuts.enabled(context)
        val goal = CamapsGoal.AddMeal(kind, grams)
        val started = when {
            !shortcuts -> false
            grams != null -> CamapsShortcuts.begin(context, goal)
            else -> {
                CamapsShortcuts.start(goal)
                true
            }
        }
        if (open(context, seenPackage)) {
            val text = when {
                grams != null && started -> "Opening ${kind.label} ($grams g) in CamAPS FX…"
                grams != null && shortcuts -> "${kind.label} was entered under a minute ago. $grams g is copied."
                grams != null -> "$grams g copied. Enter it under Add meal → ${kind.label} in CamAPS FX."
                else -> "Open Add meal → ${kind.label} in CamAPS FX."
            }
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        } else {
            if (started) CamapsShortcuts.pending?.let { CamapsShortcuts.forget(context, it) }
            CamapsShortcuts.clear()
        }
    }

    /**
     * Opens CamAPS FX to read its Information (`i`) dialog (IOB, infusion rate,
     * reservoir, battery, last bolus). Read-only: never modifies any setting or dose.
     */
    fun openForReadInfo(context: Context, seenPackage: String?): Boolean {
        if (CamapsShortcuts.enabled(context)) {
            CamapsShortcuts.start(CamapsGoal.ReadInfo)
        }
        val opened = open(context, seenPackage)
        if (!opened) {
            CamapsShortcuts.clear()
        }
        return opened
    }
}
