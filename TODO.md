# TODO

## Phase 1: MVP (CamAPS FX only)

- [x] Repo scaffold matching the sibling Android apps (AGENTS.md, SPEC.md, hook, CI).
- [x] Read CamAPS FX's "My diabetes info" notification; parse value, unit, Auto mode.
- [x] Trend arrows from the readings, standard CGM thresholds; arrow as status bar icon.
- [x] Fast rise and fall, low-soon and high-soon alerts.
- [x] Home screen: value, arrow, age, Auto mode, 3-hour graph, Boost, Ease-off and meal
      buttons that open CamAPS FX.
- [x] Unit tests for `:core` and `:app` (Robolectric), Roborazzi screenshots in light and
      dark, and a 95% line-coverage gate (Kover), all in CI.
- [x] Follow the system light or dark setting.
- [x] Try on a real phone: check the parsed text and the arrow against CamAPS FX's own.
- [ ] Map CamAPS FX's arrow image (logged as a pixel hash) to `TrendArrow`, and show
      both if they disagree. Low priority: on the maintainer's phone Rangemo's arrow has
      matched CamAPS FX's so far.
- [x] Read Boost and Ease-off state: CamAPS FX's notification still says "Auto mode On",
      so Rangemo reads the active mode and countdown from CamAPS FX's home screen when
      CamAPS FX shortcuts are on, caches the end time locally, and displays it on the home
      screen, status notification, widget and bug report.
- [x] Persist alert repeat times across process restarts.

## Phase 2: glanceable surfaces

- [x] Live Update (Android 16) while out of range: status bar chip with value and arrow,
      promoted card with a ProgressStyle bar on the 2–14 scale (red, green, amber), demoted
      once a reading is back in range.
- [x] Play policy check for `POST_PROMOTED_NOTIFICATIONS`: no Play declaration
      (`docs/play-store/README.md`). Android's Live Update guidance calls alerts an
      inappropriate use, so the system or a phone maker may demote the chip.
- [x] Setup step to minimize CamAPS FX's "My diabetes info" channel (Silent + Minimize,
      not off: a channel that is off posts nothing to read), opening its channel settings
      with the channel id Rangemo has seen.
- [x] "Treated" on low alerts and the urgent low alarm: recorded in Rangemo only (not
      CamAPS FX), marked on the graph, holds off rise alerts for 45 minutes, and reminds you
      to recheck after 15 minutes (SPEC.md §4.10).

- [x] Full-page home screen widget (Glance): value, arrow, graph, Auto mode, Boost,
      Ease-off, 20/40/45/Other.
- [x] Display units setting: mmol/L or mg/dL (⋮ → Settings → Units).
- [ ] Bolus progress: if CamAPS FX shows a notification while a bolus is delivering,
      mirror its progress as a Live Update (check on a real phone first).
- [x] Launcher shortcuts: 20 g, 40 g, 45 g and Boost on a long press of Rangemo's icon.
- [x] Quick Settings tiles: Glucose (value, unit, trend, age; opens Rangemo) and Meal (opens
      CamAPS FX's carbs box, like Other) (SPEC.md §4.11).
- [x] CamAPS FX shortcuts: an accessibility service, limited to CamAPS FX, that takes the
      meal, Boost and Ease-off buttons (app and widget) to their CamAPS FX screens and types
      a meal's carbs, never delivering (SPEC.md §4.6). Mapped from v1.4 screenshots.
- [x] Full-screen Treat and Meal screens from the home screen (`Treat` + `Meal` buttons;
      `TreatActivity` shows Low hypo presets + Ease-off, High Boost/Bolus + Changed site,
      and Help over the lock screen; Rangemo-local actions work immediately while locked and
      CamAPS FX actions prompt to unlock; `MealScreen` shows Meal bolus presets + CamAPS FX
      Add meal options Slow / fatty and Snack; low alerts labeled "Treated low").
- [x] Simplify glucose alert notification buttons to `Treat` (opening `TreatActivity` over
      the lock screen) and `Wait` (snoozing without opening CamAPS FX), keeping `Help` on
      Urgent low and Stuck high past the Help-only threshold.
- [ ] Consider which Treat actions should be configurable for lock-screen access in Settings.
- [ ] Check CamAPS FX's Add meal navigation (menu drawer → Add meal → Hypoglycaemia
      treatment / Slowly absorbed meal / Meal or snack) on a real phone and tune selectors
      from a bug report if needed (`Open options` drawer button tuned from v1.4 bug report).
