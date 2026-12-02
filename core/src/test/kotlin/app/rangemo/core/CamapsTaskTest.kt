package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CamapsTaskTest {
    private fun screen(vararg children: ScreenNode) = ScreenNode(className = "FrameLayout", children = children.toList())
    private fun button(text: String, id: String? = null) = ScreenNode(text = text, viewId = id, clickable = true)
    private fun field(hint: String? = null, id: String? = null) = ScreenNode(hint = hint, viewId = id, editable = true)
    private fun label(text: String) = ScreenNode(text = text)
    private fun row(vararg children: ScreenNode) = ScreenNode(className = "LinearLayout", children = children.toList())

    private val home = screen(label("Auto mode"), button("Boost"), button("Ease-off"), button("Bolus"))
    private val mealForm = screen(
        row(label("Carbohydrates (g)"), field()),
        row(label("Insulin (U)"), field()),
        button("Deliver"),
    )

    @Test fun `types the grams into a form and leaves the rest to the user`() {
        val fill = CamapsTask(CamapsGoal.Meal(61), startedAt = 0)
        assertEquals(CamapsStep.Fill(listOf(0, 1), "61"), fill.next(mealForm, now = 1_000))
        assertTrue(fill.finished)
        assertEquals(CamapsStep.Wait, fill.next(mealForm, now = 2_000))
    }

    @Test fun `finds the field by its own hint or id`() {
        assertEquals(listOf(listOf(1)), CamapsTask.carbFields(screen(label("Meal"), field(hint = "Carbs"))))
        assertEquals(listOf(listOf(0)), CamapsTask.carbFields(screen(field(id = "pkg:id/meal_grams"), field(id = "pkg:id/note"))))
    }

    @Test fun `never takes a field about insulin`() {
        assertEquals(emptyList<List<Int>>(), CamapsTask.carbFields(screen(row(label("Meal bolus (U)"), field()))))
        assertEquals(emptyList<List<Int>>(), CamapsTask.carbFields(screen(field(hint = "Carbs"), label("units"))))
    }

    @Test fun `a label shared by two fields marks neither`() {
        assertEquals(emptyList<List<Int>>(), CamapsTask.carbFields(screen(label("Carbs"), field(), field())))
    }

    @Test fun `gives up when two fields look like carbs`() {
        val fill = CamapsTask(CamapsGoal.Meal(20), startedAt = 0)
        val step = fill.next(screen(field(hint = "Carbs"), field(hint = "Meal")), now = 0)
        assertEquals(CamapsStep.GiveUp("2 fields look like carbs"), step)
        assertTrue(fill.finished)
    }

    @Test fun `taps through to the meal screen, best match first`() {
        val fill = CamapsTask(CamapsGoal.Meal(40), startedAt = 0)
        val menu = screen(button("History"), button("Bolus"), button("Meal"))
        assertEquals(CamapsStep.Tap(listOf(2), "Meal"), fill.next(menu, now = 0))
        assertEquals(CamapsStep.Tap(listOf(1), "Bolus"), fill.next(menu, now = 100))
        assertEquals(CamapsStep.Fill(listOf(0, 1), "40"), fill.next(mealForm, now = 200))
    }

    @Test fun `reads a button's label from its children and id`() {
        val icon = ScreenNode(clickable = true, viewId = "pkg:id/btn_bolus", children = listOf(ScreenNode(description = "icon")))
        assertEquals(listOf(listOf(0) to "icon btn_bolus"), CamapsTask.buttons(screen(icon)))
        val calculator = ScreenNode(clickable = true, children = listOf(label("Bolus calculator")))
        assertEquals(listOf(listOf(0) to "Bolus calculator"), CamapsTask.buttons(screen(calculator)))
    }

    @Test fun `never taps anything that confirms, doses or changes a setting`() {
        val dangerous = listOf(
            "Deliver bolus", "Confirm bolus", "Start bolus", "OK", "Boost", "Ease-off", "Stop insulin",
            "Bolus settings", "Meal: save", "Next", "Bolus 2 units", "Auto mode",
            "Bolus 2U", "Bolus 2.5", "2 U bolus", "Give bolus", "Bolus now", "Inject", "Insulin",
            "Small meal size", "Very large meal size",
        )
        dangerous.forEach { text ->
            assertEquals(text, emptyList<Pair<List<Int>, String>>(), CamapsTask.buttons(screen(button(text))))
        }
        assertEquals(emptyList<Pair<List<Int>, String>>(), CamapsTask.buttons(screen(label("Bolus"), field(hint = "Bolus"))))
    }

    @Test fun `never taps on a form, even one with a meal button`() {
        val fill = CamapsTask(CamapsGoal.Meal(20), startedAt = 0)
        val form = screen(row(label("Insulin"), field()), button("Meal"))
        assertEquals(CamapsStep.GiveUp("a form with no field for carbs"), fill.next(form, now = 0))
    }

    @Test fun `taps each button once, then at most three`() {
        val fill = CamapsTask(CamapsGoal.Meal(20), startedAt = 0)
        val menu = screen(button("Meal"))
        assertTrue(fill.next(menu, 0) is CamapsStep.Tap)
        assertEquals(CamapsStep.Wait, fill.next(menu, 10))
        assertFalse(fill.finished)

        val many = CamapsTask(CamapsGoal.Meal(20), startedAt = 0)
        listOf("Meal", "Carbs", "Bolus").forEach { assertTrue(many.next(screen(button(it)), 0) is CamapsStep.Tap) }
        assertEquals(CamapsStep.GiveUp("not there after 3 taps"), many.next(screen(button("Bolus calculator")), 0))
    }

    @Test fun `gives up after the timeout`() {
        val fill = CamapsTask(CamapsGoal.Meal(20), startedAt = 0)
        assertEquals(CamapsStep.Wait, fill.next(home.copy(children = emptyList()), CamapsTask.TIMEOUT_MILLIS))
        assertEquals(CamapsStep.GiveUp("not there within 20 s"), fill.next(home, CamapsTask.TIMEOUT_MILLIS + 1))
    }

    @Test fun `logs the screen's structure with every digit masked`() {
        val node = ScreenNode(
            className = "android.widget.FrameLayout",
            children = listOf(
                ScreenNode(text = "6.4\nmmol/L", viewId = "pkg:id/bg"),
                ScreenNode(description = "Bolus 2U", hint = "Carbs 45", clickable = true, editable = true),
            ),
        )
        assertEquals(
            "FrameLayout\n  #bg \"#.# mmol/L\"\n  [Bolus #U] {Carbs ##} clickable editable\n",
            node.describe(),
        )
    }

    // CamAPS FX v1.4, from the maintainer's phone: home, the meal tab, and the
    // Carbohydrates dialog its Carbs cell opens.
    private fun tab() = ScreenNode(className = "androidx.appcompat.app.ActionBar.Tab", clickable = true,
        children = listOf(ScreenNode(className = "android.widget.ImageView")))
    private val tabs = row(tab(), tab(), tab())
    private val camapsHome = screen(
        ScreenNode(description = "Open navigation drawer", clickable = true), label("CamAPS FX"), tabs,
        label("5.8"), label("mmol/L"), button("Boost"), button("Ease-off"),
        row(label("Auto mode"), label("On"), ScreenNode(className = "android.widget.Switch", clickable = true)),
    )
    private val camapsMeal = screen(
        label("CamAPS FX"), tabs, label("Meal size"),
        ScreenNode(className = "android.widget.SeekBar", clickable = true, description = "Meal size"),
        row(
            row(label("Glucose"), label("mmol/L")), button("5.8"), label("="), label("0.0"),
            row(label("Carbs"), label("g CHO")), button("---"), label("="), label("0.0"),
        ),
        label("0.0"), label("Total Units"), button("Cancel"), button("Next"),
    )
    private val camapsDialog = screen(
        label("Carbohydrates"), ScreenNode(description = "Close", clickable = true),
        row(field(hint = "Value")), label("g CHO"), button("Cancel"), button("Confirm"),
    )

    // CamAPS FX v1.4 (1.4(195).101) as the maintainer's phone reported it in a bug report:
    // labeled tabs, the current one not clickable, and a flat meal screen.
    private fun desc(d: String, clickable: Boolean = true) = ScreenNode(className = "LinearLayout", description = d, clickable = clickable)
    private fun realTabs(current: Int) = ScreenNode(
        className = "HorizontalScrollView",
        children = listOf("Home", "Bolus calculator", "Calibration").mapIndexed { i, d -> desc(d, clickable = i != current) },
    )
    private val realHome = screen(
        ScreenNode(className = "ImageButton", description = "Open options", clickable = true), label("CamAPS FX"),
        ScreenNode(className = "DrawerLayout", children = listOf(ScreenNode(children = listOf(
            realTabs(0),
            ScreenNode(className = "FrameLayout", children = listOf(
                label("8.3"), label("mmol/L"), label("Boost"), label("01:23:45"),
                ScreenNode(className = "ImageButton", description = "Cancel", clickable = true),
                ScreenNode(className = "android.widget.Switch", clickable = true), label("Auto mode"), label("On"),
            )),
        )))),
    )
    private fun realMeal(carbs: String) = screen(
        ScreenNode(className = "ImageButton", description = "Open options", clickable = true), label("CamAPS FX"),
        ScreenNode(className = "DrawerLayout", children = listOf(ScreenNode(children = listOf(
            realTabs(1),
            ScreenNode(className = "ImageButton", description = "Help", clickable = true),
            label("Meal size"),
            ScreenNode(className = "LinearLayout", clickable = true, viewId = "pkg:id/2131297020", children = listOf(ScreenNode(description = "Small meal size"))),
            ScreenNode(className = "LinearLayout", clickable = true, viewId = "pkg:id/2131297017", children = listOf(ScreenNode(description = "Medium meal size"))),
            ScreenNode(className = "LinearLayout", clickable = true, viewId = "pkg:id/2131297016", children = listOf(ScreenNode(description = "Large meal size"))),
            ScreenNode(className = "LinearLayout", clickable = true, viewId = "pkg:id/2131297021", children = listOf(ScreenNode(description = "Very large meal size"))),
            ScreenNode(className = "android.widget.SeekBar"),
            label("Glucose"), label("mmol/L"), ScreenNode(hint = "8.3", clickable = true, viewId = "pkg:id/2131296433"),
            label("="), label("0.0"), label("("), label("-0.4"), label(")"),
            label("Carbs"), label("g CHO"), ScreenNode(text = carbs, clickable = true, viewId = "pkg:id/2131296421"),
            label("="), label("0.0"), label("0.0"), label("Total Units"),
            ScreenNode(className = "RelativeLayout", clickable = true, children = listOf(ScreenNode(description = "Back"), label("Cancel"))),
            ScreenNode(className = "RelativeLayout", clickable = true, children = listOf(label("Next"), ScreenNode(description = "Next"))),
        )))),
    )

    @Test fun `CamAPS FX v1_4 as reported - Bolus calculator tab, then the Carbs cell, never a meal size`() {
        for (carbs in listOf("---", "40")) {
            val fill = CamapsTask(CamapsGoal.Meal(45), startedAt = 0)
            assertEquals(CamapsStep.Tap(listOf(2, 0, 0, 1), "Bolus calculator"), fill.next(realHome, 0))
            assertEquals(carbs, CamapsStep.Tap(listOf(2, 0, 18), "Carbs g CHO $carbs 2131296421"), fill.next(realMeal(carbs), 100))
        }
        val labels = CamapsTask.buttons(realMeal("---")).map { it.second }
        assertTrue(labels.toString(), labels.none { "size" in it })
        // Other gets to the same cell.
        val entry = CamapsTask(CamapsGoal.MealEntry, startedAt = 0)
        entry.next(realHome, 0)
        assertEquals(CamapsStep.Tap(listOf(2, 0, 18), "Carbs g CHO --- 2131296421"), entry.next(realMeal("---"), 100))
        // A named viewId on the value cell must not hide its preceding Carbs label.
        val named = screen(row(label("Carbs"), label("g CHO"), ScreenNode(text = "---", clickable = true, viewId = "pkg:id/value")))
        assertEquals(listOf(listOf(0, 2) to "Carbs g CHO --- value"), CamapsTask.buttons(named))
    }

    @Test fun `CamAPS FX v1_4 - meal tab, Carbs cell, then types and leaves Confirm`() {
        val fill = CamapsTask(CamapsGoal.Meal(45), startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(2, 1), "tab 2 of 3"), fill.next(camapsHome, 0))
        assertEquals(CamapsStep.Tap(listOf(4, 5), "Carbs g CHO ---"), fill.next(camapsMeal, 100))
        assertEquals(CamapsStep.Fill(listOf(2, 0), "45"), fill.next(camapsDialog, 200))
        assertTrue(fill.finished)
    }

    private fun typed(text: String) = camapsDialog.copy(
        children = camapsDialog.children.toMutableList().also { it[2] = row(field(hint = "Value").copy(text = text)) },
    )

    @Test fun `prefill only - never taps Confirm, whatever the grams`() {
        for (grams in listOf(20, 60, 61)) {
            val fill = CamapsTask(CamapsGoal.Meal(grams), startedAt = 0)
            assertEquals(CamapsStep.Fill(listOf(2, 0), "$grams"), fill.next(camapsDialog, 0))
            assertTrue(fill.finished)
            assertTrue(fill.entered)
            assertEquals(CamapsStep.Wait, fill.next(typed("$grams"), 10))
            assertEquals(CamapsStep.Wait, fill.next(camapsDialog, 20))
        }
    }

    @Test fun `finds the Carbs cell by its label, whatever value it shows`() {
        for (value in listOf("---", "40", "40 g", "40g", "12.5 g")) {
            val meal = camapsMeal.copy(
                children = camapsMeal.children.toMutableList().also { children ->
                    val cells = children[4]
                    children[4] = cells.copy(children = cells.children.toMutableList().also { it[5] = button(value) })
                },
            )
            val fill = CamapsTask(CamapsGoal.Meal(45), startedAt = 0)
            assertEquals(value, CamapsStep.Tap(listOf(4, 5), "Carbs g CHO $value"), fill.next(meal, 0))
        }
        // A dose cell is never one, whatever label is beside it.
        val dose = screen(row(label("Carbs"), button("2.5 U")))
        assertEquals(emptyList<Pair<List<Int>, String>>(), CamapsTask.buttons(dose))
    }

    @Test fun `never taps a slider or switch, or a tab once labeled`() {
        assertEquals(emptyList<Pair<List<Int>, String>>(), CamapsTask.buttons(camapsHome))
        val labeled = screen(row(tab(), tab().copy(description = "Meal"), tab()))
        assertEquals(null, CamapsTask.tab(labeled, 1))
        assertEquals(null, CamapsTask.tab(screen(row(tab(), tab())), 1))
    }

    @Test fun `a one-field dialog counts only if nothing on it is about insulin`() {
        val units = camapsDialog.copy(children = camapsDialog.children + label("Total Units"))
        assertEquals(emptyList<List<Int>>(), CamapsTask.carbFields(units))
        val doseId = screen(label("Carbohydrates"), row(field(id = "pkg:id/insulin_dose")))
        assertEquals(emptyList<List<Int>>(), CamapsTask.carbFields(doseId))
        val glucose = screen(label("Glucose"), row(field(hint = "Value")), label("mmol/L"))
        assertEquals(emptyList<List<Int>>(), CamapsTask.carbFields(glucose))
    }

    @Test fun `Boost taps the home screen's Boost button and stops there`() {
        val boost = CamapsTask(CamapsGoal.BOOST, startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(5), "Boost"), boost.next(camapsHome, 0))
        assertTrue(boost.finished)
        assertEquals(CamapsStep.Wait, boost.next(camapsHome, 10))
        assertEquals(CamapsStep.Tap(listOf(6), "Ease-off"), CamapsTask(CamapsGoal.EASE_OFF, 0).next(camapsHome, 0))
    }

    @Test fun `Boost goes home from another tab first`() {
        val boost = CamapsTask(CamapsGoal.BOOST, startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(1, 0), "tab 1 of 3"), boost.next(camapsMeal.copy(children = camapsMeal.children.take(3)), 0))
        assertEquals(CamapsStep.Tap(listOf(5), "Boost"), boost.next(camapsHome, 100))
    }

    @Test fun `ReadInfo taps Information icon and finishes once Information dialog appears`() {
        val homeWithInfo = screen(
            ScreenNode(description = "Information", viewId = "com.camdiab.fx_alert.mmoll:id/btn_info", clickable = true),
            button("Boost"),
        )
        val infoDialog = screen(
            label("Information"),
            label("Active insulin: 1.65 U"),
            label("Insulin infusion rate: 1.95 U/h"),
            label("Pump reservoir: 126 U"),
        )
        val task = CamapsTask(CamapsGoal.ReadInfo, startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(0), "Information btn_info"), task.next(homeWithInfo, 0))
        assertEquals(CamapsStep.Done("pump info read"), task.next(infoDialog, 200))
        assertTrue(task.finished)
        assertEquals("read-info", RepeatGuard.key(CamapsGoal.ReadInfo))
        assertEquals("ReadInfo", CamapsGoal.ReadInfo.toString())
        assertEquals("MealEntry", CamapsGoal.MealEntry.toString())
    }

    @Test fun `ReadInfo taps CamAPS FX v1_4 Help (i) icon on home tab and navigates from Bolus tab first`() {
        val realV14Home = screen(
            ScreenNode(className = "ImageButton", description = "Open options", clickable = true),
            label("CamAPS FX"),
            ScreenNode(
                className = "DrawerLayout",
                viewId = "com.camdiab.fx_alert.mmoll:id/2131296713",
                children = listOf(
                    ScreenNode(
                        children = listOf(
                            realTabs(0),
                            ScreenNode(
                                className = "FrameLayout",
                                viewId = "com.camdiab.fx_alert.mmoll:id/2131296565",
                                children = listOf(
                                    ScreenNode(className = "ImageView", description = "CGM data by Dexcom"),
                                    ScreenNode(
                                        className = "ImageButton",
                                        description = "Help",
                                        viewId = "com.camdiab.fx_alert.mmoll:id/2131296901",
                                        clickable = true,
                                    ),
                                    label("7.9"),
                                    label("mmol/L"),
                                    ScreenNode(className = "ImageView", description = "Glucose stable. Glucose in range"),
                                    ScreenNode(className = "ImageButton", description = "Target", clickable = true),
                                    ScreenNode(className = "ImageButton", description = "Rotate screen", clickable = true),
                                    ScreenNode(className = "View", clickable = true),
                                    button("Boost"),
                                    button("Ease-off"),
                                    ScreenNode(className = "android.widget.Switch", clickable = true),
                                    label("Auto mode"),
                                    label("On"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val infoDialog = screen(
            label("Information"),
            label("Active insulin: 1.65 U"),
            label("Insulin infusion rate: 1.95 U/h"),
        )

        // From Home tab directly: taps the (i) ImageButton [Help] and finishes once pump info appears.
        val fromHome = CamapsTask(CamapsGoal.ReadInfo, startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(2, 0, 1, 1), "Help 2131296901"), fromHome.next(realV14Home, now = 0))
        assertEquals(CamapsStep.Done("pump info read"), fromHome.next(infoDialog, now = 200))
        assertTrue(fromHome.finished)

        // From Bolus calculator tab (which also has an ImageButton [Help]): switches to Home tab first.
        val fromBolus = CamapsTask(CamapsGoal.ReadInfo, startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(2, 0, 0, 0), "Home"), fromBolus.next(realMeal("---"), now = 0))
        assertEquals(CamapsStep.Tap(listOf(2, 0, 1, 1), "Help 2131296901"), fromBolus.next(realV14Home, now = 100))
        assertEquals(CamapsStep.Done("pump info read"), fromBolus.next(infoDialog, now = 200))

        // Help on non-home screens or dialogs is never mistaken for the Home (i) button.
        assertEquals(null, CamapsTask.infoButton(realMeal("---")))
        assertEquals(null, CamapsTask.infoButton(screen(ScreenNode(description = "Help", clickable = true))))
    }

    @Test fun `ReadInfo dismisses Information panel after reading and clears stale delivered-bolus popup`() {
        val realV14Home = screen(
            ScreenNode(className = "ImageButton", description = "Open options", clickable = true),
            label("CamAPS FX"),
            ScreenNode(
                className = "DrawerLayout",
                children = listOf(
                    ScreenNode(
                        children = listOf(
                            realTabs(0),
                            ScreenNode(
                                className = "FrameLayout",
                                children = listOf(
                                    ScreenNode(
                                        className = "ImageButton",
                                        description = "Help",
                                        viewId = "com.camdiab.fx_alert.mmoll:id/2131296901",
                                        clickable = true,
                                    ),
                                    label("10.8"),
                                    label("mmol/L"),
                                    button("Boost"),
                                    button("Ease-off"),
                                    label("Auto mode"),
                                    label("On"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val dismissButton = ScreenNode(
            className = "ImageButton",
            description = "Acknowledge and dismiss",
            viewId = "com.camdiab.fx_alert.mmoll:id/2131296587",
            clickable = true,
        )
        val staleDelivered = screen(
            label("Information"),
            dismissButton,
            ScreenNode(className = "ScrollView", children = listOf(label("Delivered 1.9 U of insulin."))),
        )
        val pumpInfoDialog = screen(
            label("Information"),
            dismissButton,
            ScreenNode(
                className = "ScrollView",
                children = listOf(
                    label("Active insulin: 1.75 U\nInsulin infusion rate: 1.15 U/h\nPump reservoir: 113 U"),
                ),
            ),
        )

        // Full 4-tap path: Bolus tab -> Home -> dismiss stale delivered popup -> tap (i) -> dismiss info panel -> Done.
        val task = CamapsTask(CamapsGoal.ReadInfo, startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(2, 0, 0, 0), "Home"), task.next(realMeal("---"), now = 0))
        val dismissDelivered = task.next(staleDelivered, now = 100) as CamapsStep.Tap
        assertEquals(listOf(1), dismissDelivered.path)
        assertFalse(task.finished)
        assertEquals(CamapsStep.Tap(listOf(2, 0, 1, 0), "Help 2131296901"), task.next(realV14Home, now = 200))
        val dismissInfo = task.next(pumpInfoDialog, now = 300) as CamapsStep.Tap
        assertEquals(listOf(1), dismissInfo.path)
        assertFalse(task.finished)
        // Waiting while CamAPS FX closes the dialog; retrying if the dismiss tap fails.
        assertEquals(CamapsStep.Wait, task.next(pumpInfoDialog, now = 350))
        assertTrue(task.onActionFailed(dismissInfo, now = 350))
        assertEquals(dismissInfo, task.next(pumpInfoDialog, now = 350 + CamapsTask.RETRY_DELAY_MILLIS))
        // Once the Information dialog closes and Home returns, ReadInfo completes cleanly.
        assertEquals(CamapsStep.Done("pump info read"), task.next(realV14Home, now = 700))
        assertTrue(task.finished)

        // Stale delivered-bolus popup is also cleared before Boost/Meal shortcuts.
        val boost = CamapsTask(CamapsGoal.BOOST, startedAt = 0)
        assertEquals(dismissDelivered, boost.next(staleDelivered, now = 100))
        assertEquals(CamapsStep.Tap(listOf(2, 0, 1, 3), "Boost"), boost.next(realV14Home, now = 200))

        // Safety: never dismiss alarms, warnings, confirmation dialogs, or forms.
        val alarmDialog = screen(
            label("Information"),
            dismissButton,
            label("Low glucose: 3.2 mmol/L"),
        )
        assertEquals(null, CamapsTask.staleDeliveredPopupDismiss(alarmDialog))
        val multiButtonDialog = screen(
            label("Information"),
            dismissButton,
            label("Delivered 1.9 U of insulin."),
            button("Confirm"),
        )
        assertEquals(null, CamapsTask.staleDeliveredPopupDismiss(multiButtonDialog))
        val formDialog = screen(
            label("Information"),
            dismissButton,
            label("Delivered 1.9 U of insulin."),
            field(hint = "Value"),
        )
        assertEquals(null, CamapsTask.staleDeliveredPopupDismiss(formDialog))
    }

    @Test fun `AddMeal opens CamAPS FX v1_4 Open options drawer even while Boost is active`() {
        val fromBoostHome = CamapsTask(CamapsGoal.AddMeal(AddMealKind.HYPO, 10), startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(0), "Open options"), fromBoostHome.next(realHome, now = 100))

        // On an actual dialog with Cancel (not the home screen), drawerButton still stays off.
        val dialog = screen(
            ScreenNode(className = "ImageButton", description = "Open options", clickable = true),
            button("Cancel"),
        )
        assertEquals(null, CamapsTask.drawerButton(dialog))
    }

    @Test fun `Boost never taps a button that only mentions it, or on a form`() {
        val stop = screen(button("Stop Boost"), button("Boost settings"))
        assertEquals(CamapsStep.Wait, CamapsTask(CamapsGoal.BOOST, 0).next(stop, 0))
        assertEquals(
            CamapsStep.GiveUp("2 buttons read Boost"),
            CamapsTask(CamapsGoal.BOOST, 0).next(screen(button("Boost"), button("Boost")), 0),
        )
        assertEquals(
            CamapsStep.GiveUp("a form, not the home screen"),
            CamapsTask(CamapsGoal.EASE_OFF, 0).next(camapsDialog, 0),
        )
    }

    @Test fun `Boost never taps on a dialog, whose Boost button would start it`() {
        val dialog = screen(label("Boost for 2 hours?"), button("Cancel"), button("Boost"))
        assertEquals(CamapsStep.GiveUp("a dialog, not the home screen"), CamapsTask(CamapsGoal.BOOST, 0).next(dialog, 0))
    }

    @Test fun `Boost and Ease-off stop cleanly when Boost is already active and never tap Cancel`() {
        val boost = CamapsTask(CamapsGoal.BOOST, startedAt = 0)
        assertEquals(CamapsStep.Done("Boost is already on"), boost.next(realHome, 100))
        assertTrue(boost.finished)

        val easeOff = CamapsTask(CamapsGoal.EASE_OFF, startedAt = 0)
        assertEquals(
            CamapsStep.Done("Boost is active — cancel it in CamAPS FX first"),
            easeOff.next(realHome, 100),
        )
        assertTrue(easeOff.finished)
    }

    @Test fun `Boost taps the labeled Home tab on CamAPS FX v1_4 when on Bolus calculator`() {
        val boost = CamapsTask(CamapsGoal.BOOST, startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(2, 0, 0, 0), "Home"), boost.next(realMeal("---"), 0))
        assertFalse(boost.finished)
        assertEquals(CamapsStep.Done("Boost is already on"), boost.next(realHome, 100))
        assertTrue(boost.finished)
    }

    @Test fun `Other goes to the meal entry and stops, typing nothing`() {
        val entry = CamapsTask(CamapsGoal.MealEntry, startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(2, 1), "tab 2 of 3"), entry.next(camapsHome, 0))
        assertEquals(CamapsStep.Tap(listOf(4, 5), "Carbs g CHO ---"), entry.next(camapsMeal, 100))
        assertEquals(CamapsStep.Done("the carbs field is open"), entry.next(camapsDialog, 200))
        assertTrue(entry.finished)
        assertEquals(
            CamapsStep.GiveUp("a form with no field for carbs"),
            CamapsTask(CamapsGoal.MealEntry, 0).next(screen(row(label("Insulin"), field())), 0),
        )
        assertEquals("meal-entry", RepeatGuard.key(CamapsGoal.MealEntry))
    }

    @Test fun `retries a failed tap after backoff and gives up once retries are exhausted`() {
        val meal = CamapsTask(CamapsGoal.Meal(20), startedAt = 0)
        val first = meal.next(realHome, now = 350) as CamapsStep.Tap
        assertEquals("Bolus calculator", first.label)
        assertTrue(meal.onActionFailed(first, now = 350))
        // Bursts of content-changed events during the backoff window wait instead of burning retries.
        assertEquals(CamapsStep.Wait, meal.next(realHome, now = 351))
        assertEquals(CamapsStep.Wait, meal.next(realHome, now = 350 + CamapsTask.RETRY_DELAY_MILLIS - 1))
        // Once backoff elapses, the same button is offered again.
        val retry = meal.next(realHome, now = 350 + CamapsTask.RETRY_DELAY_MILLIS) as CamapsStep.Tap
        assertEquals("Bolus calculator", retry.label)
        assertFalse(meal.finished)

        // Exhausting all retries marks the task finished.
        var t = 350 + CamapsTask.RETRY_DELAY_MILLIS
        repeat(CamapsTask.MAX_ACTION_RETRIES - 1) {
            assertTrue(meal.onActionFailed(retry, now = t))
            t += CamapsTask.RETRY_DELAY_MILLIS
            assertEquals(retry, meal.next(realHome, now = t))
        }
        assertFalse(meal.onActionFailed(retry, now = t))
        assertTrue(meal.finished)
        assertEquals(CamapsStep.Wait, meal.next(realHome, now = t + CamapsTask.RETRY_DELAY_MILLIS))
    }

    @Test fun `retries a failed mode tap and a failed fill, resetting retries per step`() {
        val boost = CamapsTask(CamapsGoal.BOOST, startedAt = 0)
        val tapBoost = boost.next(camapsHome, now = 100) as CamapsStep.Tap
        assertTrue(boost.finished)
        assertTrue(boost.onActionFailed(tapBoost, now = 100))
        assertFalse(boost.finished)
        assertEquals(tapBoost, boost.next(camapsHome, now = 100 + CamapsTask.RETRY_DELAY_MILLIS))
        assertTrue(boost.finished)

        val meal = CamapsTask(CamapsGoal.Meal(20), startedAt = 0)
        val tapTab = meal.next(realHome, now = 100) as CamapsStep.Tap
        // Fail the tab tap 3 times, then succeed on the 4th attempt.
        var t = 100L
        repeat(CamapsTask.MAX_ACTION_RETRIES) {
            assertTrue(meal.onActionFailed(tapTab, now = t))
            t += CamapsTask.RETRY_DELAY_MILLIS
            assertEquals(tapTab, meal.next(realHome, now = t))
        }
        // Typing on the dialog still gets its own retries, and entered stays false while failing.
        val fill = meal.next(camapsDialog, now = t + 100) as CamapsStep.Fill
        assertTrue(meal.entered)
        assertTrue(meal.onActionFailed(fill, now = t + 100))
        assertFalse(meal.entered)
        assertFalse(meal.finished)
        val retryFill = meal.next(camapsDialog, now = t + 100 + CamapsTask.RETRY_DELAY_MILLIS) as CamapsStep.Fill
        assertEquals(fill, retryFill)
        assertTrue(meal.entered)
        assertFalse(meal.onActionFailed(CamapsStep.Wait, now = t + 100))
    }

    @Test fun `AddMeal navigates menu, Add meal, Hypoglycaemia treatment and prefills grams without confirming`() {
        val homeWithMenu = ScreenNode(
            children = listOf(
                ScreenNode(description = "Open navigation drawer", className = "android.widget.ImageButton", clickable = true),
                ScreenNode(text = "Boost", clickable = true),
            ),
        )
        val drawerOpen = ScreenNode(
            children = listOf(
                ScreenNode(text = "Add meal", clickable = true),
                ScreenNode(text = "Settings", clickable = true),
            ),
        )
        val addMealMenu = ScreenNode(
            children = listOf(
                ScreenNode(text = "Meal or snack", clickable = true),
                ScreenNode(text = "Hypoglycaemia treatment", clickable = true),
                ScreenNode(text = "Slowly absorbed meal", clickable = true),
            ),
        )
        val carbsScreen = ScreenNode(
            children = listOf(
                ScreenNode(text = "Carbohydrates"),
                ScreenNode(hint = "Value", editable = true),
                ScreenNode(text = "Save", clickable = true),
            ),
        )

        val task = CamapsTask(CamapsGoal.AddMeal(AddMealKind.HYPO, 10), startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(0), "Open navigation drawer"), task.next(homeWithMenu, now = 100))
        assertEquals(CamapsStep.Tap(listOf(0), "Add meal"), task.next(drawerOpen, now = 200))
        assertEquals(CamapsStep.Tap(listOf(1), "Hypoglycaemia treatment"), task.next(addMealMenu, now = 300))
        assertEquals(CamapsStep.Fill(listOf(1), "10"), task.next(carbsScreen, now = 400))
        assertTrue(task.finished)
        assertTrue(task.entered)
        // Never taps Save afterwards.
        assertEquals(CamapsStep.Wait, task.next(carbsScreen, now = 500))
    }

    @Test fun `AddMeal without grams opens Slowly absorbed meal or Snack and stops at carbs field`() {
        val addMealMenu = ScreenNode(
            children = listOf(
                ScreenNode(text = "Meal or snack", clickable = true),
                ScreenNode(text = "Slowly absorbed meal", clickable = true),
            ),
        )
        val carbsScreen = ScreenNode(
            children = listOf(
                ScreenNode(text = "Carbs"),
                ScreenNode(hint = "g", editable = true),
            ),
        )

        val slow = CamapsTask(CamapsGoal.AddMeal(AddMealKind.SLOW), startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(1), "Slowly absorbed meal"), slow.next(addMealMenu, now = 100))
        assertEquals(CamapsStep.Done("the carbs field is open"), slow.next(carbsScreen, now = 200))
        assertTrue(slow.finished)
        assertFalse(slow.entered)

        val snack = CamapsTask(CamapsGoal.AddMeal(AddMealKind.SNACK), startedAt = 0)
        assertEquals(CamapsStep.Tap(listOf(0), "Meal or snack"), snack.next(addMealMenu, now = 100))
        assertEquals("add-meal-hypo", RepeatGuard.key(CamapsGoal.AddMeal(AddMealKind.HYPO, 10)))
        assertEquals("add-meal-slow", RepeatGuard.key(CamapsGoal.AddMeal(AddMealKind.SLOW)))
        assertEquals("add-meal-snack", RepeatGuard.key(CamapsGoal.AddMeal(AddMealKind.SNACK)))
    }

    @Test fun `AddMeal gives up on a form without a carbs field or ambiguous options`() {
        val insulinForm = ScreenNode(
            children = listOf(
                ScreenNode(text = "Insulin units"),
                ScreenNode(hint = "Units", editable = true),
            ),
        )
        val task = CamapsTask(CamapsGoal.AddMeal(AddMealKind.HYPO, 15), startedAt = 0)
        assertTrue(task.next(insulinForm, now = 100) is CamapsStep.GiveUp)
        assertTrue(task.finished)

        // Never fills an unrelated bolus carbs dialog when the Add meal kind wasn't selected.
        val unrelatedBolusDialog = CamapsTask(CamapsGoal.AddMeal(AddMealKind.HYPO, 10), startedAt = 0)
        assertTrue(unrelatedBolusDialog.next(camapsDialog, now = 100) is CamapsStep.GiveUp)
        assertFalse(unrelatedBolusDialog.entered)
    }
}
