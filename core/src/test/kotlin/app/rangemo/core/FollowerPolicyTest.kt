package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowerPolicyTest {
    private val min = 60_000L
    private val base = 1_700_000_000_000L

    private fun snapshot(
        latestMmol: Double = 2.7,
        activeAlerts: ActiveAlertState = ActiveAlertState(),
        treatments: List<Long> = emptyList(),
        lastAction: CorrectiveAction? = null,
        activeMode: ActiveCamapsMode? = null,
        helpRequestedAt: Long? = null,
    ) = SharedSnapshot(
        seq = 1L,
        publishedAt = base,
        readings = listOf(Reading(base, latestMmol)),
        treatments = treatments,
        activeAlerts = activeAlerts,
        lastAction = lastAction,
        activeMode = activeMode,
        helpRequestedAt = helpRequestedAt,
    )

    // --- FollowerEscalationPolicy ---

    @Test fun `null snapshot or no active alerts stays quiet`() {
        assertEquals(FollowerEscalationPolicy.Decision.Quiet, FollowerEscalationPolicy.evaluate(null, base))
        assertEquals(FollowerEscalationPolicy.Decision.Quiet, FollowerEscalationPolicy.evaluate(snapshot(latestMmol = 6.5), base))
    }

    @Test fun `urgent low is pending for 5 minutes then escalates when no corrective action was taken`() {
        val snap = snapshot(activeAlerts = ActiveAlertState(urgentLowSince = base))

        val at3Min = FollowerEscalationPolicy.evaluate(snap, now = base + 3 * min)
        assertEquals(
            FollowerEscalationPolicy.Decision.Pending(EscalationTier.URGENT_LOW, base, base + 5 * min),
            at3Min,
        )

        val at5Min = FollowerEscalationPolicy.evaluate(snap, now = base + 5 * min)
        assertEquals(
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.URGENT_LOW, base, unansweredMinutes = 5),
            at5Min,
        )
    }

    @Test fun `stuck high defaults to pending for 15 minutes then escalates when no corrective action was taken`() {
        val snap = snapshot(latestMmol = 12.0, activeAlerts = ActiveAlertState(stuckHighSince = base))

        val at10Min = FollowerEscalationPolicy.evaluate(snap, now = base + 10 * min)
        assertEquals(
            FollowerEscalationPolicy.Decision.Pending(EscalationTier.STUCK_HIGH, base, base + 15 * min),
            at10Min,
        )

        val at15Min = FollowerEscalationPolicy.evaluate(snap, now = base + 15 * min)
        assertEquals(
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.STUCK_HIGH, base, unansweredMinutes = 15),
            at15Min,
        )

        // Explicitly turning Stuck high off suppresses escalation.
        assertEquals(
            FollowerEscalationPolicy.Decision.Quiet,
            FollowerEscalationPolicy.evaluate(snap, now = base + 20 * min, config = FollowerAlertConfig(stuckHighDelayMinutes = null)),
        )
    }

    @Test fun `Treated or Ease-off cancels urgent low escalation, while Boost or old Treated does not`() {
        val snapTreated = snapshot(
            activeAlerts = ActiveAlertState(urgentLowSince = base),
            lastAction = CorrectiveAction(CorrectiveActionKind.TREATED, base + 2 * min),
        )
        assertEquals(FollowerEscalationPolicy.Decision.Quiet, FollowerEscalationPolicy.evaluate(snapTreated, base + 6 * min))

        val snapEaseOff = snapshot(
            activeAlerts = ActiveAlertState(urgentLowSince = base),
            lastAction = CorrectiveAction(CorrectiveActionKind.EASE_OFF, base + 2 * min),
        )
        assertEquals(FollowerEscalationPolicy.Decision.Quiet, FollowerEscalationPolicy.evaluate(snapEaseOff, base + 6 * min))

        val snapTreatedList = snapshot(
            activeAlerts = ActiveAlertState(urgentLowSince = base),
            treatments = listOf(base + 3 * min),
        )
        assertEquals(FollowerEscalationPolicy.Decision.Quiet, FollowerEscalationPolicy.evaluate(snapTreatedList, base + 6 * min))

        // An earlier Treated tap BEFORE this urgent low started must NOT cancel this escalation.
        val snapOldTreated = snapshot(
            activeAlerts = ActiveAlertState(urgentLowSince = base),
            treatments = listOf(base - 10 * min),
            lastAction = CorrectiveAction(CorrectiveActionKind.BOOST, base + 1 * min),
        )
        assertTrue(FollowerEscalationPolicy.evaluate(snapOldTreated, base + 6 * min) is FollowerEscalationPolicy.Decision.Escalate)
    }

    @Test fun `Help button escalates immediately with top priority and expires after 30 minutes`() {
        val snap = snapshot(
            activeAlerts = ActiveAlertState(urgentLowSince = base),
            helpRequestedAt = base + 1 * min,
        )
        val decision = FollowerEscalationPolicy.evaluate(snap, now = base + 1 * min)
        assertEquals(
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.HELP_REQUESTED, base + 1 * min, 0),
            decision,
        )

        // Dismissing Help on the follower phone lets the underlying urgent low be evaluated.
        val afterDismiss = FollowerEscalationPolicy.evaluate(
            snap,
            now = base + 6 * min,
            followerDismissedForSince = mapOf(EscalationTier.HELP_REQUESTED to base + 1 * min),
        )
        assertEquals(
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.URGENT_LOW, base, 6),
            afterDismiss,
        )

        // After 30 min, Help expires.
        val expiredHelp = snapshot(helpRequestedAt = base)
        assertEquals(
            FollowerEscalationPolicy.Decision.Quiet,
            FollowerEscalationPolicy.evaluate(expiredHelp, now = base + 31 * min),
        )

        // Minor clock skew (primary 30s ahead of follower) still escalates Help immediately.
        val skewedHelp = snapshot(helpRequestedAt = base + 30_000L)
        assertEquals(
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.HELP_REQUESTED, base + 30_000L, 0),
            FollowerEscalationPolicy.evaluate(skewedHelp, now = base),
        )
    }

    @Test fun `high alerts only escalate when configured and are cancelled by Boost or Bolus`() {
        val highConfig = FollowerAlertConfig(
            urgentLowDelayMinutes = 5,
            lowDelayMinutes = 10,
            veryHighDelayMinutes = 15,
            stuckHighDelayMinutes = 30,
        )
        val veryHighSnap = snapshot(latestMmol = 16.2, activeAlerts = ActiveAlertState(veryHighSince = base))
        // Default config has Very high off.
        assertEquals(FollowerEscalationPolicy.Decision.Quiet, FollowerEscalationPolicy.evaluate(veryHighSnap, base + 20 * min))
        // Enabled config escalates at 15 min.
        assertEquals(
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.VERY_HIGH, base, 15),
            FollowerEscalationPolicy.evaluate(veryHighSnap, base + 15 * min, highConfig),
        )
        // Active Boost cancels high escalation.
        val withActiveBoost = veryHighSnap.copy(activeMode = ActiveCamapsMode(CamapsMode.BOOST, base + 60 * min))
        assertEquals(
            FollowerEscalationPolicy.Decision.Quiet,
            FollowerEscalationPolicy.evaluate(withActiveBoost, base + 15 * min, highConfig),
        )
        // Bolus cancels stuck high escalation.
        val stuckSnap = snapshot(
            latestMmol = 12.0,
            activeAlerts = ActiveAlertState(stuckHighSince = base),
            lastAction = CorrectiveAction(CorrectiveActionKind.BOLUS, base + 5 * min),
        )
        assertEquals(
            FollowerEscalationPolicy.Decision.Quiet,
            FollowerEscalationPolicy.evaluate(stuckSnap, base + 40 * min, highConfig),
        )
        // Low escalates at 10 min when enabled.
        val lowSnap = snapshot(latestMmol = 3.5, activeAlerts = ActiveAlertState(lowSince = base))
        assertEquals(
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.LOW, base, 10),
            FollowerEscalationPolicy.evaluate(lowSnap, base + 10 * min, highConfig),
        )
    }

    @Test fun `follower dismissal suppresses re-alerting for the same episode and stale alerts are ignored`() {
        val snap = snapshot(activeAlerts = ActiveAlertState(urgentLowSince = base))
        assertEquals(
            FollowerEscalationPolicy.Decision.Quiet,
            FollowerEscalationPolicy.evaluate(
                snap,
                now = base + 10 * min,
                followerDismissedForSince = mapOf(EscalationTier.URGENT_LOW to base),
            ),
        )
        // Alerts older than 2 hours don't fire after reconnecting.
        assertEquals(
            FollowerEscalationPolicy.Decision.Quiet,
            FollowerEscalationPolicy.evaluate(snap, now = base + 130 * min),
        )
        assertFalse(FollowerEscalationPolicy.hasCorrectiveAction(EscalationTier.HELP_REQUESTED, base, snap, base))
    }

    @Test fun `escalation messages include reading age and mark stale readings clearly`() {
        val latest = Reading(base, 2.7)
        val helpMsg = FollowerEscalationPolicy.message(
            "Alex",
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.HELP_REQUESTED, base, 0),
            latest,
            GlucoseUnit.MMOL,
            now = base + 20_000L,
        )
        assertEquals("Alex needs help", helpMsg.title)
        assertEquals("2.7 mmol/L (just now) — tapped Help.", helpMsg.body)

        val urgentMsg = FollowerEscalationPolicy.message(
            "",
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.URGENT_LOW, base, 5),
            latest,
            GlucoseUnit.MGDL,
            now = base + 5 * min,
        )
        assertEquals("Rangemo: Urgent low", urgentMsg.title)
        assertEquals("49 mg/dL (5 min ago) — no action for 5 min.", urgentMsg.body)

        // When Primary stops updating, a >10-min cached reading is explicitly marked as Last reading.
        val staleUrgentMsg = FollowerEscalationPolicy.message(
            "Alex",
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.URGENT_LOW, base, 30),
            latest,
            GlucoseUnit.MMOL,
            now = base + 30 * min,
        )
        assertEquals("Alex: Urgent low", staleUrgentMsg.title)
        assertEquals("Last reading 2.7 mmol/L (30 min ago) — no action for 30 min.", staleUrgentMsg.body)

        val lowMsg = FollowerEscalationPolicy.message(
            "Alex",
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.LOW, base, 10),
            null,
            GlucoseUnit.MMOL,
            now = base + 10 * min,
        )
        assertEquals("Alex: Low", lowMsg.title)
        assertEquals("no action for 10 min.", lowMsg.body)

        val vhMsg = FollowerEscalationPolicy.message(
            "Alex",
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.VERY_HIGH, base, 15),
            Reading(base + 13 * min, 16.0),
            GlucoseUnit.MMOL,
            now = base + 15 * min,
        )
        assertEquals("Alex: Very high", vhMsg.title)
        assertEquals("16.0 mmol/L (2 min ago) — no action for 15 min.", vhMsg.body)

        val shMsg = FollowerEscalationPolicy.message(
            "Alex",
            FollowerEscalationPolicy.Decision.Escalate(EscalationTier.STUCK_HIGH, base, 30),
            Reading(base + 29 * min, 12.0),
            GlucoseUnit.MMOL,
            now = base + 30 * min,
        )
        assertEquals("Alex: High", shMsg.title)
    }

    // --- FollowerPollPolicy ---

    @Test fun `unrestricted battery aligns polls to 5m20s cadence, retries with backoff, and clamps to escalation`() {
        // Fresh reading just arrived -> poll at T + 5m 20s.
        assertEquals(
            base + 5 * min + 20_000L,
            FollowerPollPolicy.nextPollAt(now = base + 15_000L, latestReadingTime = base, consecutiveMisses = 0, unrestrictedBattery = true),
        )
        // Retries on misses: 30s, 60s, 120s, 120s.
        assertEquals(base + 30_000L, FollowerPollPolicy.nextPollAt(base, base, 1, unrestrictedBattery = true))
        assertEquals(base + 60_000L, FollowerPollPolicy.nextPollAt(base, base, 2, unrestrictedBattery = true))
        assertEquals(base + 120_000L, FollowerPollPolicy.nextPollAt(base, base, 3, unrestrictedBattery = true))
        assertEquals(base + 120_000L, FollowerPollPolicy.nextPollAt(base, base, 5, unrestrictedBattery = true))
        // No readings yet or stale reading -> retry in 2 min.
        assertEquals(base + 120_000L, FollowerPollPolicy.nextPollAt(base, null, 0, unrestrictedBattery = true))
        assertEquals(base + 120_000L, FollowerPollPolicy.nextPollAt(base, base - 10 * min, 0, unrestrictedBattery = true))

        // Pending escalation in 2 min clamps the 5m20s cadence poll to escalation + 10s.
        val escalateAt = base + 2 * min
        assertEquals(
            escalateAt + 10_000L,
            FollowerPollPolicy.nextPollAt(base, latestReadingTime = base, consecutiveMisses = 0, unrestrictedBattery = true, pendingEscalateAt = escalateAt),
        )
    }

    @Test fun `restricted battery enforces Doze 9-minute floor without postponing for distant escalations`() {
        val nineMin = FollowerPollPolicy.DOZE_MIN_INTERVAL_MILLIS
        assertEquals(
            base + nineMin,
            FollowerPollPolicy.nextPollAt(base, latestReadingTime = base, consecutiveMisses = 0, unrestrictedBattery = false),
        )
        assertEquals(
            base + nineMin,
            FollowerPollPolicy.nextPollAt(base, latestReadingTime = null, consecutiveMisses = 1, unrestrictedBattery = false),
        )
        // A distant 30-minute Stuck high escalation must NOT postpone the 9-minute Doze poll.
        assertEquals(
            base + nineMin,
            FollowerPollPolicy.nextPollAt(
                base,
                latestReadingTime = base,
                consecutiveMisses = 0,
                unrestrictedBattery = false,
                pendingEscalateAt = base + 30 * min,
            ),
        )
    }
}
