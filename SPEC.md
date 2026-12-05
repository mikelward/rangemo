# Rangemo

**Status:** MVP · **Date:** 2026-11-27 · **Platform:** Android 15+
**Application ID:** `app.rangemo`

One place for someone with type 1 diabetes on an insulin pump and CGM to see glucose, trend
and loop state, and to act on them quickly. Built first for Ypsopump + Dexcom G7 looped by
CamAPS FX. The integration research is in `docs/EXPLORATION.md`; mocks are in
`docs/mocks.html`.

## 1. Goals and non-goals

### Goals

1. The current value, a standard trend arrow and the reading's age, at a glance: app,
   status bar and (later) a full-page widget.
2. Alerts that say what is happening and when it will matter: rate, projection, action.
3. One tap into CamAPS FX for a meal bolus, Boost or Ease-off.

### Non-goals

- Dosing. Rangemo never delivers insulin or confirms anything in CamAPS FX.
- Replacing CamAPS FX or Dexcom alarms.
- User accounts or a Rangemo-operated multi-tenant cloud server (optional follower sharing uses a bring-your-own end-to-end encrypted relay, `docs/SHARING.md`).
- Wear OS, for the MVP.

### Disclaimer

On first open, and again whenever its wording changes (`Disclaimer.VERSION`, now 4),
Rangemo shows a disclaimer: use at your own risk, no warranty, made for the developer's
family and not tested for anyone else's circumstances, not a medical device and not
approved by any regulator; it can be wrong or out of date, its alerts can be late or
missing, its alerts aim to be actionable and avoid false alarms (which can be unsafe if
thresholds don't fit you or if you're inexperienced), its trends are its own estimates,
and optional follower sharing or follower mode depends on the user's chosen relay and network
connectivity; no treatment decisions from it, keep CamAPS FX and sensor alarms on, and it never doses.
Continue stays disabled until the user ticks "I have read this and accept the risk"; Leave
closes the app. The home screen links back to it. If Rangemo ever offers a flow to silence
any CamAPS FX alert, it must show an explicit warning first: that doing so is potentially
unsafe, not to do it until confirming thresholds fit you, testing CamAPS FX and Rangemo side
by side, and verifying all low and high alerts work in Rangemo alone; that it is the user's
responsibility to regularly test and update thresholds and settings as their needs,
treatment, and/or body change; to report any bugs or issues to the developer; and to turn
CamAPS FX's alerts back on before disabling or uninstalling Rangemo (Android provides no
uninstall hook to remind the user). The same screen must make it just as easy to open those
settings again to re-enable CamAPS FX's alerts.

### Units

Readings are stored and computed in mmol/L. ⋮ → Settings → Units shows them in mmol/L (one
decimal, the default) or mg/dL (whole numbers) everywhere: the app, graph labels, widget,
status notification, Live Update chip and alert text. Rates are per minute in the same
unit (0.01 mmol/L, 0.1 mg/dL). The choice is kept on the device and redraws the status
notification and widgets at once.

### About

⋮ → About shows the version, that Rangemo is a companion display and not a medical device,
and its licence: Rangemo and every library it uses are Apache 2.0, and the licence text is
bundled (`res/raw/license.txt`, a copy of `LICENSE`). A Source code button opens the
GitHub repository, and Privacy policy opens `docs/PRIVACY.md` there (Play asks health apps for
one in the app).

### Appearance

The app follows the system light or dark setting, with Material You colors. Text follows
Android's font size and display size, times Rangemo's own text size (mikelward/androidzoom,
the shared setting the sibling apps use): ⋮ → Settings → Text size has a slider from 80% to
160% (default 100%) with minus and plus buttons a percent a tap, and a two-finger pinch on
any Rangemo screen resizes text continuously and keeps the size where the fingers stop; a
switch there turns the pinch off. Dialogs, the widget and notifications follow Android's
size only. Range colors
(low, in range, high) are the same in both. Every screen's top app bar shows Rangemo's
Target Ribbon logo in the top left (beside the Back button on child screens).

## 2. Key decisions

| # | Decision | Rationale |
|---|---|---|
| D1 | **CamAPS FX is the only source for the MVP** | The Dexcom G7 app can't run alongside CamAPS FX on the same phone, and CamAPS FX already receives the G7's readings. Other sources wait (`TODO.md`). |
| D2 | **Read, never dose** | No public CamAPS FX or Ypsopump API exists; automating the confirm tap would bypass a medical-device safety step. Actions copy the amount and open CamAPS FX. CamAPS FX shortcuts (§4.6), which the user turns on, also tap through to the meal entry and enter the carbs, or open Boost or Ease-off's dialog: CamAPS FX exposes no screen but its launcher (checked on v1.4), and the user asked for it. They type the carbs in and press no confirm: confirming the carbs, Next and delivering stay manual. |
| D3 | **Read CamAPS FX's "My diabetes info" notification** with a `NotificationListenerService` | It shows the value, unit, Auto mode state and a trend arrow, updates in real time, and needs no network. It is a custom layout, so its views are inflated and their text read in layout order. |
| D4 | **Compute the trend in Rangemo** | CamAPS FX draws its arrow as an image, with no text to read. Rangemo fits its own slope to the readings, so the arrow works the same everywhere Rangemo shows it. The CamAPS image is logged so the two can be compared (`TODO.md`). |
| D5 | **Logic in a plain-Kotlin `:core`** | Parser, trend and alerts are tested on the JVM without an SDK. |

## 3. Reading CamAPS FX

- The listener accepts packages starting `com.camdiab.fx_alert` (mmol/L, mg/dL and HX builds).
- Text comes from the notification's inflated content view, in layout order; the
  extras are a fallback. On a Pixel the views read
  `CamAPS FX | Auto mode | On | 11.2 | mmol/L`.
- The value is the first text that is a number with one decimal (mmol/L) or an integer
  next to `mg/dL`, from 1 to 35 mmol/L. A leading `<`, `>`, `≤` or `≥` marks a bound.
- A post within 4 minutes of the last reading is the same reading: dropped if unchanged,
  replacing it if changed. 90 days of readings are kept in `files/readings.csv` (and 90 days
  of events in `files/events.csv`, §4.21).
- The app shows what it read ("Show CamAPS FX notification") so parsing can be checked on
  a new phone or CamAPS FX version.

## 4. Trend

### 4.1 Arrows

The least-squares slope over the 20 minutes before the latest reading, needing two or
more readings at least 5 minutes apart. Thresholds are the standard CGM ones:

| Arrow | Rate | mmol/L in 30 min |
|---|---|---|
| Flat → | under 1 mg/dL/min (0.056 mmol/L/min) | under 1.7 |
| Slight ↗ ↘ | 1–2 mg/dL/min | 1.7–3.3 |
| Single ↑ ↓ | 2–3 mg/dL/min | 3.3–5.0 |
| Double ⇈ ⇊ | 3 mg/dL/min (0.17 mmol/L/min) or more | over 5.0 |