- [x] Site, insulin cartridge & sensor age tracking (default 2.5 days / 60 h for Site and
      Insulin, 10 days / 240 h for Sensor): quick `Site` / `Insulin` / `Site + Insulin` /
      `Sensor` logging on `TreatScreen`, home-screen due reminder, and age callout on Stuck
      high / Very high alerts (demo ready to test with Jessica; configurable limits later).
- [x] Alert when CamAPS FX Auto mode turns Off (immediately) or stays Attempting for 15+ min
      (repeating every 30 min), clearing automatically when Auto mode returns to On, with a
      home-screen warning card and `Open CamAPS FX` action.
- [x] Treat → Test ketones: record blood ketone values (mmol/L) to event history with
      configurable Caution (default ≥ 0.6) and Urgent (default ≥ 1.5, with one-tap Help)
      thresholds in Settings.
- [x] Make meal bolus presets configurable in Settings (default 20 g, 30 g, 40 g; 1–250 g),
      updating Meal, the home screen widget, and launcher shortcuts.
- [x] Pump info from CamAPS FX Information (`i`) dialog: passive capture + `Read` / `Refresh`
      on `TreatScreen` + opt-in Settings toggle (*Pump info on Treat* to auto-read on opening
      Treat, unlocking if needed), factual callouts, and immediate follower sharing for pump
      info, ketones, and supply changes.
- [x] Verify CamAPS FX's `(i)` Information button Accessibility selector on a real phone and
      tune `CamapsTask.infoButton` from a bug report (v1.4 exposes it as `ImageButton [Help]`
      on the Home tab).
- [ ] Check Boost and Ease-off shortcuts on a real phone (meal bolus grams verified on
      device; still check Boost when already on and Ease-off).
- [x] Play policy check for the AccessibilityService API (`docs/play-store/README.md`):
      allowed as user-triggered, rule-based automation, with a declaration, disclosure and video.

## Diagnostics

- [x] Debug log on the shared `mikelward/androidlog`: logcat, a persisted file with earlier
      runs and crashes, and process exit reasons.
- [x] "Report a bug": app state, last CamAPS FX notification, log and screenshot, through
      the share sheet (clipboard fallback).
- [x] Add androidlog to the weekly Gradle update batch, as the sibling apps do.
- [ ] Wire `.github/lanes.conf` into `.github/workflows/ci.yml` (`mikelward/lanes`, with
      trusted `init`/`finalize` publishing under `pull_request_target` and the `lanes`
      environment) so the `lanes` check reports before requiring it in the `main` ruleset.

## Phase 2b: Rangemo as the alerting app (to consider)

Goal: alerts come from Rangemo's own logic, without double alarms, and never weaker than
CamAPS FX's. Each step needs the maintainer's sign-off: these are safety decisions.

- [x] Settings → CamAPS FX alerts dialog showing the explicit safety warning first
      (keep authoritative alarms on; potentially unsafe to silence; confirm thresholds and
      test side-by-side first; regularly retest as needs/treatment/body change; report bugs;
      re-enable before disabling or uninstalling Rangemo) with one-tap buttons in the same
      place to open CamAPS FX's notification settings or CamAPS FX itself to adjust or
      re-enable alerts (`SPEC.md` §1).
- [ ] Decide which CamAPS FX high and low alerts (if any) can safely be silenced after
      real-phone side-by-side testing, and which must always stay on. An urgent low must
      always reach the user, from CamAPS FX or Rangemo, even if Rangemo is killed or loses
      notification access.
