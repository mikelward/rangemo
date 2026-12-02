package app.rangemo.core

/** One view on another app's screen, as Android accessibility reports it. */
data class ScreenNode(
    val text: String? = null,
    val description: String? = null,
    val hint: String? = null,
    /** e.g. `com.camdiab.fx_alert.mmoll:id/carbs`. */
    val viewId: String? = null,
    val className: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val children: List<ScreenNode> = emptyList(),
) {
    /**
     * The screen's structure for the debug log, one view per line, with every
     * digit masked so no glucose or dose value is written down (SPEC.md §4.6).
     */
    fun describe(): String = buildString { describe(this, 0) }

    private fun describe(out: StringBuilder, depth: Int) {
        val parts = listOfNotNull(
            className?.substringAfterLast('.'),
            viewId?.substringAfter(":id/")?.let { "#$it" },
            text?.let { "\"${mask(it)}\"" },
            description?.let { "[${mask(it)}]" },
            hint?.let { "{${mask(it)}}" },
            "clickable".takeIf { clickable },
            "editable".takeIf { editable },
        )
        out.append("  ".repeat(depth)).append(parts.joinToString(" ")).append('\n')
        children.forEach { it.describe(out, depth + 1) }
    }

    private companion object {
        const val MAX_TEXT = 40

        fun mask(text: String) = text.replace(Regex("""\d"""), "#").replace('\n', ' ').take(MAX_TEXT)
    }
}

/** What [CamapsTask] wants done next. A path is the child indices from the root. */
sealed interface CamapsStep {
    /** Type [text] into the field at [path]. Typing only: nothing is pressed after it. */
    data class Fill(val path: List<Int>, val text: String) : CamapsStep

    /** Tap the button at [path], which reads [label], on the way to the task's screen. */
    data class Tap(val path: List<Int>, val label: String) : CamapsStep

    /** There: nothing more to do. */
    data class Done(val reason: String) : CamapsStep

    /** Nothing to do on this screen yet; it may still be loading. */
    data object Wait : CamapsStep

    data class GiveUp(val reason: String) : CamapsStep
}

/** CamAPS FX's "Add meal" types (none deliver an upfront bolus). */
enum class AddMealKind(val label: String, val pattern: Regex) {
    HYPO("Hypoglycaemia treatment", Regex("""hypo(glyc[ae]mia)?\s*(treatment|carbs?)?""", RegexOption.IGNORE_CASE)),
    SLOW("Slowly absorbed meal", Regex("""slow(ly)?\s*absorbed(\s*meal)?""", RegexOption.IGNORE_CASE)),
    SNACK("Meal or snack", Regex("""meal\s*or\s*snack""", RegexOption.IGNORE_CASE)),
}

/** What a Rangemo button wants done in CamAPS FX. */
sealed interface CamapsGoal {
    /** Enter [grams] of carbs in the meal entry. */
    data class Meal(val grams: Int) : CamapsGoal

    /** Open the meal entry, for the user to type the grams (the Other button). */
    data object MealEntry : CamapsGoal {
        override fun toString(): String = "MealEntry"
    }

    /** Open CamAPS FX's Add meal → [kind] entry, optionally prefilling [grams] (prefill only). */
    data class AddMeal(val kind: AddMealKind, val grams: Int? = null) : CamapsGoal

    /** Open Boost, or Ease-off, from the home screen, for the user to set and confirm. */
    data class Mode(val name: String) : CamapsGoal

    /** Open CamAPS FX's Information (`i`) dialog to read IOB, basal rate, reservoir, and battery (read-only). */
    data object ReadInfo : CamapsGoal {
        override fun toString(): String = "ReadInfo"
    }

    companion object {
        val BOOST = Mode("Boost")
        val EASE_OFF = Mode("Ease-off")
    }
}

