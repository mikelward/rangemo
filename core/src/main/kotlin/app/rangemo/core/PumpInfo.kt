package app.rangemo.core

import java.util.Locale
import kotlin.math.roundToInt

/** Severity for a factual pump-info callout shown on Treat or Follower screens. */
enum class PumpCalloutSeverity { INFO, WARN }

/** One short, factual callout derived from CamAPS FX's Information dialog (never a dosing order). */
data class PumpCallout(
    val text: String,
    val severity: PumpCalloutSeverity = PumpCalloutSeverity.INFO,
)

/**
 * Snapshot parsed from CamAPS FX's Information (`i`) dialog on-device.
 * Always carries [capturedAt] so stale snapshots fade out or disappear.
 */
data class PumpInfoSnapshot(
    val capturedAt: Long,
    val activeInsulinUnits: Double? = null,
    val infusionRateUnitsPerHour: Double? = null,
    val reservoirUnits: Int? = null,
    val batteryPercent: Int? = null,
    val lastBolusUnits: Double? = null,
    val lastBolusAgo: String? = null,
    val lastBolusMinutesAgo: Int? = null,
    val pumpConnectMinutesAgo: Int? = null,
    val targetMmol: Double? = null,
    val insulinTodayUnits: Double? = null,
    val insulinYesterdayUnits: Double? = null,
) {
    fun isFresh(now: Long, staleMillis: Long = PumpInfo.STALE_MILLIS): Boolean =
        now - capturedAt in 0..staleMillis

    /** True when all parsed pump values match [other], ignoring [capturedAt]. */
    fun sameValuesAs(other: PumpInfoSnapshot): Boolean = copy(capturedAt = 0L) == other.copy(capturedAt = 0L)

    /** Pump connection age adjusted for time elapsed since [capturedAt]. */
    fun effectivePumpConnectMinutesAgo(now: Long): Int? {
        val base = pumpConnectMinutesAgo ?: return null
        val elapsedMinutes = ((now - capturedAt).coerceAtLeast(0L) / 60_000L).toInt()
        return base + elapsedMinutes
    }

    /** Last bolus age adjusted for time elapsed since [capturedAt]. */
    fun effectiveLastBolusAgo(now: Long): String? {
        val base = lastBolusMinutesAgo ?: lastBolusAgo?.let(PumpInfo::parseMinutesAgo)
        if (base == null) return lastBolusAgo
        val elapsedMinutes = ((now - capturedAt).coerceAtLeast(0L) / 60_000L).toInt()
        return PumpInfo.formatMinutesAgo(base + elapsedMinutes)
    }
}

/**
 * Pure-Kotlin parser and factual callout rules for CamAPS FX's Information (`i`) dialog.
 * Never calculates or prescribes insulin doses.
 */
object PumpInfo {
    const val STALE_MILLIS = 10 * 60_000L
    const val ACTIVE_INSULIN_NOTE_UNITS = 0.5
    const val ELEVATED_INFUSION_RATE_U_PER_H = 1.0
    const val LOW_RESERVOIR_UNITS = 20
    const val LOW_BATTERY_PERCENT = 20
    const val STALE_PUMP_CONNECT_MINUTES = 20

    private val activeInsulinRe = Regex("""active\s+insulin\s*:\s*([0-9]+(?:[.,][0-9]+)?)\s*u\b""", RegexOption.IGNORE_CASE)
    private val infusionRateRe = Regex("""insulin\s+infusion\s+rate\s*:\s*([0-9]+(?:[.,][0-9]+)?)\s*u/h\b""", RegexOption.IGNORE_CASE)
    private val reservoirRe = Regex("""pump\s+reservoir\s*:\s*([0-9]+)\s*u\b""", RegexOption.IGNORE_CASE)
    private val batteryRe = Regex("""pump\s+battery\s*:\s*([0-9]+)\s*%""", RegexOption.IGNORE_CASE)
    private val bolusRe = Regex("""\bbolus\s*:\s*([0-9]+(?:[.,][0-9]+)?)\s*u\s+(.+?\bago)\b""", RegexOption.IGNORE_CASE)
    private val pumpConnectRe = Regex("""pump\s+connect\s*:\s*(.+)""", RegexOption.IGNORE_CASE)
    private val targetMmolRe = Regex("""target\s+glucose\s*:\s*([0-9]+(?:[.,][0-9]+)?)\s*mmol/l\b""", RegexOption.IGNORE_CASE)
    private val targetMgdlRe = Regex("""target\s+glucose\s*:\s*([0-9]+(?:[.,][0-9]+)?)\s*mg/dl\b""", RegexOption.IGNORE_CASE)
    private val insulinTodayRe = Regex("""insulin\s+today\s*:\s*([0-9]+(?:[.,][0-9]+)?)\s*u\b""", RegexOption.IGNORE_CASE)
    private val insulinYesterdayRe = Regex("""insulin\s+yesterday\s*:\s*([0-9]+(?:[.,][0-9]+)?)\s*u\b""", RegexOption.IGNORE_CASE)
    private val hoursRe = Regex("""([0-9]+)\s*h\b""", RegexOption.IGNORE_CASE)
    private val minsRe = Regex("""([0-9]+)\s*min\b""", RegexOption.IGNORE_CASE)