- [x] Signal loss: warn when no glucose has come from CamAPS FX for 15 minutes (sensor,
      Bluetooth, CamAPS FX, or Rangemo's notification access), repeating every 30 minutes
      for 2 hours (SPEC.md §4.7).
- [x] Say so in the app when notifications are off or the Alerts channel is set below
      Default, with a button to its settings.
- [x] Reliability checks and recovery: home-screen cards for Urgent low channel, muted
      alarm volume, exact alarms, unrestricted battery (without Play-restricted permission),
      and unused-app hibernation; re-arm alarms on reboot/update (`BOOT_COMPLETED`,
      `MY_PACKAGE_REPLACED`) and auto-rebind the listener on signal loss (SPEC.md §4.17).
- [x] Doze-proof stale widget redraws (`WidgetStaleReceiver`), disconnected listener
      reconnect banner, Do Not Disturb alarm-blocking check, Android 16 Live Update
      permission check, and Settings → Test alerts (SPEC.md §4.17).
- [ ] Pump connection: find what CamAPS FX's notifications say when it loses the pump
      (bug report while disconnected), then warn, and say so on the Boost and meal buttons.
- [x] Urgent low alarm below 3.0 mmol/L (or at/below 3.9 heading below 3.0 within 20 min)
      and Low alarm below 3.9 mmol/L: separate alarm-stream channels with bundled looping
      tones (descending C major for urgent, three C5 pulses for low) that Do Not Disturb lets
      through wherever it lets alarms through (SPEC.md §4.8).
- [ ] Check on a real phone that the low and urgent low alarms sound in Do Not Disturb; if
      not, ask for notification policy access so their channels can bypass it.
- [x] Make Low and Urgent low thresholds configurable in Settings (matching High alerts;
      Low 3.3–5.5 mmol/L, Urgent low 2.8–4.0 mmol/L in 0.1 steps with ≥ 0.3 gap).
- [x] High and very high alerts with configurable thresholds in Settings: Stuck high
      (> 10.0 mmol/L for 60 min by default, normal channel obeying DND, single-play G5×3
      tone) and Very high (≥ 15.0 mmol/L by default, alarm-stream channel bypassing DND,
      looping C5→E5→G5 tone), both with Boost and OK (60-min snooze) (SPEC.md §4.18).
- [ ] Confirm the default high alert thresholds (15.0 mmol/L Very high, > 10.0 mmol/L for
      60 min Stuck high, 60 min snooze) and check Very high and Stuck high in Do Not Disturb
      on a real phone (Stuck high is an alarm now, the maintainer's call).
- [x] Full-screen urgent low after 5 ignored minutes, over the lock screen, with Treated
      and OK (maintainer's call; SPEC.md §4.8).
- [x] Play policy check for the `systemExempted` foreground service that loops alarm
      sounds: allowed with the exact-alarm permission; declare it (`docs/play-store/README.md`).
- [ ] Check on a real phone that an alarm keeps looping when CamAPS FX's alert sounds over it.
- [x] Play policy check for `USE_FULL_SCREEN_INTENT`: not pre-granted (Rangemo isn't an
      alarm clock), so the home screen's card asking for it is the path Play expects.
- [x] In-app Settings → Test alerts for each tier (Urgent low, Low, Very high, Stuck high)
      so every alert path can be verified on a phone with Do Not Disturb on and off before
      silencing any CamAPS FX alert.

## Phase 3: more sources

- [x] Deliveroo, Uber Eats, Just Eat and DoorDash: suggest a pre-bolus when the rider is
      nearby (SPEC.md §4.12). Pre-bolus only: no detection of unannounced meals afterwards.
- [ ] Check the delivery apps' real wording and package names from bug reports (the last
      delivery notification is in the report), and tune the matching.
- [x] Daily meal reminder (default on at 18:00, adjustable in ⋮ → Settings → Meal reminder) with
      Bolus, In 30 min and In 60 min (SPEC.md §4.13).
- [x] Pre-bolus prompt from reservation apps (OpenTable, Resy, SevenRooms, TheFork, Tock)
      when the table is ready or the booking is due (SPEC.md §4.19).
- [ ] Check the reservation apps' real wording and package names from bug reports.
- [x] Pre-bolus prompt on arriving at a restaurant, by location: opt-in offline 3-area
      OpenStreetMap cache (~10 km around a ~5.5 km snapped grid), Play Services dynamic
      geofencing (nearest 60 venues + exit/stopped bubble, LocationManager fallback),
      stopped-only downloads and retries, configurable 5–30 min dwell (default 15 min) and reminder
      message, In 10 min snooze, and per-venue Ignore place (SPEC.md §4.22).
- [ ] Mark current location as not a restaurant (e.g., from Settings while at home or work,
      without waiting for a false prompt).
- [ ] Check restaurant arrival on a real phone (background location flow, Play Services
      dynamic geofence DWELL/EXIT delivery with app closed, live Overpass CSV download) and
      complete the Play background-location declaration before a Play release (maintainer's call).
- [x] Pre-bolus prompt when calendar meals and restaurant bookings start ("Dinner with
      Sam", "Reservation at ..."), opt-in with calendar access (SPEC.md §4.14).
- [x] Weekly report: 7-day trends and recurring issues (overnight lows, time-of-day highs/lows,
      urgent lows, variability, signal gaps, week-over-week change), scheduled Saturday at 11:00
      by default and adjustable in Settings (SPEC.md §4.16).
- [x] Timely insights: opt-out recurring low/high pattern insights (2–3+ days) surfaced after
      recovery via quiet notification and dismissible home-screen card, never during an alarm or
      overnight (SPEC.md §4.16).
- [ ] Glooko history (boluses, carbs) for the timeline.
- [ ] Deep links into CamAPS FX's Boost and Ease-off screens, if it ever has them (v1.4
      exposes only its launcher).
- [ ] Optional Accessibility reader for IOB (Boost/Ease-off time left is now read from
      CamAPS FX's home screen).

## Not in the MVP

- Wear OS: tile, complication and the takeaway prompt on the watch.
- [x] Follower mode for a parent or spouse on Android with bring-your-own E2EE relay,
      unanswered-alert escalation, and Help alerts (`docs/SHARING.md`).
- [x] Event history on Primary and Follower (90-day retention, 24-hour E2EE sync, passive
      CamAPS FX final bolus/carb observation when shortcuts are enabled) and single
      chronological CSV download/share for analysis (`SPEC.md` §4.21).
- [ ] Verify CamAPS FX's bolus confirmation/delivery screen and any bolus notification on
      a real phone so `CamapsBolusReader` matches final bolus and carb amounts reliably.
- [ ] Verify Follower mode end-to-end on two real phones with a deployed Cloudflare Worker
      relay (Keystore hardware backing, Doze polling, lock-screen Call/Help).
- [ ] Nightscout `SyncSource` / `SyncPublisher` adapter behind the `:core` sharing interfaces.

## Play release

- [x] Store listing text, icon, feature graphic and phone screenshots (`play/`), drawn by
      `PlayListingScreenshotTest`, and the Play Console answers (`docs/play-store/README.md`).
- [x] Privacy policy (`docs/PRIVACY.md`).
- [ ] Optional: host the privacy policy on GitHub Pages for a tidier URL than the GitHub file
      the listing and app link to now (a repository setting, maintainer's call).
- [x] Check `docs/play-store/README.md`'s answers against Play's policy pages.
- [x] CamAPS FX shortcuts disclosure: say it reads Boost and Ease-off timers and confirmed
      bolus amounts, which stay on the phone, and give it an explicit accept (Play's
      Accessibility API policy).
- [x] A disclosure with an accept step before calendar meals ask for calendar access (Play's
      Health apps policy counts calendar as health-sensitive).
- [x] A privacy policy link in the app (Play's Health apps policy), in About.
- [x] Leave restaurant arrival and the location permissions out of the Play build (`play`
      build type, `:app:verifyPlayManifest`): Play allows background location only for an
      app's core feature (maintainer, 2026-11-30).
- [ ] Bring restaurant arrival back to the Play build: the background location declaration
      and video, and the listing saying it uses location even when Rangemo is closed
      (`docs/play-store/README.md`).
- [ ] A demo mode with sample readings, so Play's reviewers can see Rangemo without CamAPS FX.
- [ ] Publish the listing and bundle from CI, as travelmo's `play` workflow does.

## Alarm timing follow-ups

- [ ] Make the 3 hours high after which acting quiets high alarms for 15 min instead of the
      high snooze configurable in ⋮ → Settings → High alerts (default 3 h, from 1 h to 6 h).
- [x] 5 s of silence between loops of a looping alarm's sound.
- [ ] Make that gap a setting (from about 1.5 s; the maintainer likes 3 s, his wife 5 s;
      default to be decided).
- [ ] Different alarm thresholds asleep and awake (discuss first).

## Decisions needing review

- After 3 hours high, Wait, Boost, Bolus, Changed and Help quiet high alarms for 15 min, not the
  high snooze; the maintainer wasn't sure of this rule (2026-12-04), and it's the first to
  revisit if the 15-minute reminders are too frequent.

- Play listing: category Medical; target audience 13 and over; content rating "Users
  interact" for follower sharing; restaurant arrival's Overpass download declared as shared
  approximate location (`docs/play-store/README.md`).

- Meal presets are grams of carbs (default 20, 30, 40, configurable in Settings from 1 to
  250 g), copied to the clipboard and shown on Meal, the widget, and launcher shortcuts.
- CamAPS FX shortcuts give up after 3 taps or 20 seconds, and treat any screen with a field
  but no carbs field as a form not to touch.
- With three unlabeled tabs, CamAPS FX shortcuts take the first as home and the second as
  meal, as on v1.4.
- Shortcuts don't repeat within a minute (the maintainer's ask): any meal blocks the next
  meal, and Boost and Ease-off each block themselves.
- Meal shortcuts prefill only: they type the grams and never tap Confirm (the maintainer's
  choice, replacing the earlier confirm up to 60 g).
- Repeat interval for alerts is 30 minutes.
- minSdk 35, as in snoozemo.
- Signal loss warns after 15 minutes without a reading, repeats every 30 minutes, and stops
  after 2 hours (CamAPS FX is likely off on purpose by then; the app still says so). The
  check is exact once "Alarms & reminders" is allowed, else inexact and possibly late.
- Urgent low defaults to below 3.0 mmol/L (54 mg/dL, configurable 2.8–4.0 in 0.1 steps),
  under the sensor's range, or at or below the Low threshold and projected below Urgent low
  within 20 minutes; Low defaults to below 3.9 mmol/L (70 mg/dL, configurable 3.3–5.5 in
  0.1 steps, always ≥ Urgent low + 0.3) when not urgent. Both loop bundled alarm-stream tones
  (descending C major for urgent, three C5 pulses for low) until OK or Treated; OK quiets
  its tier for 15 minutes (OK on Low does not snooze Urgent low).
- Very high defaults to 15.0 mmol/L (270 mg/dL, configurable 12.0–22.0) or above the
  sensor's range when not visibly falling, looping an ascending C-major chime on the alarm
  stream (bypassing DND) until OK or Boost, snoozing both Very high and Stuck high for
  60 minutes. Stuck high defaults to > 10.0 mmol/L (180 mg/dL, configurable 8.0–15.0) for
  60 minutes (configurable 30–120 min) when not visibly falling, playing three G5 pulses once
  on a normal channel (obeys DND), snoozing for 60 minutes on OK or Boost without blocking
  Very high.
- Launcher shortcuts are the three configured meal presets (default 20 g, 30 g, 40 g) and
  Boost: launchers show about four, so Ease-off and Other stay on the widget and in the app.
- About lists the licence once (Apache 2.0 covers Rangemo and all its libraries) rather
  than adding a licence-listing library; add one if a non-Apache dependency arrives.
- "Treated" snoozes both Low and Urgent low for 15 minutes, holds off rise alerts for
  45 minutes, and rechecks at 15 minutes (re-alerting only if still low without visibly
  rising, or if readings are stale); it is Rangemo's own note, kept for 14 days, and not
  sent to CamAPS FX.
- The urgent low alarm takes over the screen after 5 minutes without OK or Treated.
- Delivery prompts go on a new Reminders channel (default importance), at most one per app
  per hour, expire after 45 minutes, and don't fire once the order says it has arrived.
- The meal reminder is on by default at 18:00 (the maintainer asked for a 6 pm reminder);
  it's exact once the user allows "Alarms & reminders" (asked for in the Meal reminder
  dialog; the maintainer approved asking), else inexact and up to an hour late.
- Calendar meals remind when the event starts (the maintainer's choice), look a day ahead,
  rescan on any calendar change, every 3 hours and after each reminder, still remind up to
  30 minutes late, and skip all-day events.
