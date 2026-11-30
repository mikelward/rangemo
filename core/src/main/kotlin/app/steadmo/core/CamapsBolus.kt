package app.steadmo.core

/** Final bolus and/or carb amounts observed in CamAPS FX (SPEC.md §4.6, §4.21). */
data class ObservedBolus(
    val carbsGrams: Double?,
    val bolusUnits: Double?,
    val timeMillis: Long,
) {
    init {
        require(carbsGrams != null || bolusUnits != null) { "ObservedBolus requires carbs or bolus units" }
    }
}

/** In-progress carb/bolus entry read from CamAPS FX's Bolus calculator before delivery. */
data class BolusDraft(
    val carbsGrams: Double?,
    val bolusUnits: Double?,
    val observedAt: Long,
)

/**
 * Passively reads carb and bolus amounts from CamAPS FX's Bolus calculator,
 * confirmation, and delivery screens when CamAPS FX shortcuts (accessibility)
 * are enabled (`SPEC.md` §4.6, §4.21).
 *
 * Read-only: never taps or confirms anything.
 */
object CamapsBolusReader {
    private val CARBS_LABEL = Regex("""^\s*(carbs?|carbohydrates?)\s*$""", RegexOption.IGNORE_CASE)
    private val CARBS_UNIT = Regex("""^\s*(g|g\s*cho|grams?)\s*$""", RegexOption.IGNORE_CASE)
    private val CARBS_INLINE = Regex("""(?:carbs?|carbohydrates?)\s*[:=]?\s*(\d{1,3}(?:[.,]\d)?)\s*(?:g|g\s*cho|grams?)\b""", RegexOption.IGNORE_CASE)
    private val NUMBER_WITH_GRAMS = Regex("""^\s*(\d{1,3}(?:[.,]\d)?)\s*(?:g|g\s*cho|grams?)\s*$""", RegexOption.IGNORE_CASE)

    private val TOTAL_UNITS_LABEL = Regex("""^\s*(total\s+units|total\s+bolus|bolus\s+units|suggested\s+bolus|meal\s+bolus)\s*$""", RegexOption.IGNORE_CASE)
    private val UNITS_INLINE = Regex("""(?:total\s*(?:bolus|units)?|bolus|deliver(?:ing|ed)?|insulin)\s*[:=]?\s*(\d{1,2}(?:[.,]\d{1,2})?)\s*(?:u|iu|units?)\b""", RegexOption.IGNORE_CASE)
    private val DELIVERING_PROGRESS = Regex("""deliver(?:ing|ed)[^\d]{0,24}(?:\d{1,2}(?:[.,]\d{1,2})?\s*/\s*)?(\d{1,2}(?:[.,]\d{1,2})?)\s*(?:u|iu|units?)\b""", RegexOption.IGNORE_CASE)
    private val NUMBER_WITH_UNITS = Regex("""^\s*(\d{1,2}(?:[.,]\d{1,2})?)\s*(?:u|iu|units?)\s*$""", RegexOption.IGNORE_CASE)
    private val PLAIN_NUMBER = Regex("""^\s*(\d{1,3}(?:[.,]\d{1,2})?)\s*$""")
    private val EMPTY_PLACEHOLDER = Regex("""^\s*[-–—]+\s*$""")

    private val DELIVERING_SCREEN = Regex("""\b(delivering\s+bolus|bolus\s+in\s+progress|bolus\s+delivering|bolus\s+delivered|delivering\s+\d)\b""", RegexOption.IGNORE_CASE)
    private val BOLUS_CONTEXT = Regex("""\b(bolus|total\s+units|deliver|insulin|units?)\b""", RegexOption.IGNORE_CASE)
    private val CARB_DIALOG_TITLE = Regex("""^\s*carbohydrates?\s*$""", RegexOption.IGNORE_CASE)

    private val DELIVER_CLICK = Regex("""\b(deliver|start\s+bolus|give\s+bolus|bolus\s+now|deliver\s+bolus)\b""", RegexOption.IGNORE_CASE)
    private val CONFIRM_CLICK = Regex("""^\s*(confirm|yes|ok|send|start)\s*$""", RegexOption.IGNORE_CASE)
    private val CANCEL_CLICK = Regex("""\b(cancel|discard|abort|stop)\b""", RegexOption.IGNORE_CASE)

    private const val MAX_CARBS_GRAMS = 300.0
    private const val MAX_BOLUS_UNITS = 50.0

