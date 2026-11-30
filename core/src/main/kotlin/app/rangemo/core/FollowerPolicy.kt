package app.rangemo.core

/** Priority-ordered follower alert tiers (`docs/SHARING.md` §6). */
enum class EscalationTier {
    HELP_REQUESTED,
    URGENT_LOW,
    LOW,
    VERY_HIGH,
    STUCK_HIGH,
}

/**
 * Follower alert delays in minutes (`null` = off, `0` = immediate).
 *
 * Defaults to escalating unanswered Urgent low alerts after 5 minutes and
 * Stuck high alerts after 15 minutes (plus immediate Help requests, which
 * are always enabled).
 */
data class FollowerAlertConfig(
    val urgentLowDelayMinutes: Int? = DEFAULT_URGENT_LOW_DELAY_MINUTES,
    val lowDelayMinutes: Int? = null,
    val veryHighDelayMinutes: Int? = null,
    val stuckHighDelayMinutes: Int? = DEFAULT_STUCK_HIGH_DELAY_MINUTES,
) {
    fun delayMillisFor(tier: EscalationTier): Long? = when (tier) {
        EscalationTier.HELP_REQUESTED -> 0L
        EscalationTier.URGENT_LOW -> urgentLowDelayMinutes?.coerceAtLeast(0)?.times(60_000L)
        EscalationTier.LOW -> lowDelayMinutes?.coerceAtLeast(0)?.times(60_000L)
        EscalationTier.VERY_HIGH -> veryHighDelayMinutes?.coerceAtLeast(0)?.times(60_000L)
        EscalationTier.STUCK_HIGH -> stuckHighDelayMinutes?.coerceAtLeast(0)?.times(60_000L)
    }

    companion object {
        const val DEFAULT_URGENT_LOW_DELAY_MINUTES = 5
        const val DEFAULT_STUCK_HIGH_DELAY_MINUTES = 15
    }
}

/**
 * Decides when a follower phone should alarm on a primary user's Help tap or
 * unanswered alert (`docs/SHARING.md` §6).
 *
 * Only a **corrective action** cancels escalation:
 * - Urgent low / Low: [CorrectiveActionKind.TREATED] or [CorrectiveActionKind.EASE_OFF]
 * - Very high / Stuck high: [CorrectiveActionKind.BOOST] (or an active Boost mode) or
 *   [CorrectiveActionKind.BOLUS]
 *
 * Dismissing or swiping away an alert on the primary phone does NOT count as a
 * corrective action.
 */
object FollowerEscalationPolicy {
    /** Ignore ancient help requests or alert timestamps older than 2 hours. */
    const val MAX_ESCALATION_AGE_MILLIS = 2 * 60 * 60_000L

    /** Help taps stay actionable for 30 minutes unless dismissed on the follower phone. */
    const val HELP_EXPIRY_MILLIS = 30 * 60_000L

    /** Tolerates minor wall-clock skew between primary and follower phones. */
    const val CLOCK_SKEW_MILLIS = 2 * 60_000L

    sealed interface Decision {
        data object Quiet : Decision

        /** An unanswered alert is counting down and will escalate at [escalateAt] unless acted on. */
        data class Pending(
            val tier: EscalationTier,
            val alertSince: Long,
            val escalateAt: Long,
        ) : Decision

        /** Follower should alarm now. */
        data class Escalate(
            val tier: EscalationTier,
            val alertSince: Long,
            val unansweredMinutes: Long,
        ) : Decision
    }

    data class Message(val title: String, val body: String)

    fun evaluate(
        snapshot: SharedSnapshot?,
        now: Long,
        config: FollowerAlertConfig = FollowerAlertConfig(),
        followerDismissedForSince: Map<EscalationTier, Long> = emptyMap(),
    ): Decision {
        if (snapshot == null) return Decision.Quiet

        // 1. Explicit Help request always has top priority and zero delay.
        val helpAt = snapshot.helpRequestedAt
        if (helpAt != null && now - helpAt in -CLOCK_SKEW_MILLIS..HELP_EXPIRY_MILLIS &&
            followerDismissedForSince[EscalationTier.HELP_REQUESTED] != helpAt
        ) {
            return Decision.Escalate(
                tier = EscalationTier.HELP_REQUESTED,
                alertSince = helpAt,
                unansweredMinutes = ((now - helpAt).coerceAtLeast(0L)) / 60_000L,
            )
        }

        // 2. Unanswered active alerts in priority order.
        val candidates = listOf(
            EscalationTier.URGENT_LOW to snapshot.activeAlerts.urgentLowSince,
            EscalationTier.LOW to snapshot.activeAlerts.lowSince,
            EscalationTier.VERY_HIGH to snapshot.activeAlerts.veryHighSince,
            EscalationTier.STUCK_HIGH to snapshot.activeAlerts.stuckHighSince,
        )

        var soonestPending: Decision.Pending? = null
        for ((tier, since) in candidates) {
            if (since == null) continue
            val delay = config.delayMillisFor(tier) ?: continue
            val elapsed = now - since
            if (elapsed < -CLOCK_SKEW_MILLIS || elapsed > MAX_ESCALATION_AGE_MILLIS) continue
            if (followerDismissedForSince[tier] == since) continue
            if (hasCorrectiveAction(tier, since, snapshot, now)) continue

            val escalateAt = since + delay
            if (now >= escalateAt) {
                return Decision.Escalate(
                    tier = tier,
                    alertSince = since,
                    unansweredMinutes = elapsed.coerceAtLeast(0L) / 60_000L,
                )
            }
            if (soonestPending == null || escalateAt < soonestPending.escalateAt) {
                soonestPending = Decision.Pending(tier, since, escalateAt)
            }
        }
        return soonestPending ?: Decision.Quiet
    }