    /**
     * Parses lines collected from CamAPS FX's Information dialog into a [PumpInfoSnapshot],
     * returning null unless at least two recognizable fields are present.
     */
    fun parse(texts: List<String>, now: Long): PumpInfoSnapshot? {
        val joined = texts.joinToString("\n")
        val activeInsulin = activeInsulinRe.find(joined)?.groupValues?.get(1)?.toDecimal()
        val infusionRate = infusionRateRe.find(joined)?.groupValues?.get(1)?.toDecimal()
        val reservoir = reservoirRe.find(joined)?.groupValues?.get(1)?.toIntOrNull()
        val battery = batteryRe.find(joined)?.groupValues?.get(1)?.toIntOrNull()
        val bolusMatch = bolusRe.find(joined)
        val lastBolusUnits = bolusMatch?.groupValues?.get(1)?.toDecimal()
        val lastBolusAgo = bolusMatch?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }
        val pumpConnectMins = pumpConnectRe.find(joined)?.groupValues?.get(1)?.let(::parseMinutesAgo)
        val targetMmol = targetMmolRe.find(joined)?.groupValues?.get(1)?.toDecimal()
            ?: targetMgdlRe.find(joined)?.groupValues?.get(1)?.toDecimal()?.let {
                (it / 18.0182 * 10.0).roundToInt() / 10.0
            }
        val insulinToday = insulinTodayRe.find(joined)?.groupValues?.get(1)?.toDecimal()
        val insulinYesterday = insulinYesterdayRe.find(joined)?.groupValues?.get(1)?.toDecimal()

        val found = listOfNotNull(
            activeInsulin,
            infusionRate,
            reservoir,
            battery,
            lastBolusUnits,
            pumpConnectMins,
            targetMmol,
            insulinToday,
            insulinYesterday,
        ).size
        if (found < 2) return null

        return PumpInfoSnapshot(
            capturedAt = now,
            activeInsulinUnits = activeInsulin,
            infusionRateUnitsPerHour = infusionRate,
            reservoirUnits = reservoir,
            batteryPercent = battery,
            lastBolusUnits = lastBolusUnits,
            lastBolusAgo = lastBolusAgo,
            lastBolusMinutesAgo = lastBolusAgo?.let(::parseMinutesAgo),
            pumpConnectMinutesAgo = pumpConnectMins,
            targetMmol = targetMmol,
            insulinTodayUnits = insulinToday,
            insulinYesterdayUnits = insulinYesterday,
        )
    }

    /**
     * Produces short, factual callouts from [info] and current glucose/supply context.
     * Returns empty when [info] is stale.
     */
    fun callouts(
        info: PumpInfoSnapshot?,
        latest: Reading?,
        trend: Trend?,
        lowConfig: LowAlertConfig = LowAlertConfig(),
        highConfig: HighAlertConfig = HighAlertConfig(),
        supplies: SupplyState = SupplyState(),
        now: Long,
    ): List<PumpCallout> {
        if (info == null || !info.isFresh(now)) return emptyList()
        val out = mutableListOf<PumpCallout>()
        val focus = TreatPolicy.focus(latest, trend, lowConfig, highConfig, now)
        val iob = info.activeInsulinUnits
        val rate = info.infusionRateUnitsPerHour

        if (focus == TreatFocus.LOW && iob != null && iob >= ACTIVE_INSULIN_NOTE_UNITS) {
            out += PumpCallout(
                "${formatUnits(iob)} active insulin still on board.",
                PumpCalloutSeverity.WARN,
            )
        } else if (focus == TreatFocus.HIGH) {
            val supplyNote = SupplyTracker.highAlertNote(supplies, now)
            if (rate != null && rate >= ELEVATED_INFUSION_RATE_U_PER_H && supplyNote != null) {
                out += PumpCallout(
                    "Loop infusing ${formatRate(rate)} and $supplyNote Check site or test ketones.",
                    PumpCalloutSeverity.WARN,
                )
            } else if (rate != null && rate >= ELEVATED_INFUSION_RATE_U_PER_H && iob != null && iob >= ACTIVE_INSULIN_NOTE_UNITS) {
                out += PumpCallout(
                    "Loop is already infusing ${formatRate(rate)} with ${formatUnits(iob)} active insulin.",
                    PumpCalloutSeverity.INFO,
                )
            } else if (iob != null && iob >= ACTIVE_INSULIN_NOTE_UNITS) {
                out += PumpCallout(
                    "${formatUnits(iob)} active insulin already on board.",
                    PumpCalloutSeverity.INFO,
                )
            }
        }

        info.effectivePumpConnectMinutesAgo(now)?.takeIf { it >= STALE_PUMP_CONNECT_MINUTES }?.let { mins ->
            out += PumpCallout("Pump last connected $mins min ago — check pump connection.", PumpCalloutSeverity.WARN)
        }
        info.reservoirUnits?.takeIf { it <= LOW_RESERVOIR_UNITS }?.let { res ->
            out += PumpCallout("Pump reservoir low ($res U).", PumpCalloutSeverity.WARN)
        }
        info.batteryPercent?.takeIf { it <= LOW_BATTERY_PERCENT }?.let { bat ->
            out += PumpCallout("Pump battery low ($bat%).", PumpCalloutSeverity.WARN)
        }
        return out
    }

    fun formatUnits(units: Double): String = String.format(Locale.US, "%.2f U", units)
    fun formatRate(rate: Double): String = String.format(Locale.US, "%.2f U/h", rate)

    fun formatMinutesAgo(totalMinutes: Int): String {
        val clamped = totalMinutes.coerceAtLeast(0)
        val hours = clamped / 60
        val mins = clamped % 60
        return when {
            hours == 0 -> "$mins min ago"
            mins == 0 -> "$hours h ago"
            else -> "$hours h $mins min ago"
        }
    }

    private fun String.toDecimal(): Double? = replace(',', '.').toDoubleOrNull()

    internal fun parseMinutesAgo(text: String): Int? {
        val h = hoursRe.find(text)?.groupValues?.get(1)?.toIntOrNull()
        val m = minsRe.find(text)?.groupValues?.get(1)?.toIntOrNull()
        if (h == null && m == null) return null
        return (h ?: 0) * 60 + (m ?: 0)
    }
}