    /**
     * Reads the carb grams and total bolus units currently visible on CamAPS FX's
     * Bolus calculator or bolus summary screen, or null if this screen isn't one.
     *
     * Explicitly observed zeros (or empty `---` placeholders) are preserved as `0.0`
     * so refreshing a draft overwrites earlier values rather than keeping stale ones;
     * `null` means the field is not present on this screen.
     */
    fun readDraft(screen: ScreenNode, now: Long): BolusDraft? {
        val tokens = flattenTokens(screen)
        if (tokens.isEmpty()) return null
        val joined = tokens.joinToString(" ")
        if (!BOLUS_CONTEXT.containsMatchIn(joined)) return null

        val carbs = parseCarbs(tokens, joined)
        val bolus = parseBolusUnits(tokens, joined)
        if (carbs == null && bolus == null) return null
        return BolusDraft(
            carbsGrams = carbs,
            bolusUnits = bolus,
            observedAt = now,
        )
    }

    /** True when [screen] contains any visible text or content descriptions. */
    fun hasVisibleText(screen: ScreenNode): Boolean = flattenTokens(screen).isNotEmpty()

    /** True when [screen] is CamAPS FX's Carbohydrates input dialog (Confirm only fills carbs, never delivers). */
    fun isCarbEntryDialog(screen: ScreenNode): Boolean {
        if (!hasEditable(screen)) return false
        val tokens = flattenTokens(screen)
        val hasCarbTitle = tokens.any { CARB_DIALOG_TITLE.matches(it) }
        val hasBolus = tokens.any { TOTAL_UNITS_LABEL.matches(it) || DELIVERING_SCREEN.containsMatchIn(it) }
        return hasCarbTitle && !hasBolus
    }

    /** True when [screen] shows active or completed bolus delivery. */
    fun isDeliveringScreen(screen: ScreenNode): Boolean {
        val joined = flattenTokens(screen).joinToString(" ")
        return DELIVERING_SCREEN.containsMatchIn(joined)
    }

    /** True when [screen] has bolus/delivery context and no editable input field (i.e. confirmation screen). */
    fun isConfirmationScreen(screen: ScreenNode): Boolean {
        if (hasEditable(screen) || isDeliveringScreen(screen)) return false
        val joined = flattenTokens(screen).joinToString(" ")
        return BOLUS_CONTEXT.containsMatchIn(joined)
    }

    /** True when clicking [clickedLabel] on [screen] represents confirming/starting bolus delivery. */
    fun isDeliveryClick(clickedLabel: String, screen: ScreenNode): Boolean {
        val label = clickedLabel.trim()
        if (label.isEmpty() || CANCEL_CLICK.containsMatchIn(label)) return false
        if (isCarbEntryDialog(screen)) return false
        if (DELIVER_CLICK.containsMatchIn(label)) return true
        return CONFIRM_CLICK.matches(label) && isConfirmationScreen(screen)
    }

    /** True when clicking [clickedLabel] cancels a pending bolus entry. */
    fun isCancelClick(clickedLabel: String): Boolean = CANCEL_CLICK.containsMatchIn(clickedLabel.trim())

    /**
     * Parses a CamAPS FX bolus notification (e.g. "Bolus delivered: 3.5 U" or
     * "Delivering bolus 4.2 U"), returning null for glucose/alarm notifications.
     */
    fun parseNotification(texts: List<String>, postTime: Long): ObservedBolus? {
        val joined = texts.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        if (joined.isEmpty() || !DELIVERING_SCREEN.containsMatchIn(joined)) return null
        val bolus = parseBolusUnits(texts, joined)?.takeIf { it > 0.0 }
        val carbs = parseCarbs(texts, joined)?.takeIf { it > 0.0 }
        if (bolus == null && carbs == null) return null
        return ObservedBolus(carbsGrams = carbs, bolusUnits = bolus, timeMillis = postTime)
    }

    private fun parseCarbs(tokens: List<String>, joined: String): Double? {
        // 1. Inline match like "Carbs: 45 g" or "Carbohydrates 45g CHO".
        CARBS_INLINE.find(joined)?.let { match ->
            parseNumber(match.groupValues[1], MAX_CARBS_GRAMS)?.let { return it }
        }
        // 2. CamAPS FX v1.4 layout: ["Carbs", "g CHO", "45"], ["Carbs", "45 g"], or ["Carbs", "g CHO", "---"].
        for (i in tokens.indices) {
            if (!CARBS_LABEL.matches(tokens[i])) continue
            val next1 = tokens.getOrNull(i + 1) ?: continue
            val next2 = tokens.getOrNull(i + 2)
            val valueToken = if (CARBS_UNIT.matches(next1) && next2 != null) next2 else next1
            parsePlainOrUnit(valueToken, NUMBER_WITH_GRAMS, MAX_CARBS_GRAMS)?.let { return it }
            if (EMPTY_PLACEHOLDER.matches(valueToken)) return 0.0
        }
        return null
    }