    fun hasCorrectiveAction(
        tier: EscalationTier,
        alertSince: Long,
        snapshot: SharedSnapshot,
        now: Long,
    ): Boolean {
        val action = snapshot.lastAction
        return when (tier) {
            EscalationTier.HELP_REQUESTED -> false
            EscalationTier.URGENT_LOW, EscalationTier.LOW -> {
                val actionOk = action != null &&
                    action.timeMillis >= alertSince &&
                    (action.kind == CorrectiveActionKind.TREATED || action.kind == CorrectiveActionKind.EASE_OFF)
                val treatedOk = snapshot.treatments.any { it >= alertSince }
                actionOk || treatedOk
            }
            EscalationTier.VERY_HIGH, EscalationTier.STUCK_HIGH -> {
                val actionOk = action != null &&
                    action.timeMillis >= alertSince &&
                    (action.kind == CorrectiveActionKind.BOOST || action.kind == CorrectiveActionKind.BOLUS)
                val boostActive = snapshot.activeMode?.let {
                    it.mode == CamapsMode.BOOST && it.endsAtMillis > now
                } == true
                actionOk || boostActive
            }
        }
    }

    /** Readings older than 10 minutes are stale (SPEC.md §4.1) and explicitly labeled as last-seen. */
    const val STALE_READING_MILLIS = 10 * 60_000L

    /** Short, glanceable notification text for an escalated follower alert, always carrying reading age. */
    fun message(
        personName: String,
        decision: Decision.Escalate,
        latest: Reading?,
        unit: GlucoseUnit,
        now: Long,
    ): Message {
        val who = personName.trim().ifEmpty { "Rangemo" }
        val readingPrefix = latest?.let { r ->
            val ageMillis = (now - r.timeMillis).coerceAtLeast(0L)
            val ageMinutes = ageMillis / 60_000L
            val ageLabel = if (ageMinutes == 0L) "just now" else "$ageMinutes min ago"
            val valueText = "${unit.reading(r)} ${unit.label}"
            if (ageMillis > STALE_READING_MILLIS) {
                "Last reading $valueText ($ageLabel) — "
            } else {
                "$valueText ($ageLabel) — "
            }
        } ?: ""
        return when (decision.tier) {
            EscalationTier.HELP_REQUESTED -> Message(
                title = "$who needs help",
                body = "${readingPrefix}tapped Help.",
            )
            EscalationTier.URGENT_LOW -> Message(
                title = "$who: Urgent low",
                body = "${readingPrefix}no action for ${decision.unansweredMinutes} min.",
            )
            EscalationTier.LOW -> Message(
                title = "$who: Low",
                body = "${readingPrefix}no action for ${decision.unansweredMinutes} min.",
            )
            EscalationTier.VERY_HIGH -> Message(
                title = "$who: Very high",
                body = "${readingPrefix}no action for ${decision.unansweredMinutes} min.",
            )
            EscalationTier.STUCK_HIGH -> Message(
                title = "$who: High",
                body = "${readingPrefix}no action for ${decision.unansweredMinutes} min.",
            )
        }
    }
}

/**
 * Schedules the follower phone's next relay fetch while respecting Android Doze
 * (`docs/SHARING.md` §5).
 *
 * - With Unrestricted battery (`isIgnoringBatteryOptimizations`), aligns fetches
 *   to the 5-minute Dexcom G7 cadence (`T + 5m 20s`), retries with short backoff
 *   on misses, and clamps to `pendingEscalateAt + 10s` when an unanswered alert
 *   is counting down.
 * - Without Unrestricted battery, clamps the normal polling target to an earlier
 *   escalation check if needed and then enforces Android Doze's 9-minute floor
 *   without postponing regular polls to distant escalation deadlines.
 */
object FollowerPollPolicy {
    const val CADENCE_MILLIS = 5 * 60_000L
    const val CADENCE_OFFSET_MILLIS = 20_000L
    const val ESCALATION_GRACE_MILLIS = 10_000L
    const val DOZE_MIN_INTERVAL_MILLIS = 9 * 60_000L
    const val DEFAULT_RETRY_MILLIS = 120_000L

    private val RETRY_DELAYS_MILLIS = longArrayOf(30_000L, 60_000L, 120_000L)

    fun nextPollAt(
        now: Long,
        latestReadingTime: Long?,
        consecutiveMisses: Int,
        unrestrictedBattery: Boolean,
        pendingEscalateAt: Long? = null,
    ): Long {
        val cadenceTarget = when {
            consecutiveMisses > 0 -> {
                val idx = (consecutiveMisses - 1).coerceAtMost(RETRY_DELAYS_MILLIS.lastIndex)
                now + RETRY_DELAYS_MILLIS[idx]
            }
            latestReadingTime != null -> {
                val aligned = latestReadingTime + CADENCE_MILLIS + CADENCE_OFFSET_MILLIS
                if (aligned > now + 10_000L) aligned else now + DEFAULT_RETRY_MILLIS
            }
            else -> now + DEFAULT_RETRY_MILLIS
        }

        val target = if (pendingEscalateAt == null) {
            cadenceTarget
        } else {
            val escalationCheck = maxOf(now + ESCALATION_GRACE_MILLIS, pendingEscalateAt + ESCALATION_GRACE_MILLIS)
            minOf(cadenceTarget, escalationCheck)
        }

        return if (unrestrictedBattery) target else maxOf(now + DOZE_MIN_INTERVAL_MILLIS, target)
    }
}