Arrows are vector drawables, so the same image is the status bar icon, the
notification's large icon and the in-app arrow. A reading older than 10 minutes greys
out in the app, and so does an Auto mode report older than 10 minutes, which also says how
old it is. Rangemo's notification disappears 15 minutes after its reading.

### 4.2 Alerts

Only for a reading under 2 minutes old: a replayed reading is history, and its
projection would be about a time already past. Each alert disappears 15 minutes after its
reading, or sooner when a newer reading no longer calls for it. In priority order, each kind at most every 30 minutes:

1. **Low soon**: falling, and projected below 3.9 within 20 minutes.
2. **Falling fast**: a double down arrow.
3. **High soon**: a single or double up arrow, and projected above 10.0 within 15 minutes.
4. **Rising fast**: a double up arrow.

High soon and Rising fast offer Boost (opening CamAPS FX's Boost dialog to set and confirm
manually) — or Bolus (opening CamAPS FX's meal / bolus entry) when Boost is already active
(§4.6) — both snoozing high trend alerts for the configured high snooze; they defer when
Stuck high or Very high (§4.18) already apply, and hold off for 45 minutes after Treated
(§4.10). Low soon and Falling fast offer Treated and Ease-off (both snoozing low trend
alerts for the configured low snooze).

### 4.3 Live Update

On Android 16 and later, Rangemo's status notification becomes a Live Update while the
latest reading is out of range (below 3.9 or above 10.0) or a "Low soon" alert is
showing. The status bar chip shows the value (without units, capped at 7 characters so Android
shows it in full) next to the arrow icon. The promoted card
reads "Low: 3.6 mmol/L", says how long it has been out of range, and shows a progress bar
on a 2–14 scale (red, green, amber) with the value marked. High status notifications offer
Boost (or Bolus when Boost is already active); low ones offer Treated and Ease-off. When an
active Boost or Ease-off countdown has been observed on CamAPS FX's home screen (§4.6), the
status notification shows its end time (e.g. "Boost until 15:30") until it expires or is
cancelled. The notification is demoted once a reading is back in range and no low is on the
way. It needs `POST_PROMOTED_NOTIFICATIONS`; the user can turn it off in Settings. On
Android 15 or Android 16 devices that don't expose Live Updates settings, the same
notification posts unpromoted and Rangemo does not prompt for it; on Android 16+
devices that expose Live Update settings, a dismissible home-screen card offers to open them.

### 4.5 Home screen widget

A resizable widget, from 2x1 to a full page (4x5 by default):

- At every size: the value, coloured by range, the trend arrow, the reading's time and
  rate, Auto mode, and any active Boost or Ease-off end time. A reading over 10 minutes
  old greys out and says so.
- From about 200 dp tall: the 3-hour graph, drawn to a bitmap.
- From about 320 dp tall: Boost, Ease-off, the three configured meal presets (default
  20 g, 30 g, 40 g) and Other. They open CamAPS FX through a UI-less activity, which copies
  the meal amount first, as the app's buttons do.
- Before the disclaimer is accepted, it only offers to open Rangemo.

It redraws on each new reading, and once more 10 minutes later (or when an active Boost or
Ease-off timer ends) so stale values grey out and expired modes clear without waiting for
the system's 30-minute refresh.

### 4.6 CamAPS FX shortcuts

CamAPS FX opens only at its launch screen, so Rangemo's buttons can't open its meal,
Boost or Ease-off screens directly. With CamAPS FX shortcuts on, an accessibility service
does the navigation, from the app's buttons and the widget's, and reads active Boost or
Ease-off countdowns from CamAPS FX's home screen:

- Off until the user turns on "Rangemo CamAPS FX shortcuts" in Android's Accessibility
  settings. Until then, or until they tap Not now, a home screen card suggests it. ⋮ → Settings → CamAPS FX shortcuts explains what they do, what they read (Boost and
  Ease-off timers and confirmed bolus amounts, for the event history) and their risks first; Agree
  opens Accessibility settings and No thanks closes it (Play's Accessibility API policy).
- The service sees CamAPS FX's packages only (its config's `packageNames`), and can't
  perform gestures. It taps or types only within 20 seconds of a Rangemo button, only while
  CamAPS FX is the app in front (it never reads another app's screen), and only on views
  that are on screen.
- `CamapsTask` in `:core` decides each step from the screen's views. In CamAPS FX v1.4
  (from the maintainer's phone):
  - Meal: the meal tab (the second of three unlabeled icon tabs, or the labeled Bolus
    calculator tab), the Carbs "---" cell, then it types the grams into the Carbohydrates
    dialog and stops: prefill only. The user confirms the carbs, checks the bolus and taps
    Next in CamAPS FX. (It used to tap the dialog's Confirm up to 60 g; the maintainer
    chose prefill only.)
  - Other: the same way to the Carbohydrates dialog, then it stops with the field open
    for the user to type the grams. It types nothing, so no repeat guard applies.
  - Add meal (Hypoglycaemia treatment, Slowly absorbed meal, Meal or snack): the main menu
    drawer, "Add meal", then the matching option, stopping at the carbs field (prefilling
    grams when provided, never confirming).
  - Boost or Ease-off: the home tab if needed, then the button reading exactly "Boost" or
    "Ease-off", which opens CamAPS FX's own dialog for the user to set and confirm. If
    Boost or Ease-off is already running on CamAPS FX's home screen (showing its countdown
    and a Cancel button), Rangemo never taps Cancel; it leaves CamAPS FX open on its home
    screen and tells the user in a toast.
- Active Boost / Ease-off state: CamAPS FX's notification still says "Auto mode On" while
  Boost or Ease-off is running. Whenever CamAPS FX's home screen is visible,
  `CamapsModeReader` in `:core` reads the active mode and `HH:MM:SS` countdown once, caches
  `(mode, endsAt)` on-device, and displays the live remaining time on Rangemo's home screen
  and bug report, and the end time ("Boost until 15:30") on the status notification and
  widget. It clears automatically when `endsAt` passes or as soon as CamAPS FX's home
  screen shows the inactive Boost/Ease-off buttons again.
- Delivered bolus and carb observation: `CamapsBolusTracker` in `:core` passively reads
  `Carbs` and `Total Units` from CamAPS FX's Bolus calculator screen and listens for the
  user's own delivery confirmation click (`typeViewClicked`, still restricted to CamAPS FX
  packages only) or a delivering screen/notification, recording the final delivered carbs
  and bolus units in Event history (§4.21) without ever tapping Confirm or Deliver.
- A carbs field is one marked as carbs by its hint or id, by the label beside it when it
  is that row's only field, or as the only field on a dialog about carbs. A field with
  anything about insulin, units, bolus or dose beside it, or on its dialog, is never one.
- It never taps a button that reads like confirming, delivering, saving, Auto mode or a
  setting, nor a slider or switch, nor anything on a screen with a field (forms are
  where confirm buttons are), and presses nothing after its last step. Boost and Ease-off
  are tapped only on an exact match, never "Stop Boost" or similar.
- No repeats: within a minute of a meal shortcut (any grams), or of the same Boost or
  Ease-off shortcut, the button only opens CamAPS FX and says why, so a double tap or a
  second meal can't enter carbs twice. The time is kept across restarts. It is cleared
  only when a shortcut fails before typing anything, or stops because the mode is already
  active.
- Unsure means stop: two candidate fields or buttons, a form with no carbs field, or not
  there within 3 taps or 20 seconds. It says so in a toast; a meal's grams are always
  copied to paste instead.
- Each screen it acts on is logged as its structure, with every digit masked, so its
  matching can be tuned from a bug report without recording glucose or doses.

### 4.7 Signal loss

Separate from glucose out of range: when no reading has come from CamAPS FX for 15
minutes (three missed readings), Rangemo posts "No glucose for 15 min" on the alerts
channel. The cause can be the sensor's signal, Bluetooth, CamAPS FX itself, or Rangemo's
notification access; when access is off, the warning says so. It repeats every 30 minutes
for 2 hours, and the next reading clears it. Each reading sets an inexact alarm, allowed
while idle, for 15 minutes later; the app re-arms it on start. It adds to CamAPS FX's
own signal loss alarm and never replaces it.

Alerts go on one channel, "Alerts". When the user has set it below Default (no sound) or
off, the home screen says so with a button to the channel's settings, as it does when
notifications are off.

### 4.8 Low and urgent low

- **Urgent low**: below the configured threshold (default 3.0 mmol/L / 54 mg/dL, configurable
  from 2.8 to 4.0 in 0.1 mmol/L steps), under the sensor's range, or at or below the Low
  threshold and projected below Urgent low within 20 minutes (e.g. 3.5 trending down).
  Each fresh reading sounds Rangemo's urgent low alarm on its "Urgent low" channel: a bundled
  three-note descending C-major chime (`G5 → E5 → C5`) with alarm usage and the alarm
  category, so Do Not Disturb lets it through wherever it lets alarms through, and insistent,
  so it loops until Treated, Ease-off or Help, or until swiped away. Android stops a
  notification's own sound for good when any other notification plays one (CamAPS FX's own
  alerts often arrive seconds later), so while an Urgent low, Low, Very high or Stuck high alarm is
  showing, Rangemo loops the alarm channel's sound itself (as the user set it; none if
  silenced) on the alarm stream, with 5 seconds of silence between plays (maintainer,
  2026-12-04), or a minute while Rangemo is open on an unlocked, awake screen, where the
  user is already looking at it; leaving the app or locking the phone brings back the
  5-second pace at once (maintainer, 2026-12-05), in a foreground service of type `systemExempted`, which
  Android allows apps holding the exact-alarm permission to use to keep an alarm going. The
  notification then sounds once itself, and a quiet "Alarm sounding" notification shows
  while the loop runs (swiping "Alarm sounding" away forwards the swipe to the sounding
  alarm so it doesn't keep ringing). A partial wake lock keeps it going with the screen off.
  Cancelling or swiping the last showing alarm stops the loop immediately. As a backup (no exact-alarm
  permission, or the service can't start), Rangemo posts each unanswered alarm again every
  30 seconds, which starts its sound again; it keeps the
  alarm's original expiry, and stops once it's answered, swiped away or expired. With
  "Alarms & reminders" allowed the repeat is an alarm clock alarm, which Doze never holds
  back (Android shows the alarm icon while one is set); without it the repeat is inexact
  and can be held for many minutes in Doze, and each new reading (every 5 minutes) sounds
  the alarm again. Treated, Wait, Ease-off (when
  tapped on the Urgent low alarm, opening CamAPS FX's Ease-off dialog to set and confirm
  manually) or Help quiets it for the configured low snooze (default 15 minutes; 10, 15, 20 or 30
  min), long enough for carbs to start working; swiping it away snoozes only Urgent low for the configured Swipe to snooze duration
  (default 5 min; 0–5 min, where Off keeps alerts ongoing and ignores swipes until you act)
  and schedules a wake-up alarm so the alert sounds again when that snooze ends even before
  the next 5-minute reading arrives (cancelled if answered, superseded or resolved, and
  re-armed after reboot or permission changes);
  recovery clears it and the snooze. The channel asks to bypass Do Not Disturb, which Android
  honours only with notification policy access. If it sounds for 5 minutes without Treated,
  Ease-off, Help or a swipe snooze, the next reading makes it full screen, over the lock screen and
  turning the screen on, with Treated, Help (and Snooze when Swipe to snooze is on; hidden when Off).
  That needs `USE_FULL_SCREEN_INTENT`; when Android hasn't granted it, the home screen offers
  its settings page.
- **Low**: below the configured threshold (default 3.9 mmol/L / 70 mg/dL, configurable from
  3.3 to 5.5 in 0.1 mmol/L steps, always at least 0.3 above Urgent low; lowering Low stops at
  the gap and never silently lowers Urgent low) when not urgently low (e.g. steady or no trend
  yet). Sounds on its own "Low" channel: a bundled three-note same-pitch chime (`C5 · C5 · C5`)
  on the alarm stream with the alarm category and bypass-DND request, looping until Treated,
  Ease-off or Help, or until swiped away (no full-screen takeover). Ignored, it alerts again every
  configured low snooze interval while still low. Wait, Ease-off (from the alarm, status
  notification, home screen or widget) or Help (from the alarm) quiets Low for the configured
  low snooze and swiping it away snoozes only Low for the configured Swipe to snooze duration
  (when not Off), both without snoozing Urgent low, so a subsequent drop into Urgent low breaks
  through immediately.
- **Help**: Urgent low (notification and full-screen), Low, Very high, and Stuck high once
  high for 2 hours or more (Stuck high offers **Wait** during the first 2 hours; §4.18)
  offer **Help**. When follower sharing is active, it notifies
  followers immediately (`helpRequestedAt`); it also opens the phone's emergency dialer
  (`com.android.phone.EmergencyDialer.DIAL` on Pixel/AOSP, even over the lock screen, falling
  back to `Intent.ACTION_DIAL` — prefilled with the optional family phone number if set — on
  other phones) and acknowledges the alarm locally so it stops sounding while you get help.
- ⋮ → Settings → Low alerts adjusts both thresholds (formatted in the chosen display unit)
  and Snooze after acting, with a Reset button to restore defaults. Low soon (§4.2) and
  Treated (§4.10) follow the configured thresholds and snooze.
- Both add to CamAPS FX's and the sensor's own low alarms and never replace them.

### 4.9 Launcher shortcuts

A long press on Rangemo's icon offers the three configured meal presets (default 20 g, 30 g,
40 g) and Boost. They run through the widget's UI-less activity, so they behave exactly like
the widget's buttons: copy the grams, open CamAPS FX (straight to the screen with CamAPS FX
shortcuts on), and open Rangemo instead until the disclaimer is accepted. They are published
as dynamic shortcuts on start and updated whenever Meal bolus presets change in Settings, so
they follow the debug build's package.