/**
 * Takes CamAPS FX from wherever it opens to the screen [goal] needs
 * (SPEC.md §4.6), and stops before anything that doses.
 *
 * A meal: in CamAPS FX v1.4 that is the meal tab (an unlabeled icon, see
 * [tab]), then the Carbs "---" cell, then typing the grams into the
 * Carbohydrates dialog, and nothing more: Confirm, Next and delivering stay
 * with the user. Boost or Ease-off:
 * the home tab if needed, then its button, which opens CamAPS FX's own
 * dialog to set and confirm.
 *
 * It only taps buttons that read like the way there, never one that reads
 * like confirming, delivering or changing a setting, nothing on a form, and
 * nothing after its last step. Unsure means stop: two candidate fields or
 * buttons, a form with no carbs field, or not there after [MAX_TAPS] taps or
 * [TIMEOUT_MILLIS] all give up, and a meal's grams stay on the clipboard to
 * paste instead. A field that mentions insulin is never a carbs field.
 */
class CamapsTask(val goal: CamapsGoal, val startedAt: Long) {
    private val tapped = mutableSetOf<String>()

    /** Set once a meal's grams are typed: the task's last step. */
    private var typed = false

    /** Set once [CamapsGoal.AddMeal] taps its target meal kind option (e.g. Hypoglycaemia treatment). */
    private var selectedAddMealKind = false

    /** Set once [CamapsGoal.ReadInfo] has seen the Information dialog and tapped its dismiss button. */
    private var capturedPumpInfo = false

    /** Failed attempts for the current action (Android can refuse while CamAPS FX is laying out). */
    private var lastFailedAction: String? = null
    private var failedActions = 0

    /** Earliest timestamp at which to try again after a failed tap or fill. */
    private var retryAfter = 0L

    /** Whether this task has entered anything in CamAPS FX (a meal's grams). */
    val entered: Boolean get() = typed

    var finished = false
        private set

    fun next(screen: ScreenNode, now: Long): CamapsStep {
        if (finished) return CamapsStep.Wait
        if (now - startedAt > TIMEOUT_MILLIS) return giveUp("not there within ${TIMEOUT_MILLIS / 1000} s")
        if (now < retryAfter) return CamapsStep.Wait
        retryAfter = 0L
        if (!capturedPumpInfo) {
            staleDeliveredPopupDismiss(screen)?.let { dismiss ->
                val maxTaps = when (goal) {
                    is CamapsGoal.AddMeal -> MAX_TAPS_ADD_MEAL
                    CamapsGoal.ReadInfo -> MAX_TAPS_READ_INFO
                    else -> MAX_TAPS
                }
                return tapOnce(listOf(dismiss), maxTaps)
            }
        }
        return when (goal) {
            is CamapsGoal.Meal -> meal(goal.grams, screen)
            is CamapsGoal.Mode -> mode(goal.name, screen, now)
            CamapsGoal.MealEntry -> mealEntry(screen)
            is CamapsGoal.AddMeal -> addMeal(goal.kind, goal.grams, screen)
            CamapsGoal.ReadInfo -> readInfo(screen)
        }
    }

    /**
     * Records that Android refused to perform [step] (for example, while CamAPS FX
     * is still laying out its window). Rewinds the step and backs off for
     * [RETRY_DELAY_MILLIS] while retries remain, returning true to retry or false
     * once [MAX_ACTION_RETRIES] retries are exhausted.
     */
    fun onActionFailed(step: CamapsStep, now: Long): Boolean {
        val key = when (step) {
            is CamapsStep.Tap -> "tap:${step.label}"
            is CamapsStep.Fill -> {
                typed = false
                "fill"
            }
            else -> return false
        }
        if (key != lastFailedAction) {
            lastFailedAction = key
            failedActions = 0
        }
        if (++failedActions > MAX_ACTION_RETRIES) {
            finished = true
            return false
        }
        if (step is CamapsStep.Tap) {
            tapped -= step.label
            if (goal is CamapsGoal.AddMeal && goal.kind.pattern.containsMatchIn(step.label)) {
                selectedAddMealKind = false
            }
            if (goal == CamapsGoal.ReadInfo && step.label == DISMISS_PUMP_INFO_LABEL) {
                capturedPumpInfo = false
            }
        }
        finished = false
        retryAfter = now + RETRY_DELAY_MILLIS
        return true
    }