    private fun parseBolusUnits(tokens: List<String>, joined: String): Double? {
        // 1. Progress text like "Delivering 1.2 / 4.5 U" (takes the total target 4.5 U).
        DELIVERING_PROGRESS.find(joined)?.let { match ->
            parseNumber(match.groupValues[1], MAX_BOLUS_UNITS)?.let { return it }
        }
        // 2. Inline match like "Bolus: 3.6 U" or "Total bolus 4.2 units".
        UNITS_INLINE.find(joined)?.let { match ->
            parseNumber(match.groupValues[1], MAX_BOLUS_UNITS)?.let { return it }
        }
        // 3. CamAPS FX v1.4 layout: [..., "4.5", "Total Units"] or ["Total Units", "4.5"].
        for (i in tokens.indices) {
            if (!TOTAL_UNITS_LABEL.matches(tokens[i])) continue
            val prev = tokens.getOrNull(i - 1)
            val next = tokens.getOrNull(i + 1)
            prev?.let { parsePlainOrUnit(it, NUMBER_WITH_UNITS, MAX_BOLUS_UNITS)?.let { v -> return v } }
            next?.let { parsePlainOrUnit(it, NUMBER_WITH_UNITS, MAX_BOLUS_UNITS)?.let { v -> return v } }
            if ((prev != null && EMPTY_PLACEHOLDER.matches(prev)) || (next != null && EMPTY_PLACEHOLDER.matches(next))) {
                return 0.0
            }
        }
        return null
    }

    private fun parsePlainOrUnit(token: String, withUnit: Regex, max: Double): Double? {
        withUnit.matchEntire(token)?.let { return parseNumber(it.groupValues[1], max) }
        PLAIN_NUMBER.matchEntire(token)?.let { return parseNumber(it.groupValues[1], max) }
        return null
    }

    private fun parseNumber(raw: String, max: Double): Double? {
        val value = raw.replace(',', '.').toDoubleOrNull() ?: return null
        return value.takeIf { it in 0.0..max }
    }

    private fun hasEditable(node: ScreenNode): Boolean = node.editable || node.children.any(::hasEditable)

    private fun flattenTokens(screen: ScreenNode): List<String> {
        val out = mutableListOf<String>()
        fun walk(node: ScreenNode) {
            node.text?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it }
            node.description?.trim()?.takeIf { it.isNotEmpty() && it != node.text?.trim() }?.let { out += it }
            node.children.forEach(::walk)
        }
        walk(screen)
        return out
    }
}

/**
 * Stateful tracker that correlates CamAPS FX's Bolus calculator screen with
 * delivery confirmation clicks or delivering screens, emitting each delivered
 * bolus once per delivery episode with its final carbs and insulin amounts
 * (`SPEC.md` §4.6, §4.21).
 */
class CamapsBolusTracker {
    private enum class EpisodeState {
        /** Ready to observe a new bolus delivery. */
        IDLE,
        /** Emitted via Deliver/Confirm click or notification; binds an upcoming delivering screen to this episode. */
        AWAITING_DELIVERY_SCREEN,
        /** Emitted for the currently open delivering/delivered screen; stays suppressed until the user leaves it. */
        DELIVERING_RECORDED,
    }

    private var draft: BolusDraft? = null
    private var episodeState: EpisodeState = EpisodeState.IDLE
    private var lastRecordedAt: Long? = null
    private var lastDeliveringSeenAt: Long? = null

    /** Inspects the current CamAPS FX [screen] and returns an [ObservedBolus] if delivery started. */
    @Synchronized
    fun onScreen(screen: ScreenNode, now: Long): ObservedBolus? {
        if (CamapsBolusReader.isDeliveringScreen(screen)) {
            return when (episodeState) {
                EpisodeState.DELIVERING_RECORDED -> {
                    lastDeliveringSeenAt = now
                    null
                }
                EpisodeState.AWAITING_DELIVERY_SCREEN -> {
                    if (withinDedupWindow(now, lastRecordedAt)) {
                        episodeState = EpisodeState.DELIVERING_RECORDED
                        lastDeliveringSeenAt = now
                        draft = null
                        null
                    } else {
                        episodeState = EpisodeState.IDLE
                        updateDraft(screen, now)
                        emitDelivery(now, EpisodeState.DELIVERING_RECORDED)
                    }
                }
                EpisodeState.IDLE -> {
                    updateDraft(screen, now)
                    emitDelivery(now, EpisodeState.DELIVERING_RECORDED)
                }
            }
        }

        // Ignore empty transient accessibility trees so they cannot prematurely reset an active delivery episode.
        if (!CamapsBolusReader.hasVisibleText(screen)) return null

        when (episodeState) {
            EpisodeState.DELIVERING_RECORDED -> {
                episodeState = EpisodeState.IDLE
                updateDraft(screen, now)
            }
            EpisodeState.AWAITING_DELIVERY_SCREEN -> {
                if (!withinDedupWindow(now, lastRecordedAt)) {
                    episodeState = EpisodeState.IDLE
                    updateDraft(screen, now)
                } else if (lastRecordedAt != null && now - lastRecordedAt!! >= CLICK_SETTLE_MILLIS) {
                    updateDraft(screen, now)
                }
            }
            EpisodeState.IDLE -> updateDraft(screen, now)
        }
        return null
    }