### 4.10 Treated

Low alerts (Low, low soon, falling fast), the urgent low alarm, the low status notification
and the home screen (whenever glucose is fresh and below the configured Low threshold) offer
"Treated low". It records a hypo treatment in Rangemo only (CamAPS FX doesn't hear of it), kept
for 90 days:
- a vertical dashed red marker line behind the glucose dots with a tick above the plot (and
  compact "Treated" label on the app graph; §4.21); treatments within 15 minutes share one
  marker;
- the status notification swaps its Treated button for "Treated at 08:37" until the recheck,
  since a notification button can't be disabled. A tap on any notification's Treated shows a
  toast ("Treated. Low alerts snoozed for 15 min", with the configured low snooze); a repeat tap within 15 minutes records
  nothing and says "Already treated at 08:37" (but still answers a low alarm that has
  sounded again, as a shorter low snooze allows). The home screen's "Treated again" is how a
  second round of carbs is recorded;
- low trend alerts are cleared, and both Low and Urgent low are cancelled and snoozed for
  15 minutes so the expected CGM lag while fast-acting carbs absorb does not re-alarm;
- rise alerts (rising fast, high soon) hold off for 45 minutes, since the treatment
  explains the rise;
- 15 minutes later, Rangemo rechecks: if glucose is still urgently low, Urgent low fires
  again; if still below the Low threshold without visibly rising, Low fires again; if back at
  or above it or visibly rising (`↗`/`↑`/`⇈`), it stays quiet; if readings are stale or
  missing, it posts "Recheck your glucose".

### 4.11 Quick Settings tiles

- **Glucose**: the value and unit as its label, the trend and age ("Rising · 3 min ago") as
  its subtitle, and the trend arrow as its icon. It redraws each time the shade opens, so
  the age is current. Over 10 minutes old, or before the first reading, it shows no value
  and is unavailable (greyed). Tapping opens Rangemo.
- **Meal**: like the Other button, opens CamAPS FX's carbs box (with CamAPS FX shortcuts on)
  through the widget's UI-less activity, so the disclaimer gate applies.

### 4.12 Delivery pre-bolus prompts

The notification listener also sees Deliveroo, Uber Eats, Just Eat (and Menulog) and
DoorDash. When one says the rider is nearby (nearly there, around the corner, approaching,
arriving or minutes away under 5 minutes) and not that the food has arrived, Rangemo posts "Food
nearly here" on a Reminders channel, with Bolus, which opens CamAPS FX's carbs box like
Other. "On its way", "picked up" or "out for delivery" don't prompt: the maintainer wants
the prompt when the rider is close, not when the order sets off. At most one per app per
hour, only for posts under 15 minutes old (not old ones replayed on reconnect); it expires
after 45 minutes. It is for a pre-bolus only: Rangemo doesn't try to detect unannounced
meals from a rise. What the delivery app says is never stored or logged; the last one is
kept in memory for a bug report the user sends.

### 4.19 Reservation pre-bolus prompts

The notification listener also sees OpenTable, Resy, SevenRooms, TheFork and Tock (package
names to be confirmed from bug reports). When one says the table is ready, you've checked
in, or the booking is now or within 15 minutes, and not that it was cancelled, changed or
is about a past meal, Rangemo posts "Time to eat" on the Reminders channel with Bolus,
which opens CamAPS FX's carbs box like Other. Reminders the day before or hours ahead
don't prompt. It shares the delivery prompts' rules (§4.12): at most one per app per hour,
only for posts under 15 minutes old, expiring after 45 minutes, and what the app says is
never stored or logged. It needs no new permission. (The maintainer chose this before a
location-based arrival prompt, which stays in TODO.)

### 4.20 Back in range

After a low that sounded Low or Urgent low (§4.8), or that the user marked Treated (§4.10)
while below Low, Rangemo posts "Back in range: 4.4 mmol/L" once, on the first fresh reading
at or above the configured Low threshold that isn't visibly falling (`↘`/`↓`/`⇊`; with no
trend yet, it waits for one). It's good news, not an alarm: its own "Back in range" channel
plays a soft bundled chord (`F5 + A5 + C6` struck together) once on the notification stream
and obeys Do Not Disturb. It clears when tapped, when the reading goes stale, or when Low or
Urgent low sounds again. A low last seen over an hour before the recovering reading (e.g.
after a long signal gap) isn't announced, and a replayed reading never announces.