    /** Like [meal], but stops once the carbs field is open, leaving the typing to the user. */
    private fun mealEntry(screen: ScreenNode): CamapsStep {
        if (carbFields(screen).isNotEmpty()) {
            finished = true
            return CamapsStep.Done("the carbs field is open")
        }
        if (hasField(screen)) return giveUp("a form with no field for carbs")
        return tapOnce(
            buttons(screen).ifEmpty { listOfNotNull(tab(screen, 1)) }
                .sortedBy { (_, label) -> NAVIGATION.indexOfFirst { it.containsMatchIn(label) } },
        )
    }

    /** Opens CamAPS FX's Information (`i`) dialog on the home tab, closes it once read, then completes. */
    private fun readInfo(screen: ScreenNode): CamapsStep {
        val showingPumpInfo = PumpInfo.parse(allTexts(screen), 0L) != null
        if (showingPumpInfo) {
            if (capturedPumpInfo) return CamapsStep.Wait
            val dismiss = infoDismissButton(screen)
            if (dismiss != null) {
                val step = tapOnce(listOf(dismiss), MAX_TAPS_READ_INFO)
                if (step is CamapsStep.Tap) capturedPumpInfo = true
                return step
            }
            finished = true
            return CamapsStep.Done("pump info read")
        }
        if (capturedPumpInfo) {
            finished = true
            return CamapsStep.Done("pump info read")
        }
        if (!hasField(screen) && !isHomeScreen(screen)) {
            homeTab(screen)?.let { return tapOnce(listOf(it), MAX_TAPS_READ_INFO) }
        }
        infoButton(screen)?.let { return tapOnce(listOf(it), MAX_TAPS_READ_INFO) }
        if (!hasField(screen)) {
            val home = homeTab(screen) ?: tab(screen, 0)
            if (home != null) return tapOnce(listOf(home), MAX_TAPS_READ_INFO)
        }
        return CamapsStep.Wait
    }

    /**
     * Navigates CamAPS FX's main menu → "Add meal" → [kind], then stops at the
     * carbs field (prefilling [grams] when provided, never confirming). Never
     * fills a carbs field unless [kind] was selected or is named on screen.
     */
    private fun addMeal(kind: AddMealKind, grams: Int?, screen: ScreenNode): CamapsStep {
        val onKindScreen = selectedAddMealKind || texts(screen).any { kind.pattern.containsMatchIn(it) }
        val fields = carbFields(screen)
        if (fields.size > 1) return giveUp("${fields.size} fields look like carbs")
        fields.singleOrNull()?.let { field ->
            if (!onKindScreen) return giveUp("carbs form is not ${kind.label}")
            if (grams == null) {
                finished = true
                return CamapsStep.Done("the carbs field is open")
            }
            if (typed) return CamapsStep.Wait
            typed = true
            finished = true
            return CamapsStep.Fill(field, grams.toString())
        }
        if (typed) return CamapsStep.Wait
        if (hasField(screen)) return giveUp("a form with no field for carbs")

        val options = matchingClickable(screen, kind.pattern)
        if (options.size > 1) return giveUp("${options.size} buttons read ${kind.label}")
        options.singleOrNull()?.let {
            val step = tapOnce(listOf(it), MAX_TAPS_ADD_MEAL)
            if (step is CamapsStep.Tap) selectedAddMealKind = true
            return step
        }

        val addMealButtons = matchingClickable(screen, ADD_MEAL)
        if (addMealButtons.size > 1) return giveUp("${addMealButtons.size} buttons read Add meal")
        addMealButtons.singleOrNull()?.let { return tapOnce(listOf(it), MAX_TAPS_ADD_MEAL) }

        val drawer = drawerButton(screen) ?: return CamapsStep.Wait
        return tapOnce(listOf(drawer), MAX_TAPS_ADD_MEAL)
    }

