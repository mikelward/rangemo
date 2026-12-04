package app.rangemo

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.rangemo.core.AddMealKind
import app.rangemo.core.CamapsGoal
import app.rangemo.core.CamapsMode
import app.rangemo.core.KetoneConfig
import app.rangemo.core.KetoneLevel
import app.rangemo.core.Ketones
import app.rangemo.core.PumpCalloutSeverity
import app.rangemo.core.PumpInfo
import app.rangemo.core.SupplyKind
import app.rangemo.core.SupplyState
import app.rangemo.core.SupplyTracker
import app.rangemo.core.TreatFocus
import app.rangemo.core.TreatPolicy
import app.rangemo.core.rate
import app.rangemo.core.rateLabel
import app.rangemo.core.reading
import kotlinx.coroutines.delay

/**
 * Full-screen treatment picker opened from the home screen's "Treat" button
 * or a glucose alert notification. Reorders Low and High sections so the most
 * relevant treatment for the current reading appears highlighted at the top,
 * shows fresh CamAPS FX pump info (IOB, infusion rate, reservoir, battery),
 * tracks Site / Insulin / Sensor ages, lets you record blood ketones, and keeps
 * Help one tap away. Never confirms or delivers insulin (SPEC.md §4.6).
 */
@Composable
fun TreatScreen(
    state: GlucoseState,
    onBack: () -> Unit,
    onHypo: (Int?) -> Unit,
    onOtherMeal: () -> Unit,
    onMode: (CamapsGoal.Mode) -> Unit,
    onSiteChanged: () -> Unit,
    onSupplyChanged: (Set<SupplyKind>) -> Unit = { if (SupplyKind.SITE in it) onSiteChanged() },
    onKetones: (Double) -> Unit = {},
    onReadPumpInfo: () -> Unit = {},
    onWait: (() -> Unit)? = null,
    /** How long Wait quiets the alarm, shown on the button. */
    waitMinutes: Int = app.rangemo.core.LowAlertConfig.DEFAULT_SNOOZE_MINUTES,
    onHelp: () -> Unit = {},
    clock: () -> Long = System::currentTimeMillis,
    ticking: Boolean = true,
) {
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(ticking) {
        if (!ticking) return@LaunchedEffect
        while (true) {
            delay(15_000L)
            now = clock()
        }
    }
    var showingKetones by rememberSaveable { mutableStateOf(false) }
    var showingChangeSite by rememberSaveable { mutableStateOf(false) }
    val latest = state.latest
    val stale = latest != null && now - latest.timeMillis > TreatPolicy.DEFAULT_STALE_MILLIS
    val focus = TreatPolicy.focus(latest, state.trend, state.lowConfig, state.highConfig, now)
    val activeBoost = state.activeMode?.takeIf { it.mode == CamapsMode.BOOST && it.isActive(now) } != null

    if (showingKetones) {
        KetonesDialog(
            config = state.ketoneConfig,
            now = now,
            onRecord = onKetones,
            onHelp = {
                showingKetones = false
                onHelp()
            },
            onDismiss = { showingKetones = false },
        )
    }

    if (showingChangeSite) {
        ChangeSiteDialog(
            siteAgeMillis = SupplyTracker.ageMillis(state.supplies, SupplyKind.SITE, now),
            onConfirm = {
                showingChangeSite = false
                onSiteChanged()
            },
            onDismiss = { showingChangeSite = false },
        )
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            RangemoAppBar(title = "Treat", onBack = onBack)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (latest != null) {
                    CurrentReadingStrip(state = state, stale = stale, now = now)
                }

                PumpInfoCard(
                    state = state,
                    now = now,
                    readOnly = false,
                    onReadPumpInfo = onReadPumpInfo,
                )

                val sections: List<@Composable () -> Unit> = when (focus) {
                    TreatFocus.HIGH -> listOf(
                        {
                            HighSection(
                                highlighted = true,
                                activeBoost = activeBoost,
                                onMode = onMode,
                                onOtherMeal = onOtherMeal,
                                onChangeSite = { showingChangeSite = true },
                                onTestKetones = { showingKetones = true },
                            )
                        },
                        { LowSection(highlighted = false, onHypo = onHypo, onMode = onMode) },
                    )
                    TreatFocus.LOW, TreatFocus.NEUTRAL -> listOf(
                        { LowSection(highlighted = focus == TreatFocus.LOW, onHypo = onHypo, onMode = onMode) },
                        {
                            HighSection(
                                highlighted = false,
                                activeBoost = activeBoost,
                                onMode = onMode,
                                onOtherMeal = onOtherMeal,
                                onChangeSite = { showingChangeSite = true },
                                onTestKetones = { showingKetones = true },
                            )
                        },
                    )
                }
                sections.forEach { it() }

                SuppliesSection(
                    supplies = state.supplies,
                    now = now,
                    onSupplyChanged = onSupplyChanged,
                )

                if (onWait != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onWait,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Wait ${app.rangemo.core.minutesText(waitMinutes)}", maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = onHelp,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = LowColor),
                        ) {
                            Text("Help", maxLines = 1, softWrap = false)
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = onHelp,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = LowColor),
                    ) {
                        Text("Help", maxLines = 1, softWrap = false)
                    }
                }

                Text(
                    "Hypo, Boost and Ease-off open CamAPS FX, where you check and confirm.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

/**
 * Full-screen meal picker opened from the home screen's "Meal" button:
 * upfront Meal bolus presets (default 20 g, 30 g, 40 g, configurable in
 * Settings, plus Other) and CamAPS FX's Add meal options (Slow / fatty,
 * Snack). Never confirms or delivers insulin.
 */
@Composable
fun MealScreen(
    state: GlucoseState,
    onBack: () -> Unit,
    onMeal: (Int) -> Unit,
    onOtherMeal: () -> Unit,
    onAddMeal: (AddMealKind) -> Unit,
    clock: () -> Long = System::currentTimeMillis,
    ticking: Boolean = true,
) {
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(ticking) {
        if (!ticking) return@LaunchedEffect
        while (true) {
            delay(15_000L)
            now = clock()
        }
    }
    val latest = state.latest
    val stale = latest != null && now - latest.timeMillis > TreatPolicy.DEFAULT_STALE_MILLIS

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            RangemoAppBar(title = "Meal", onBack = onBack)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (latest != null) {
                    CurrentReadingStrip(state = state, stale = stale, now = now)
                }
                MealBolusSection(
                    mealPresets = state.mealPresets,
                    onMeal = onMeal,
                    onOtherMeal = onOtherMeal,
                )
                AddMealSection(onAddMeal = onAddMeal)
                Text(
                    "These open CamAPS FX, where you check and confirm the dose.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun CurrentReadingStrip(state: GlucoseState, stale: Boolean, now: Long) {
    val latest = state.latest ?: return
    val color = if (stale) MaterialTheme.colorScheme.onSurfaceVariant else rangeColor(latest.mmol)
    val age = DateUtils.getRelativeTimeSpanString(
        latest.timeMillis,
        now,
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            state.unit.reading(latest),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            color = color,
        )
        Text(
            state.unit.label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.trend?.let { trend ->
            Icon(
                painterResource(trend.arrow.drawable()),
                contentDescription = trend.arrow.label,
                tint = color,
                modifier = Modifier.size(24.dp),
            )
            Text(
                "${state.unit.rate(trend.mmolPerMinute)} ${state.unit.rateLabel}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.weight(1f))
        Text(
            age,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TreatSectionCard(
    title: String,
    subtitle: String? = null,
    highlighted: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = if (highlighted) {
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    } else {
        CardDefaults.cardColors()
    }
    Card(modifier = Modifier.fillMaxWidth(), colors = colors) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

@Composable
private fun LowSection(
    highlighted: Boolean,
    onHypo: (Int?) -> Unit,
    onMode: (CamapsGoal.Mode) -> Unit,
) {
    TreatSectionCard(
        title = if (highlighted) "Suggested · Low" else "Low",
        subtitle = "Marks Treated low in Rangemo and opens CamAPS FX → Hypoglycaemia treatment.",
        highlighted = highlighted,
    ) {
        val hypoButtons: List<Pair<String, () -> Unit>> = TreatPolicy.HYPO_PRESETS_GRAMS.map { grams ->
            "$grams g" to { onHypo(grams) }
        } + ("Other" to { onHypo(null) })
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            hypoButtons.forEach { (label, action) ->
                if (highlighted) {
                    Button(onClick = action, modifier = Modifier.weight(1f)) {
                        Text(label, maxLines = 1, softWrap = false)
                    }
                } else {
                    FilledTonalButton(onClick = action, modifier = Modifier.weight(1f)) {
                        Text(label, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        OutlinedButton(
            onClick = { onMode(CamapsGoal.EASE_OFF) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Ease-off", maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun HighSection(
    highlighted: Boolean,
    activeBoost: Boolean,
    onMode: (CamapsGoal.Mode) -> Unit,
    onOtherMeal: () -> Unit,
    onChangeSite: () -> Unit,
    onTestKetones: () -> Unit,
) {
    TreatSectionCard(
        title = if (highlighted) "Suggested · High" else "High",
        subtitle = if (activeBoost) "Boost is already on — bolus or check your site." else null,
        highlighted = highlighted,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val camapsLabel = if (activeBoost) "Bolus" else "Boost"
            val camapsAction = if (activeBoost) onOtherMeal else {
                { onMode(CamapsGoal.BOOST) }
            }
            OutlinedButton(onClick = camapsAction, modifier = Modifier.weight(1f)) {
                Text(camapsLabel, maxLines = 1, softWrap = false)
            }
            OutlinedButton(onClick = onChangeSite, modifier = Modifier.weight(1f)) {
                Text("Change site", maxLines = 1, softWrap = false)
            }
        }
        OutlinedButton(
            onClick = onTestKetones,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Test ketones", maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun ChangeSiteDialog(
    siteAgeMillis: Long?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val body = if (siteAgeMillis != null) {
        "Site is ${SupplyTracker.formatAge(siteAgeMillis)} old. Check for kinks, leaks or redness, then tap Changed once the new site is in."
    } else {
        "Check for kinks, leaks or redness, then tap Changed once the new site is in."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change site") },
        text = { Text(body) },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Changed") }
        },
    )
}

@Composable
private fun MealBolusSection(
    mealPresets: app.rangemo.core.MealPresets,
    onMeal: (Int) -> Unit,
    onOtherMeal: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    TreatSectionCard(title = "Meal bolus") {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val perRow = if (maxWidth >= 216.dp + 160.dp * fontScale) 4 else 2
            val meals: List<Pair<String, () -> Unit>> = mealPresets.normalized().grams.map { grams ->
                "$grams g" to { onMeal(grams) }
            } + ("Other" to onOtherMeal)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                meals.chunked(perRow).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (label, action) ->
                            FilledTonalButton(onClick = action, modifier = Modifier.weight(1f)) {
                                Text(label, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddMealSection(onAddMeal: (AddMealKind) -> Unit) {
    TreatSectionCard(
        title = "Add meal (no upfront bolus)",
        subtitle = "Opens CamAPS FX's Add meal menu for slow or unbolused carbs.",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onAddMeal(AddMealKind.SLOW) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Slow / fatty", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = { onAddMeal(AddMealKind.SNACK) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Snack", maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun SuppliesSection(
    supplies: SupplyState,
    now: Long,
    onSupplyChanged: (Set<SupplyKind>) -> Unit,
) {
    TreatSectionCard(
        title = "Supplies",
        subtitle = "Tap what you just changed.",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SupplyKind.entries.forEach { kind ->
                val age = SupplyTracker.ageMillis(supplies, kind, now)
                val due = SupplyTracker.isDue(supplies, kind, now)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        kind.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        age?.let { SupplyTracker.formatAge(it) } ?: "Not set",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (due) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (due) HighColor else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onSupplyChanged(setOf(SupplyKind.SITE)) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Site", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = { onSupplyChanged(setOf(SupplyKind.INSULIN)) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Insulin", maxLines = 1, softWrap = false)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onSupplyChanged(setOf(SupplyKind.SITE, SupplyKind.INSULIN)) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Site + Insulin", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = { onSupplyChanged(setOf(SupplyKind.SENSOR)) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Sensor", maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun KetonesDialog(
    config: KetoneConfig,
    now: Long,
    onRecord: (Double) -> Unit,
    onHelp: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var recordedMmol by rememberSaveable { mutableStateOf<Double?>(null) }
    var recordedAt by rememberSaveable { mutableStateOf<Long?>(null) }
    val recorded = recordedMmol
    val recordedTime = recordedAt
    val stale = recordedTime != null && now - recordedTime > TreatPolicy.DEFAULT_STALE_MILLIS
    LaunchedEffect(stale) {
        if (stale) onDismiss()
    }
    if (stale) return
    if (recorded != null && recordedTime != null && !stale) {
        val level = Ketones.level(recorded, config)
        val color = when (level) {
            KetoneLevel.URGENT -> LowColor
            KetoneLevel.CAUTION -> HighColor
            KetoneLevel.NORMAL -> MaterialTheme.colorScheme.onSurface
        }
        val age = DateUtils.getRelativeTimeSpanString(
            recordedTime,
            now,
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE,
        ).toString()
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    "Ketones: ${Ketones.format(recorded)}",
                    color = color,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Recorded $age",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(Ketones.guidance(level, config))
                }
            },
            dismissButton = if (level == KetoneLevel.URGENT) {
                {
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
            } else {
                null
            },
            confirmButton = {
                if (level == KetoneLevel.URGENT) {
                    Button(
                        onClick = onHelp,
                        colors = ButtonDefaults.buttonColors(containerColor = LowColor),
                    ) {
                        Text("Help")
                    }
                } else {
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
            },
        )
        return
    }

    val parsed = Ketones.parse(draft)
    val previewLevel = parsed?.let { Ketones.level(it, config) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Test ketones") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Enter your blood ketone meter reading.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Ketones (mmol/L)") },
                    placeholder = { Text("e.g. 0.4") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (previewLevel != null) {
                    val previewColor = when (previewLevel) {
                        KetoneLevel.URGENT -> LowColor
                        KetoneLevel.CAUTION -> HighColor
                        KetoneLevel.NORMAL -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        Ketones.guidance(previewLevel, config),
                        style = MaterialTheme.typography.bodySmall,
                        color = previewColor,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(
                enabled = parsed != null,
                onClick = {
                    val value = parsed ?: return@TextButton
                    onRecord(value)
                    if (Ketones.level(value, config) == KetoneLevel.NORMAL) {
                        onDismiss()
                    } else {
                        recordedMmol = value
                        recordedAt = now
                    }
                },
            ) {
                Text("Record")
            }
        },
    )
}

@Composable
internal fun PumpInfoCard(
    state: GlucoseState,
    now: Long,
    readOnly: Boolean,
    onReadPumpInfo: () -> Unit,
) {
    val info = state.pumpInfo?.takeIf { it.isFresh(now) }
    if (info == null) {
        if (readOnly) return
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Pump info", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "IOB, infusion rate, reservoir & battery",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = onReadPumpInfo) {
                    Text("Read", maxLines = 1, softWrap = false)
                }
            }
        }
        return
    }

    val age = DateUtils.getRelativeTimeSpanString(
        info.capturedAt,
        now,
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
    val callouts = PumpInfo.callouts(
        info = info,
        latest = state.latest,
        trend = state.trend,
        lowConfig = state.lowConfig,
        highConfig = state.highConfig,
        supplies = state.supplies,
        now = now,
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Pump info", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Read $age",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!readOnly) {
                    OutlinedButton(onClick = onReadPumpInfo) {
                        Text("Refresh", maxLines = 1, softWrap = false)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                info.activeInsulinUnits?.let { iob ->
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Active insulin",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            PumpInfo.formatUnits(iob),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                info.infusionRateUnitsPerHour?.let { rate ->
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Infusion",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            PumpInfo.formatRate(rate),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                info.reservoirUnits?.let { res ->
                    val lowRes = res <= PumpInfo.LOW_RESERVOIR_UNITS
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Reservoir",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "$res U",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (lowRes) HighColor else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            val meta = listOfNotNull(
                info.lastBolusUnits?.let { u ->
                    val ago = info.effectiveLastBolusAgo(now)?.let { " ($it)" } ?: ""
                    "Last bolus: ${PumpInfo.formatUnits(u)}$ago"
                },
                info.batteryPercent?.let { "Battery $it%" },
                info.effectivePumpConnectMinutesAgo(now)?.let { "Pump $it min ago" },
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            callouts.forEach { callout ->
                Text(
                    callout.text,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (callout.severity == PumpCalloutSeverity.WARN) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (callout.severity == PumpCalloutSeverity.WARN) HighColor else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