### 4.21 Event history and CSV export

⋮ → Event history shows a reverse-chronological timeline on both Primary and Follower,
filterable by category (All, Alerts, Actions, Loop), with the nearest glucose reading
(within 10 minutes) formatted in the user's chosen unit:

- **Recorded events (90-day on-device retention in `files/events.csv`)**:
  - **Alerts**: Urgent low, Low, Very high, Stuck high, Low soon, Falling fast, High soon,
    Rising fast, Back in range, Signal loss (plus local Follower escalations on Follower).
    An alarm that sounds again when a swipe snooze runs out is recorded too, with "Again".
  - **Actions**: Treated, Changed (site/tubing/insulin), Help requested, alert Wait and swipe-snooze,
    Boost/Ease-off/Meal button taps (including prefilled carb preset grams, clearly marked
    as prefill), final delivered bolus units and carb grams observed passively in CamAPS FX
    when CamAPS FX shortcuts are enabled (§4.6), and local Follower alert dismissals.
  - **Loop state**: Auto mode changes (`On` / `Off` / `Attempting`) and observed Boost or
    Ease-off start and end (cancelled or expired).
- **Follower sync**: when sharing is enabled, the last 24 hours of Primary and CamAPS FX
  events travel inside the existing E2EE `SharedSnapshot` (`docs/SHARING.md`) and merge
  without duplicates into the follower's 90-day local history alongside follower-local
  escalations, dismissals, and signal loss. Switching between Primary and Follower (or
  pairing with a new person) clears `files/events.csv` alongside `files/readings.csv`, and
  so does the person's Stop & revoke, once the follower next checks in (`docs/SHARING.md`).