    private fun mode(name: String, screen: ScreenNode, now: Long): CamapsStep {
        // When Boost or Ease-off is already running, CamAPS FX's home screen shows its
        // countdown and a clickable Cancel icon instead of the Boost/Ease-off buttons.
        // Never tap Cancel; tell the user and leave CamAPS FX on its home screen.
        val observed = CamapsModeReader.observe(screen, now)
        if (observed is ModeObservation.Active) {
            finished = true
            val requested = CamapsMode.fromLabel(name)
            return if (requested == observed.active.mode) {
                CamapsStep.Done("$name is already on")
            } else {
                CamapsStep.Done("${observed.active.mode.label} is active — cancel it in CamAPS FX first")
            }
        }
        val wanted = Regex("""^\s*${name.replace("-", """[\s-]*""")}\s*$""", RegexOption.IGNORE_CASE)
        val found = mutableListOf<List<Int>>()
        walk(screen, emptyList(), null) { node, path, _ ->
            if (node.clickable && !node.editable && !CONTROLS.containsMatchIn(node.className.orEmpty()) &&
                wanted.matches(texts(node).joinToString(" ").trim())
            ) {
                found += path
            }
        }
        if (found.size > 1) return giveUp("${found.size} buttons read $name")
        // Boost's and Ease-off's own dialogs are where they're started: on a form or a
        // dialog, a button reading the mode's name may start it, so Rangemo taps nothing.
        if (hasField(screen)) return giveUp("a form, not the home screen")
        if (clickableLabels(screen).any { DISMISS.containsMatchIn(it) }) {
            return giveUp("a dialog, not the home screen")
        }
        found.singleOrNull()?.let {
            finished = true
            return CamapsStep.Tap(it, name)
        }
        return tapOnce(listOfNotNull(homeTab(screen)))
    }

    private fun meal(grams: Int, screen: ScreenNode): CamapsStep {
        val fields = carbFields(screen)
        if (fields.size > 1) return giveUp("${fields.size} fields look like carbs")
        fields.singleOrNull()?.let { field ->
            // Prefill only: typing the grams is the last thing Rangemo does. Confirm,
            // Next and delivering all stay with the user (SPEC.md §4.6).
            if (typed) return CamapsStep.Wait
            typed = true
            finished = true
            return CamapsStep.Fill(field, grams.toString())
        }
        if (typed) return CamapsStep.Wait

        // A form's buttons are where confirming lives: on a screen with any
        // field, Rangemo types into the carbs field or does nothing.
        if (hasField(screen)) return giveUp("a form with no field for carbs")

        return tapOnce(
            buttons(screen).ifEmpty { listOfNotNull(tab(screen, 1)) }
                .sortedBy { (_, label) -> NAVIGATION.indexOfFirst { it.containsMatchIn(label) } },
        )
    }

    /** Taps the first of [buttons] not tapped already, or waits. */
    private fun tapOnce(buttons: List<Pair<List<Int>, String>>, maxTaps: Int = MAX_TAPS): CamapsStep {
        val button = buttons.firstOrNull { (_, label) -> label !in tapped } ?: return CamapsStep.Wait
        if (tapped.size >= maxTaps) return giveUp("not there after $maxTaps taps")
        tapped += button.second
        return CamapsStep.Tap(button.first, button.second)
    }

    private fun giveUp(reason: String): CamapsStep {
        finished = true
        return CamapsStep.GiveUp(reason)
    }