    /** Inspects a user click on [clickedLabel] inside CamAPS FX, returning an [ObservedBolus] on delivery confirmation. */
    @Synchronized
    fun onClick(clickedLabel: String, screen: ScreenNode, now: Long): ObservedBolus? {
        if (CamapsBolusReader.isCancelClick(clickedLabel)) {
            draft = null
            return null
        }
        val fromScreen = onScreen(screen, now)
        if (fromScreen != null) return fromScreen
        if (CamapsBolusReader.isDeliveryClick(clickedLabel, screen)) {
            if (episodeState == EpisodeState.DELIVERING_RECORDED) return null
            if (episodeState == EpisodeState.AWAITING_DELIVERY_SCREEN && withinDedupWindow(now, lastRecordedAt)) {
                return null
            }
            return emitDelivery(now, EpisodeState.AWAITING_DELIVERY_SCREEN)
        }
        return null
    }

    /** Records a bolus observed from a CamAPS FX notification if not already recorded via accessibility. */
    @Synchronized
    fun onNotification(bolus: ObservedBolus): ObservedBolus? {
        val anchor = if (episodeState == EpisodeState.DELIVERING_RECORDED) {
            lastDeliveringSeenAt ?: lastRecordedAt
        } else {
            lastRecordedAt
        }
        if (withinDedupWindow(bolus.timeMillis, anchor)) return null
        val previous = activeDraft(bolus.timeMillis)
        val carbs = bolus.carbsGrams?.takeIf { it > 0.0 } ?: previous?.carbsGrams?.takeIf { it > 0.0 }
        val units = bolus.bolusUnits?.takeIf { it > 0.0 } ?: previous?.bolusUnits?.takeIf { it > 0.0 }
        if (carbs == null && units == null) return null
        val merged = ObservedBolus(
            carbsGrams = carbs,
            bolusUnits = units,
            timeMillis = bolus.timeMillis,
        )
        draft = null
        lastRecordedAt = bolus.timeMillis
        episodeState = EpisodeState.AWAITING_DELIVERY_SCREEN
        return merged
    }

    private fun updateDraft(screen: ScreenNode, now: Long) {
        val latestDraft = CamapsBolusReader.readDraft(screen, now) ?: return
        // Only genuinely absent fields (null) inherit from the previous screen; explicit 0.0 overwrites.
        val previous = activeDraft(now)
        draft = BolusDraft(
            carbsGrams = latestDraft.carbsGrams ?: previous?.carbsGrams,
            bolusUnits = latestDraft.bolusUnits ?: previous?.bolusUnits,
            observedAt = now,
        )
    }

    private fun activeDraft(now: Long): BolusDraft? =
        draft?.takeIf { now - it.observedAt in 0..DRAFT_TTL_MILLIS }

    private fun withinDedupWindow(now: Long, anchor: Long?): Boolean =
        anchor != null && now - anchor in 0 until DEDUP_WINDOW_MILLIS

    private fun emitDelivery(now: Long, nextState: EpisodeState): ObservedBolus? {
        val current = activeDraft(now) ?: return null
        val carbs = current.carbsGrams?.takeIf { it > 0.0 }
        val bolus = current.bolusUnits?.takeIf { it > 0.0 }
        if (carbs == null && bolus == null) return null
        draft = null
        lastRecordedAt = now
        episodeState = nextState
        if (nextState == EpisodeState.DELIVERING_RECORDED) {
            lastDeliveringSeenAt = now
        }
        return ObservedBolus(
            carbsGrams = carbs,
            bolusUnits = bolus,
            timeMillis = now,
        )
    }

    companion object {
        /** A draft read from the Bolus calculator stays valid for 2 minutes while the user reviews/confirms. */
        const val DRAFT_TTL_MILLIS = 2 * 60_000L
        /** Suppress duplicate click/notification triggers for the same delivery before a delivering screen closes. */
        const val DEDUP_WINDOW_MILLIS = 60_000L
        /** Ignore trailing accessibility updates on the confirmation screen right after a Deliver click. */
        private const val CLICK_SETTLE_MILLIS = 2_000L
    }
}