- **Chart markers and time axis (Primary and Follower)**: the 3-hour chart on the home
  screen and widget shows whole-hour x-axis time labels along the bottom (matching the
  phone's 12- or 24-hour setting and local time zone, with subtle vertical hour lines) and
  color-coded vertical dashed lines behind the glucose dots for therapy and treatment events
  in the window, with ticks above the plot (and compact non-overlapping labels on the app
  chart): Bolus/Meal (blue, e.g. `3.6U·45g` or `45g`), Boost (amber), Ease-off (green),
  Treated (red), and Changed (muted). Button taps collapse into their confirmed CamAPS FX
  events within 5 minutes so each action draws one line; alerts and loop-off/ended events
  stay in Event history rather than cluttering the chart.
- **CSV download and share**: **Save CSV** (Android's document picker, zero extra storage
  permissions) and **Share CSV** (via `FileProvider` and the Android share sheet) export a
  single chronological RFC-4180 UTF-8 CSV (`timestamp_ms,local_time,record_type,glucose_mmol,glucose_mgdl,bound,event_type,carbs_g,bolus_u,auto_mode,detail,source`).
  Glucose columns are populated only on `reading` rows so averages and time-in-range formulas
  never double-count readings, while `event` rows sit chronologically right between their
  surrounding readings.

### 4.22 Restaurant arrival prompts

Off by default (Primary mode only; suspended automatically in Follower mode). Not in the Play
build (`play` build type), which also drops the location permissions: Play allows background
location only for an app's core feature (maintainer, 2026-11-30; `docs/play-store/README.md`). Turning on
**Restaurant arrival** in ⋮ → Settings → Meal reminder shows a prominent disclosure explaining
background location use before requesting `ACCESS_FINE_LOCATION` (and optionally
`ACCESS_BACKGROUND_LOCATION` so checks run when Rangemo is closed).

- **Offline 3-area cache**: Rangemo downloads named eating venues (`restaurant`, `cafe`,
  `fast_food`, `pub`, `food_court`, `biergarten`) within a 10 km radius of a coarse
  grid-snapped center (`0.05°` ≈ 5.5 km) using compact 5-column OpenStreetMap Overpass CSV
  (`~250 KB` gzipped even in central London, `$0/mo`, no API key, over cellular or Wi-Fi once
  enabled). It keeps the 3 most recently used areas on disk (e.g. home, work, and a regular
  outing; 7-day TTL) and loads only the active area into memory.
- **Closed-app arrival via dynamic geofencing**: uses Google Play Services `GeofencingClient`
  (exempt from Android's background location throttle, zero persistent notification) to register
  up to 60 nearest non-ignored restaurants as `DWELL` geofences (65 m radius, configurable 5–30 min
  dwell, default 15 min) plus one `EXIT` bubble (65 m–1.5 km, kept inside the 60-venue coverage
  radius) that re-centers the 60 nearest venues as you move, paired with `PASSIVE_PROVIDER`
  updates. On devices without Play Services (or if geofencing is unavailable), Rangemo falls back
  automatically to balanced-power `LocationManager` updates with 45-minute background-tolerant
  gap windows.
- **Stopped-only downloads and retries**: outside cached areas, Rangemo monitors a single 500 m
  `EXIT` + `DWELL` (1-minute) bubble (or 150 m stationary fixes in fallback mode) so highway and
  train travel makes zero downloads and zero retries — moving cancels any pending download. Once
  you stop for at least 1 minute outside cached areas, Rangemo downloads that single snapped
  area, immediately arms geofences around your latest position, and checks your latest position
  (never an earlier spot you walked past). If Overpass is unreachable, retries happen only while
  stopped (5, 10, 20 min backoff) or on your next stop.
- **Arrival rules (100% offline)**: prompts after dwelling at a restaurant for the configured wait
  time (5–30 min in 5-min steps, default 15 min — aiming closer to when food arrives rather than
  nudging an early pre-bolus that risks a low if the meal is delayed, while skipping walk-bys,
  queues, and quick stops; preferring the exact closest venue within 35 m when accurate
  coordinates are available so overlapping urban geofences pick the right venue), at most once
  every 3 hours and suppressed for 60 minutes after a Bolus tap or another meal prompt. Changing
  the wait time immediately re-registers active geofences with the new dwell delay.
- **Notification**: posts a swipable `"At <Name>?"` reminder on the Reminders channel using the
  configured message (default *"Tap Bolus when your food arrives."*, customizable in Meal
  reminder settings), with **Bolus** (opens CamAPS FX's carbs box, never confirms), **In 10 min**
  (snoozes for 10 minutes, automatically cancelled if you bolus or ignore the place in the
  meantime), and **Ignore place** (permanently ignores that OSM venue ID; Settings shows
  `"Ignored places (N)"` with Clear).

### 4.15 Navigation

The home screen offers **Treat** and **Meal** buttons below the graph:
- **Treat** opens `TreatActivity` (also usable over the lock screen via `showWhenLocked`, and opened directly over the lock screen from glucose alert notifications' **Treat** button): opening **Treat** immediately silences any ringing primary alert sound and repeat (without recording a long snooze until an action is chosen), shows a live-updating current reading strip, reorders **Low** (`10 g`, `15 g`, `Other` hypo carbs → records *Treated low* in Rangemo and opens CamAPS FX → *Add meal → Hypoglycaemia treatment*; plus **Ease-off**) and **High** (**Boost**, or **Bolus** when Boost is active, **Change site** → confirmation dialog with **Changed**, and **Test ketones** — all styled with equal visual weight so no single High action looks like a clinical recommendation) so the relevant section is highlighted first, and keeps **Help** (plus **Wait** whenever a primary glucose alarm is active or the current reading is out of range) one tap away. Rangemo-local actions (**Wait**, **Help**, **Change site**, **Test ketones**, and recording **Treated low**) work immediately while locked; actions that launch CamAPS FX prompt to unlock first. Glucose alarm notifications offer **Treat** and **Wait** (quieting the alarm without opening CamAPS FX, as acting does; the button says for how long, e.g. "Wait 15 min", "Wait 1 h"; §4.8, §4.18), keeping **Help** on Urgent low and Stuck high past the Help-only threshold.
- **Meal** opens `MealScreen`: upfront **Meal bolus** presets (default `20 g`, `30 g`, `40 g`, configurable from 1 to 250 g in ⋮ → Settings → Meal bolus presets, plus `Other`) and CamAPS FX's **Add meal (no upfront bolus)** options (**Slow / fatty** → *Slowly absorbed meal*, **Snack** → *Meal or snack*).

⋮ opens Weekly report, Event history, Known issues, Report a bug, About (a dialog) and the Settings and Disclaimer pages.
- In `debug` builds, ⋮ also includes **Get latest version** (downloading the latest debug APK from GitHub Releases), and Rangemo checks GitHub Releases (`HEAD .../releases/latest` → `v<versionCode>`) on every app open after the disclaimer is accepted, showing a red dot on ⋮ and beside **Get latest version** when a newer build is available.
- In `release` builds, **Get latest version** is removed and no update check runs (offline).
- In `play` builds, **Get latest version** is hidden by default; on app open, Rangemo queries Google Play In-App Updates (`AppUpdateManager`) and, when Play reports an update is available, shows the red dot on ⋮ and a **Get latest version** menu item that launches Play's in-app update flow (falling back to the Play Store listing).
Settings lists Units, Low alerts, High alerts, Ketones, Alert messages, Alert sounds (a master switch to silence all Rangemo alert sounds plus per-tier checkboxes for which alerts loop: Urgent low, Low, Very high, and High — available in both Primary and Follower modes), Swipe to snooze, Meal bolus presets, Meal reminder, Weekly report, Share with follower, CamAPS FX shortcuts, CamAPS FX alerts (§1) and Test alerts (§4.17), each with its current value, and each opens its dialog.
Back closes a dialog, and from a page returns home; only home's back leaves the app. On first
run, back on the disclaimer leaves, as Leave does. The open page and dialog survive rotation.
Dialog content scrolls when it doesn't fit.

### 4.16 Weekly report

Once a week (on by default, Saturday at 11:00 local time; ⋮ → Settings → Weekly report turns
it off or changes the day and time), Rangemo computes a 7-day summary on the device from the
90 days of stored readings and posts a notification on the Reminders channel with the headline
stats and top issues. Tapping it opens the Weekly report screen (also reachable from ⋮ → Weekly
report). The report shows time in range, low, very low (< 3.0 mmol/L), high, average glucose,
variability (CV), coverage, recorded hypo treatments, and week-over-week change when at least
a day of prior-week readings exists. It flags recurring patterns by day of week with short,
sticky wording (no threshold or clock clutter; urgent lows keep the episode count and lowest
reading) and pairs each with a "Discuss ... with your diabetes care team." suggestion — or a
blanket device/set check (infusion set, sensor compression, phone/Bluetooth) — without dosing
advice or specific pump-setting prescriptions: urgent lows, sustained lows on 2+ nights
(23:00–07:00, counting a night across midnight as one), brief overnight dips (≤ 20 min sharp
drop and rebound of ≥ 1.5 mmol/L without Treated on 2+ nights, typical of sensor compression),
lows on 2+ mornings/afternoons/evenings, rebound highs above 10.0 mmol/L within 2 hours of
treating lows (2+ times), sustained highs continuously above 10.0 mmol/L for 3+ hours (2+
times), highs on 3+ days in a time-of-day period, wide swings (CV > 36%), a time-in-range shift
of 5 percentage points or more from last week, and signal gaps. A Share button exports the
report as plain text through the Android share sheet (clipboard fallback). If there are no
readings in the last 7 days, no notification is posted.

In addition to the weekly schedule, **Timely insights** (on by default on Primary; opt-out under
⋮ → Settings → Weekly report, and suspended in Follower mode) surface recurring low or high
patterns across 2–3+ days in the last 7 days shortly after recovery instead of waiting for
Saturday: recurring urgent lows (2+ episodes), sustained overnight lows (2+ nights), brief
overnight sensor compression dips (2+ nights), morning/afternoon/evening lows (2+ days),
rebound highs after treating lows (2+ episodes), sustained 3+ hour highs (2+ episodes), and
time-of-day highs (3+ days). Timely insights only fire when glucose is fresh, calmly in range
(no active or imminent low/high alert or double-arrow trend), during daytime hours
(08:00–21:59 local time), and within 12 hours of the latest qualifying episode (so overnight
patterns wait calmly until 08:00). They are paced to at most one insight per 24 hours globally
and a 72-hour cooldown per pattern kind, and appear as both a quiet Insights-channel
notification (`IMPORTANCE_LOW`, silent, with a Dismiss action; tapping opens Weekly report)
and a dismissible card on the home screen (auto-expiring after 24 hours, and hidden whenever
glucose is currently low so the Treated button stays front and center).

### 4.17 Reliability

To keep readings, alerts and reminders running across Doze, reboots, app updates and long
stretches without opening Rangemo:

- **Reboot and update recovery**: `BootReceiver` listens for `BOOT_COMPLETED` and
  `MY_PACKAGE_REPLACED` (`RECEIVE_BOOT_COMPLETED`) and immediately re-arms all alarms
  (signal loss, meal reminders, pending snoozes, calendar meals, weekly report,
  post-treatment recheck, and widget stale redraw), restarts the calendar watch, and
  requests a rebind of `CamapsListener` when notification access is granted but it is not
  yet connected.
- **Stale widget redraws**: `WidgetUpdates` schedules the 10-minute stale redraw via a
  non-AllowWhileIdle `RTC` alarm (`WidgetStaleReceiver`) instead of WorkManager so stale
  values grey out on time without consuming the Doze allow-while-idle quota needed by
  `SignalWatch`; `SignalWatch` also refreshes widgets when signal loss fires.
- **Listener auto-rebind**: when the 15-minute signal-loss check fires and notification
  access is still granted but `CamapsListener` is disconnected, Rangemo requests a rebind
  before posting the warning.
- **Test alerts**: ⋮ → Settings → Test alerts opens a dialog to fire a test notification for
  each alert tier — Urgent low, Low, Very high, and Stuck high — on its real channel and
  sound using its own test notification ID (without touching real alarm acknowledgement
  state) so sound, vibration and Do Not Disturb can be verified on a real phone.
- **Home screen checks**: Rangemo surfaces cards at the top of the home screen with an
  amber warning border and exclamation triangle when something could silence or delay
  alerts, each linking straight to the relevant Android settings page (when two or more
  are active, they collapse into a single expandable banner at the top so warnings stay
  first without pushing the glucose reading off screen):
  - Notification access granted but `CamapsListener` disconnected (requests a rebind).
  - Urgent low, Low or Very high channel set below Default (opens its channel settings).
  - Alarm volume at zero (opens sound settings).
  - Do Not Disturb blocking alarms (Total Silence, or Priority mode with Alarms disabled
    via `consolidatedNotificationPolicy` and the Urgent low channel not set to bypass DND;
    opens Do Not Disturb settings).
  - Exact alarms (`SCHEDULE_EXACT_ALARM`) not allowed (opens Alarms & reminders).
  - Battery optimization active (checked via `PowerManager.isIgnoringBatteryOptimizations`,
    without declaring the Play-restricted `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
    permission; opens battery optimization settings, falling back to App info).
  - "Pause app activity if unused" enabled (`PackageManager.isAutoRevokeWhitelisted`;
    opens unused-app restrictions / App info).
  - In Follower mode, permission and reliability prompts (notifications, silenced alerts,
    full-screen alerts, exact alarms, battery optimization, unused-app restrictions) are
    optional and dismissible via **Not now** (and restorable from Settings); only disabled
    channels for enabled Follower alert tiers are checked, and background/alarm checks wait
    until paired and stay hidden if the follower declined notifications. Relay connection
    failures remain visible.

### 4.18 High and very high

- **Very high**: at or above the configured threshold (default 15.0 mmol/L / 270 mg/dL,
  configurable from 12.0 to 22.0 in 0.5 mmol/L steps, always at least 0.5 above Stuck high)
  or above the sensor's range, when not visibly falling (`↘`/`↓`/`⇊`). Sounds on its own
  "Very high" channel: a bundled three-note ascending C-major chime (`C5 → E5 → G5`) on the
  alarm stream with the alarm category and bypass-DND request, looping until Boost, Bolus, Changed or Help, or
  until swiped away (no full-screen takeover). Boost (from the alarm, status notification,
  home screen or widget; opening CamAPS FX's Boost dialog to set and confirm manually), Bolus
  (from the alarm when Boost is already active), Changed (after changing the infusion site,
  tubing or insulin; snoozes without opening CamAPS FX and clears unanswered high alerts for
  followers), Help (from the alarm; §4.8), or starting or
  extending Boost directly in CamAPS FX (§4.6), or Wait, quiets both Very high and Stuck high
  for the configured high snooze
  (default 60 minutes; 15, 30, 45, 60, 90 or 120 min), or for 15 minutes when the high had
  already lasted 3 hours (time above the Stuck high threshold): early on, waiting is often
  safer than a correction that risks a low, but after hours of high, ketones become a risk
  (maintainer, 2026-12-04). Swiping it away snoozes only Very high
  for the configured Swipe to snooze duration (default 5 min; 0–5 min, where Off keeps alerts
  ongoing and ignores swipes); ignored, Very high repeats every 15 minutes and quietly
  updates its text on intermediate readings. Jitter below the Very high
  threshold or a falling arrow hides the alarm while keeping the snooze; recovery to or below
  the Stuck high threshold clears it.
- **Stuck high**: continuously above the configured threshold (default > 11.1 mmol/L /
  200 mg/dL, configurable from 8.0 to 15.0 in 0.5 mmol/L steps) for at least the configured
  duration (default 60 min; 30, 45, 60, 90 or 120 min) without a gap over 15 minutes, when
  not visibly falling and not Very high. Uses its own "High" channel (a bundled three-note
  high chime `G5 · G5 · G5` on the alarm stream with the alarm category and bypass-DND
  request). For the first 3 hours (`< 180 min`), it chimes once and stays dismissible (not
  ongoing and not looping, even when Swipe to snooze is Off); once high has persisted for
  3 hours or more (`>= 180 min`), it becomes a persistent, looping alarm (§4.8) until acted
  on or swiped. Up to the configured Help-only threshold (default 120 min / 2 h; 60, 90, 120,
  150, 180 or 240 min), the actions are **Treat** and **Wait** (snoozes Stuck high for the
  configured high snooze, or 15 minutes once high for 3 hours, as for Very high, without
  opening CamAPS FX or recording a site change, and clears unanswered Stuck high alerts for
  followers); past that threshold (`> helpAfterMinutes`), all three buttons
  switch to **Help** (§4.8). Starting or extending Boost directly in CamAPS FX quiets Stuck
  high for the configured high snooze and swiping it away snoozes only Stuck high for the
  configured Swipe to snooze duration (when not Off), both without blocking Very high if
  glucose climbs past the Very high threshold; ignored, it repeats every 15 minutes and
  quietly updates its text on intermediate readings. Recovery to or
  below the Stuck high threshold clears the snooze.
- **When Boost is already active**: if Very high or Stuck high alerts while a Boost
  countdown is running (§4.6), the notification notes the Boost end time (e.g. "Boost is on
  until 15:30 — still very high. Check your site and ketones.") and offers **Bolus**
  (opening CamAPS FX's meal / bolus entry to confirm manually) instead of Boost. When Boost
  ends or is cancelled, any still-showing high notification quietly updates back to Boost.
  Observing the same already-running Boost again does not re-snooze the check.
- **Progressive checks across a persistent high**: the first Stuck high or Very high alert
  in an episode prompts `"Check your site."` (or `"Check your site and ketones."` for Very
  high); the second and later alerts in the same high episode prompt `"Check your tubing,
  insulin and ketones."`. Quiet redraws, short swipe-snooze rebounds and ignored-swipe
  reposts keep the current step; recovery to or below the Stuck high threshold resets it.
- ⋮ → Settings → High alerts adjusts both thresholds (formatted in the chosen display unit),
  the Stuck high duration and Snooze after acting, with a Reset button to restore defaults.
- ⋮ → Settings → Alert messages lets you customize the prompt text on the five main glucose
  alarms (**1st high alert**, **2nd high alert**, **Very high**, **Low**, and **Urgent low**,
  also shown on the full-screen Urgent low screen) while keeping reading values, arrows,
  durations, Boost times and swipe-snooze hints intact; leaving a field blank restores Rangemo's
  default wording.
- Both add to CamAPS FX's and the sensor's own high alarms and never replace them.

### 4.13 Meal reminder

Scheduled meal reminder rules, each with a time of day, days of the week, and on/off switch
(one rule on by default at 18:00 every day; ⋮ → Settings → Meal reminder adds, edits, toggles
or removes rules). At each matching time, Rangemo posts "Time to bolus for your meal?" on the
Reminders channel, with Bolus (CamAPS FX's carbs box, like Other), In 30 min and In 60 min.
Its alarms go off while the phone is idle.
With "Alarms & reminders" (`SCHEDULE_EXACT_ALARM`, which the user grants) they're on time;
without it they're inexact, and Android may deliver them up to an hour late. While it's not
allowed, the Meal reminder dialog says so, with Allow. Granting it re-arms the reminders, a
pending snooze and a pending recheck.
Revoking it stops Rangemo and cancels its exact alarms, so app start restores the scheduled and
calendar reminders, a pending snooze (if under 2 hours overdue) and a pending recheck. The signal-loss check and the recheck after Treated use exact alarms too when
allowed. Rangemo doesn't use `USE_EXACT_ALARM`, which Play keeps for alarm clock and calendar
apps. App start re-arms the soonest scheduled alarm,
each reminder sets the next, and a time zone or clock change sets it again, so each rule
stays at its local time. Turning off or removing all scheduled rules cancels any snooze and clears a shown reminder.

### 4.14 Calendar meals

Off until turned on in ⋮ → Settings → Meal reminder, which first says what it reads and that
nothing is sent (Play's Health apps policy counts the calendar as health-sensitive), then, on
Continue, asks for calendar access. Rangemo reads the
next day's events, on the device, for timed events named for a meal (breakfast, brunch,
lunch, dinner, supper, meal) or a restaurant booking (reservation, restaurant, "table for
N"), which Gmail adds from booking emails. It skips events you've declined, cancelled
events and hidden calendars. When the soonest starts, it posts "Dinner with
Sam at 19:00. Bolus before you eat?" on the Reminders channel, with Bolus, In 30 min and In
60 min. (It used to remind 15 minutes before; the maintainer chose the start time.) It looks
again within about a minute of any calendar change (a WorkManager content trigger), every 3
hours, on start and after each reminder, so an event added or moved shortly before it
starts still reminds. A reminder that's due but hasn't gone off (a delayed alarm, or an
event added late) goes off at once, up to 30 minutes after the meal starts; each event
reminds once. A snooze keeps the event's
name. Only the event's title, start and ID are kept, in the pending alarm and in the list of
events already reminded. It works whether or not
the daily reminder is on.

### 4.4 CamAPS FX's notification

Rangemo reads CamAPS FX's "My diabetes info" notification, so the user keeps it on but can
minimize it (Silent, then Minimize) to avoid seeing glucose twice. Rangemo knows the
channel's importance from the listener's ranking and shows a "Minimize CamAPS FX's
notification" card, with a button to that channel's settings, until it is minimized.

## 5. Privacy

Glucose and event history data stay on the device by default (`files/readings.csv` and
`files/events.csv`, 90-day retention). Delivery apps' notifications are read on the
device and not stored; so is the calendar, when calendar meals are on. Release builds declare
`INTERNET` solely for two optional, user-enabled features that are off by default (making zero
network requests until turned on):
- **Follower sharing** (`docs/SHARING.md`): snapshots (including the last 24 hours of readings
  and primary/CamAPS FX events) are encrypted end-to-end with AES-256-GCM before upload to the
  user's own HTTPS relay (48-hour TTL, deletable immediately via Stop & revoke), and all tokens,
  keys and invite links are kept out of `RangemoLog` and bug reports.
- **Restaurant arrival prompts** (§4.22): downloads a 10 km list of public OpenStreetMap
  eating venues around a coarse grid-snapped area (`~5.5 km` spacing) only when stopped
  outside the 3 cached areas, sending no exact coordinates, travel routes, visit timestamps
  or glucose; coordinates and venue names are kept out of `RangemoLog` and bug reports.

Debug builds also check GitHub's latest release tag (`HEAD .../releases/latest`) on app open,
sending no glucose or user data. CamAPS FX shortcuts reads CamAPS FX's screens only (for
shortcut navigation, active Boost/Ease-off timers, and confirmed bolus/carb amounts), and logs
screen structure with digits masked. The only other way anything leaves is a bug report, weekly
report, or CSV history export the user saves or shares themselves (§6, §4.16, §4.21).

## 6. Debug log and bug reports

Rangemo uses the shared `mikelward/androidlog` log, as the sibling apps do:

- `RangemoLog` records each step: the listener connecting, each CamAPS FX post and what
  was parsed from it, readings added or dropped, the trend, alerts shown, held back or
  cleared, the status notification and Live Update, and the CamAPS FX buttons. Lines go to
  logcat and to a file in the app's cache, which keeps earlier runs. A crash is recorded
  before the process dies, and why earlier processes ended (ANR, crash, update) is pinned
  at the top of the next run's log.
- **Report a bug** (bottom of the home screen) builds a report: app version, device and
  Android version, access and permission state, CamAPS FX's package and channel, the
  latest reading and trend, the last CamAPS FX notification as read, this run's log and
  earlier runs. It attaches a screenshot of the screen, copies the text to the clipboard,
  and opens the share sheet, so the user picks where it goes. If no app takes it, a toast
  says it was copied.
- The report includes glucose values; that is the point of it, and it goes only where the
  user sends it.

### 4.26 Supply age tracking

Rangemo tracks on-device last-changed timestamps for **Site** (default 2.5 days / 60 h),
**Insulin** (default 2.5 days / 60 h), and **Sensor** (default 10 days / 240 h) in
`SupplyTracker`:
- `TreatScreen` shows a **Supplies** card with live ages (highlighted amber when due) and
  one-tap `Site`, `Insulin`, `Site + Insulin`, and `Sensor` buttons that work immediately
  over the lock screen. Logging a change records a `CHANGED` event and, when glucose is
  high, snoozes high alarms just like `Changed site`.
- When Site or Insulin is past its limit, **Stuck high** and **Very high** notifications
  append the overdue age (e.g. `"Site is 2.6 d old."`).
- When any tracked supply is due, `HomeScreen` shows a compact amber `"Time to change?"`
  card with a `"Log change"` button (zero clutter when fresh or unset).

### 4.27 Auto mode off / attempting alerts

When CamAPS FX reports `Auto mode: Off`, Rangemo alerts immediately on the Alerts channel
(`ID_AUTO_MODE = 24`) with an `"Open CamAPS FX"` action and shows an amber `"Auto mode is
off"` card on `HomeScreen`. When CamAPS FX reports `Auto mode: Attempting` continuously for
15 minutes (`AutoModeAlert.ATTEMPTING_DELAY_MILLIS`), Rangemo alerts and shows `"Auto mode
attempting"`. Alerts repeat at most every 30 minutes while the issue persists and clear
automatically as soon as Auto mode returns to `On`.

### 4.28 Blood ketones

`TreatScreen` includes a **Test ketones** button in the High section (working immediately
over the lock screen) that opens a dialog to enter a blood ketone meter reading in mmol/L.
Readings are logged on-device as `EventType.KETONES` in `files/events.csv`:
- **Normal** (< caution threshold): logged and dialog closes.
- **Caution** (default ≥ 0.6 mmol/L): shows sick-day caution guidance.
- **Urgent** (default ≥ 1.5 mmol/L): prompts to seek urgent medical help with a one-tap
  **Help** button.
Both thresholds are configurable in ⋮ → Settings → **Ketones** (0.1 mmol/L steps, minimum
0.3 mmol/L gap).

### 4.29 Pump info from CamAPS FX Information

Rangemo's CamAPS FX Accessibility service (`CamapsShortcutsService`) parses CamAPS FX's
**Information** (`i`) dialog (`PumpInfo`): active insulin (IOB), insulin infusion rate,
pump reservoir, pump battery, last bolus, pump connect age, and target glucose.
- **Passive capture:** whenever the user opens `(i)` in CamAPS FX, Rangemo caches the
  snapshot (with its timestamp, expiring after 10 min) and publishes it immediately to
  followers (along with immediate publishes on ketone and supply-change logs).
- **On-demand & opt-in auto-read:** `TreatScreen` shows a **Pump info** card with live
  values, age, and factual callouts (never dosing calculations) plus a **Read / Refresh**
  button. An opt-in setting (**⋮ → Settings → Pump info on Treat**) automatically reads
  CamAPS FX's Information screen when opening `Treat` (unlocking first if locked) when the
  cached snapshot is missing or older than 2 minutes, then returns to `Treat`.
- **Follower mode:** `HomeScreen` displays the shared **Pump info** card while fresh
  (≤ 10 min) and hides it once stale.

## 6. Modules

`:core` (plain Kotlin JVM): `CamapsParser`, `ReadingLog`, `EventLog`, `HistoryExport`,
`CamapsBolusReader`, `CamapsBolusTracker`, `TrendCalculator`,
`AlertPolicy`, `TreatPolicy`, `MealPresets`, `SupplyTracker`, `AutoModeAlert`, `Ketones`,
`PumpInfo`, `WeeklyReport`, `UpdateCheck`, `SharingCrypto`, `SharedSnapshot`,
`FollowerEscalationPolicy`, `FollowerPollPolicy`, `RestaurantArrival`, `RangemoLog`. `:app`:
the listener, repository, primary/follower sync, notifications, bug report and Compose UI.
`relay/`: optional bring-your-own Cloudflare Worker + SQLite Durable Object E2EE relay
(`docs/SHARING.md`).