    companion object {
        const val TIMEOUT_MILLIS = 20_000L
        const val MAX_TAPS = 3
        const val MAX_TAPS_ADD_MEAL = 4
        const val MAX_TAPS_READ_INFO = 4
        const val MAX_ACTION_RETRIES = 3
        const val RETRY_DELAY_MILLIS = 250L

        private val CARBS = Regex("""carb|meal|\bcho\b|\bgrams?\b|\(g\)""", RegexOption.IGNORE_CASE)

        /** Anything about insulin rules a field out: typing grams into a dose would be dangerous. */
        private val INSULIN = Regex("""insulin|bolus|dose|basal|\bunits?\b|\bu\b|\(u\)|iob""", RegexOption.IGNORE_CASE)

        /** The way to the meal screen, best first. */
        private val NAVIGATION = listOf(
            Regex("""meal|carb""", RegexOption.IGNORE_CASE),
            Regex("""bolus\s*(calculator|wizard)|calculator""", RegexOption.IGNORE_CASE),
            Regex("""(?<![a-z])bolus(?![a-z])""", RegexOption.IGNORE_CASE),
        )

        /**
         * Never tapped, even if it also reads like the way to the meal screen:
         * anything that acts, anything about a dose ("Bolus 2 U", "Give
         * bolus", "Bolus now"), and CamAPS FX's meal size presets, which enter
         * carbs when tapped. A bolus button with any number on it is [DOSED].
         */
        private val NEVER = Regex(
            """deliver|confirm|start|send|\bok\b|yes|apply|accept|save|done|next|continue|submit|""" +
                """boost|ease|stop|suspend|resume|cancel|delete|remove|auto\s*mode|prime|fill|""" +
                """basal|temp|alarm|alert|setting|pair|sensor|pump|units?\b|\bi?u\b|""" +
                """give|inject|dose|insulin|\bnow\b|size""",
            RegexOption.IGNORE_CASE,
        )

        /** A bolus button showing an amount ("Bolus 2.5") may deliver it. */
        private val DOSED = Regex("""bolus.*\d|\d.*bolus""", RegexOption.IGNORE_CASE)

        /** A button that closes a dialog: its presence means the screen is one. */
        private val DISMISS = Regex("""^\s*(cancel|close|not now|no|dismiss)\s*$""", RegexOption.IGNORE_CASE)

        /** Controls that change a value when tapped, never navigation. */
        private val CONTROLS = Regex("""SeekBar|Slider|Switch|CheckBox|RadioButton|ToggleButton|Spinner""")

        /** Editable fields that are about carbs and not about insulin. */
        fun carbFields(screen: ScreenNode): List<List<Int>> {
            val found = mutableListOf<List<Int>>()
            walk(screen, emptyList(), null) { node, path, parent ->
                if (!node.editable) return@walk
                val own = listOfNotNull(node.hint, node.description, node.viewId?.substringAfter(":id/"))
                val siblings = parent?.children.orEmpty().filter { it !== node }
                val labels = siblings.filter { !it.editable }.flatMap { texts(it) }
                val onlyField = siblings.none { it.editable }
                val context = own + labels
                if (context.any { INSULIN.containsMatchIn(it) }) return@walk
                val carbs = own.any { CARBS.containsMatchIn(it) } ||
                    (onlyField && labels.any { CARBS.containsMatchIn(it) })
                if (carbs) found += path
            }
            if (found.isEmpty()) {
                // A dialog with one field, titled for carbs, such as CamAPS FX's
                // "Carbohydrates" with its field hinted "Value". Anything about
                // insulin anywhere on screen rules it out.
                val fields = mutableListOf<List<Int>>()
                walk(screen, emptyList(), null) { node, path, _ -> if (node.editable) fields += path }
                val field = fields.singleOrNull()?.let { nodeAt(screen, it) }
                val all = texts(screen) + listOfNotNull(field?.hint, field?.viewId?.substringAfter(":id/"))
                if (fields.size == 1 && all.any { CARBS.containsMatchIn(it) } && all.none { INSULIN.containsMatchIn(it) }) {
                    found += fields.single()
                }
            }
            return found
        }

        private fun nodeAt(screen: ScreenNode, path: List<Int>) = path.fold(screen) { node, i -> node.children[i] }

        /** Clickable views and what they read, minus any that must never be tapped. */
        fun buttons(screen: ScreenNode): List<Pair<List<Int>, String>> {
            val found = mutableListOf<Pair<List<Int>, String>>()
            walk(screen, emptyList(), null) { node, path, parent ->
                if (!node.clickable || node.editable) return@walk
                if (CONTROLS.containsMatchIn(node.className.orEmpty())) return@walk
                val nodeText = texts(node).joinToString(" ").trim()
                var label = (texts(node) + listOfNotNull(node.viewId?.substringAfter(":id/")))
                    .joinToString(" ").trim()
                if (nodeText.isNotEmpty() && isValue(nodeText) && parent != null) {
                    // A value cell, such as CamAPS FX's Carbs "---", or "40" once carbs are
                    // entered, reads as the labels just before it, whatever it shows: on
                    // v1.4 those are two views, "Carbs" then "g CHO".
                    val before = parent.children.take(parent.children.indexOfFirst { it === node })
                        .asReversed()
                        .takeWhile { !it.clickable && texts(it).any { t -> t.any(Char::isLetter) } }
                        .asReversed()
                    if (before.isNotEmpty()) label = (before.flatMap { texts(it) } + label).joinToString(" ").trim()
                }
                if (label.isEmpty() || NEVER.containsMatchIn(label) || DOSED.containsMatchIn(label)) return@walk
                if (NAVIGATION.any { it.containsMatchIn(label) }) found += path to label
            }
            return found
        }

        /**
         * CamAPS FX v1.4's tabs are icons with no label: home, meal, bolus. With
         * exactly three unlabeled tabs, [index] 0 is home and 1 is meal.
         */
        fun tab(screen: ScreenNode, index: Int): Pair<List<Int>, String>? {
            val tabs = mutableListOf<Pair<List<Int>, ScreenNode>>()
            walk(screen, emptyList(), null) { node, path, _ ->
                if (node.className?.endsWith("ActionBar.Tab") == true) tabs += path to node
            }
            if (tabs.size != 3 || tabs.any { (_, tab) -> texts(tab).any { it.isNotBlank() } }) return null
            return tabs[index].first to "tab ${index + 1} of 3"
        }

        /** The home tab, either as CamAPS FX's labeled "Home" tab next to Bolus/Calibration or unlabeled tab 1 of 3. */
        fun homeTab(screen: ScreenNode): Pair<List<Int>, String>? =
            tab(screen, 0) ?: labeledHomeTab(screen)

        private fun labeledHomeTab(screen: ScreenNode): Pair<List<Int>, String>? {
            var found: Pair<List<Int>, String>? = null
            walk(screen, emptyList(), null) { node, path, parent ->
                if (found != null || !node.clickable || node.editable || parent == null) return@walk
                if (CONTROLS.containsMatchIn(node.className.orEmpty())) return@walk
                val label = texts(node).joinToString(" ").trim()
                if (!HOME_TAB.matches(label)) return@walk
                val hasSiblingTab = parent.children.any { sibling ->
                    sibling !== node && SIBLING_TAB.containsMatchIn(texts(sibling).joinToString(" "))
                }
                if (hasSiblingTab) found = path to label
            }
            return found
        }

        private fun isHomeScreen(screen: ScreenNode): Boolean =
            !hasField(screen) && labeledHomeTab(screen) == null && hasAutoMode(screen)

        private fun hasAutoMode(screen: ScreenNode): Boolean {
            var found = false
            walk(screen, emptyList(), null) { node, _, _ ->
                if (!found && !node.clickable && !node.editable) {
                    val text = listOfNotNull(node.text, node.description).joinToString(" ").trim()
                    if (AUTO_MODE.containsMatchIn(text)) found = true
                }
            }
            return found
        }

        private val HOME_TAB = Regex("""^\s*home\s*$""", RegexOption.IGNORE_CASE)
        private val SIBLING_TAB = Regex("""bolus|calibration""", RegexOption.IGNORE_CASE)
        private val AUTO_MODE = Regex("""^\s*auto\s*mode\b""", RegexOption.IGNORE_CASE)
        private val ADD_MEAL = Regex("""^\s*add\s*meal\s*$""", RegexOption.IGNORE_CASE)
        private val DRAWER = Regex("""open\s*navigation\s*drawer|navigation\s*drawer|open\s*options|main\s*menu|\bmenu\b""", RegexOption.IGNORE_CASE)
        private val DRAWER_EXCLUDE = Regex("""back|navigate\s*up|close|cancel""", RegexOption.IGNORE_CASE)
        private val INFO_BUTTON = Regex("""\binfo(rmation)?\b|ic_info|btn_info""", RegexOption.IGNORE_CASE)
        private val HELP_INFO_BUTTON = Regex("""^\s*help\s*$""", RegexOption.IGNORE_CASE)
        private val INFO_TITLE = Regex("""^\s*information\s*$""", RegexOption.IGNORE_CASE)
        private val DELIVERED_INFO_MESSAGE = Regex("""^\s*delivered\s+\d+(?:[.,]\d+)?\s*u\s+of\s+insulin\.?\s*$""", RegexOption.IGNORE_CASE)
        private val INFO_DISMISS_BUTTON = Regex("""acknowledge\s+and\s+dismiss|^\s*(close|dismiss)\s*$""", RegexOption.IGNORE_CASE)
        private const val DISMISS_PUMP_INFO_LABEL = "Acknowledge and dismiss (pump info)"
        private const val DISMISS_DELIVERED_LABEL = "Acknowledge and dismiss (delivered)"

        /** Clickable non-editable views whose text matches [pattern] and isn't forbidden by [NEVER]/[DOSED]. */
        fun matchingClickable(screen: ScreenNode, pattern: Regex): List<Pair<List<Int>, String>> {
            val found = mutableListOf<Pair<List<Int>, String>>()
            walk(screen, emptyList(), null) { node, path, _ ->
                if (!node.clickable || node.editable) return@walk
                if (CONTROLS.containsMatchIn(node.className.orEmpty())) return@walk
                val label = texts(node).joinToString(" ").trim()
                if (label.isEmpty() || NEVER.containsMatchIn(label) || DOSED.containsMatchIn(label)) return@walk
                if (pattern.containsMatchIn(label)) found += path to label
            }
            return found
        }

        /**
         * CamAPS FX home screen's `(i)` information icon button.
         *
         * In CamAPS FX v1.4 (`1.4(195).101`), resource IDs are obfuscated to numbers
         * and the `(i)` button carries contentDescription `"Help"` (just like the
         * Bolus calculator's Help button), so `"Help"` is matched only on the Home screen.
         */
        fun infoButton(screen: ScreenNode): Pair<List<Int>, String>? {
            val explicit = mutableListOf<Pair<List<Int>, String>>()
            val homeHelp = mutableListOf<Pair<List<Int>, String>>()
            val onHome = isHomeScreen(screen)
            walk(screen, emptyList(), null) { node, path, _ ->
                if (!node.clickable || node.editable) return@walk
                if (CONTROLS.containsMatchIn(node.className.orEmpty())) return@walk
                val textLabel = texts(node).joinToString(" ").trim()
                val label = (texts(node) + listOfNotNull(node.viewId?.substringAfter(":id/")))
                    .joinToString(" ").trim()
                if (label.isEmpty() || NEVER.containsMatchIn(label) || DOSED.containsMatchIn(label)) return@walk
                if (INFO_BUTTON.containsMatchIn(label)) {
                    explicit += path to label
                } else if (onHome && HELP_INFO_BUTTON.matches(textLabel)) {
                    homeHelp += path to label
                }
            }
            return if (explicit.isNotEmpty()) explicit.singleOrNull() else homeHelp.singleOrNull()
        }

        /** Dismiss (`×`) button on CamAPS FX's Information dialog once pump info has been read. */
        fun infoDismissButton(screen: ScreenNode): Pair<List<Int>, String>? =
            singleDismissButton(screen, DISMISS_PUMP_INFO_LABEL)

        /**
         * Dismiss (`×`) button on CamAPS FX's stale informational "Delivered X U of insulin."
         * popup, which can linger over the home screen after an earlier bolus and block
         * shortcuts. Strictly requires no other text, no editable fields, and no other buttons,
         * so alarms, warnings, and confirmation prompts can never match.
         */
        fun staleDeliveredPopupDismiss(screen: ScreenNode): Pair<List<Int>, String>? {
            val dismiss = singleDismissButton(screen, DISMISS_DELIVERED_LABEL) ?: return null
            val nonButtonTexts = mutableListOf<String>()
            walk(screen, emptyList(), null) { node, _, _ ->
                if (!node.clickable) {
                    node.text?.trim()?.takeIf { it.isNotEmpty() }?.let(nonButtonTexts::add)
                    node.description?.trim()?.takeIf { it.isNotEmpty() && it != node.text?.trim() }?.let(nonButtonTexts::add)
                }
            }
            val hasTitle = nonButtonTexts.any { INFO_TITLE.matches(it) }
            val hasDelivered = nonButtonTexts.any { DELIVERED_INFO_MESSAGE.matches(it) }
            val allExpected = nonButtonTexts.all { INFO_TITLE.matches(it) || DELIVERED_INFO_MESSAGE.matches(it) }
            return dismiss.takeIf { hasTitle && hasDelivered && allExpected }
        }

        private fun singleDismissButton(screen: ScreenNode, stepLabel: String): Pair<List<Int>, String>? {
            if (hasField(screen)) return null
            val clickables = mutableListOf<Pair<List<Int>, ScreenNode>>()
            walk(screen, emptyList(), null) { node, path, _ ->
                if (node.clickable && !node.editable) clickables += path to node
            }
            val (path, node) = clickables.singleOrNull() ?: return null
            if (CONTROLS.containsMatchIn(node.className.orEmpty())) return null
            val textLabel = texts(node).joinToString(" ").trim()
            if (!INFO_DISMISS_BUTTON.containsMatchIn(textLabel)) return null
            return path to stepLabel
        }

        /** Main menu / navigation drawer button when not inside a dialog. */
        fun drawerButton(screen: ScreenNode): Pair<List<Int>, String>? {
            if (clickableLabels(screen).any { DISMISS.containsMatchIn(it) } && !isHomeScreen(screen)) return null
            val found = mutableListOf<Pair<List<Int>, String>>()
            walk(screen, emptyList(), null) { node, path, _ ->
                if (!node.clickable || node.editable) return@walk
                if (CONTROLS.containsMatchIn(node.className.orEmpty())) return@walk
                val label = (texts(node) + listOfNotNull(node.viewId?.substringAfter(":id/")))
                    .joinToString(" ").trim()
                if (label.isEmpty() || NEVER.containsMatchIn(label) || DRAWER_EXCLUDE.containsMatchIn(label)) return@walk
                if (DRAWER.containsMatchIn(label)) found += path to label
            }
            return found.singleOrNull()
        }

        /** Only a value: digits, dashes, and at most a carbs unit ("---", "40", "40 g", "12.5g"). */
        private fun isValue(text: String): Boolean = text.replace(VALUE_UNIT, "").none { it.isLetter() }

        private val VALUE_UNIT = Regex("""(?<=[\d\s-])(g|grams?)\b""", RegexOption.IGNORE_CASE)

        private fun clickableLabels(screen: ScreenNode): List<String> {
            val found = mutableListOf<String>()
            walk(screen, emptyList(), null) { node, _, _ ->
                if (node.clickable && !node.editable) found += texts(node).joinToString(" ").trim()
            }
            return found
        }

        private fun hasField(node: ScreenNode): Boolean = node.editable || node.children.any { hasField(it) }

        fun allTexts(node: ScreenNode): List<String> = texts(node)

        private fun texts(node: ScreenNode): List<String> =
            listOfNotNull(node.text, node.description) + node.children.flatMap { texts(it) }

        private fun walk(
            node: ScreenNode,
            path: List<Int>,
            parent: ScreenNode?,
            visit: (ScreenNode, List<Int>, ScreenNode?) -> Unit,
        ) {
            visit(node, path, parent)
            node.children.forEachIndexed { i, child -> walk(child, path + i, node, visit) }
        }
    }
}

/**
 * Stops the same shortcut running twice within [WINDOW_MILLIS] (SPEC.md §4.6):
 * a double tap, or a second meal entered by mistake. Any meal counts as the
 * same shortcut, whatever its grams.
 */
object RepeatGuard {
    const val WINDOW_MILLIS = 60_000L

    fun key(goal: CamapsGoal): String = when (goal) {
        is CamapsGoal.Meal -> "meal"
        is CamapsGoal.Mode -> goal.name.lowercase()
        CamapsGoal.MealEntry -> "meal-entry"
        is CamapsGoal.AddMeal -> "add-meal-${goal.kind.name.lowercase()}"
        CamapsGoal.ReadInfo -> "read-info"
    }

    /** Whether a shortcut last run at [last] may run again at [now]. A clock set back allows it. */
    fun allows(last: Long?, now: Long): Boolean = last == null || now < last || now - last >= WINDOW_MILLIS
}
