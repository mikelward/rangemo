# Rangemo: Follower sharing

**Status:** Implemented (E2EE relay + Primary + Follower) · **Date:** 2026-11-29 · **Platform:** Android 15+ (primary and follower)

A design for letting a parent or spouse on Android see live glucose, trend, loop state, and
Rangemo alerts from a primary Rangemo phone — starting with a bring-your-own **end-to-end
encrypted (E2EE) relay** while keeping a thin transport boundary so a **Nightscout** adapter
can be added later.

## 1. Goals and non-goals

### Goals

1. Let one or more Android followers (parent, spouse) view live glucose, trend arrow, age,
   3-hour graph, Auto mode, active Boost/Ease-off countdowns, and *Treated* marks.
2. Run Rangemo's alert engine locally on the follower's phone with the follower's own units,
   thresholds, and snooze settings (Urgent low, Low, Very high, Stuck high, trend alerts, and
   Signal loss).
3. Keep plaintext glucose off every server: end-to-end encrypted with keys held only on the
   paired phones, with zero accounts and no shared Rangemo-operated server for strangers.
4. Keep the transport behind a small `:core` interface so Nightscout (API v3/v1) can plug
   into the same Follower mode later without reworking the UI or alerts.

### Non-goals (for v1)

- **Remote dosing or remote control.** Follower mode is strictly read-only; it never opens
  CamAPS FX on the primary phone, never changes primary settings, and never silences the
  primary phone's alarms.
- **Replacing CamAPS FX or Dexcom alarms** (or CamAPS FX's own Companion SMS). Follower
  alerts add a companion view and depend on internet connectivity on both phones.
- **A Rangemo-hosted public multi-tenant relay.** Users deploy their own tiny relay (e.g., on
  Cloudflare's free tier) rather than relying on the maintainer to run live alert
  infrastructure for third parties.
- **iOS or web follower apps.** Android-only for v1; Nightscout remains the natural future
  path if cross-platform/web viewing is ever needed.
- **Clinician reports.** Rangemo only reads CamAPS FX's notification and lacks insulin
  boluses, basal delivery, and carbs. Clinician reports are better served directly by
  CamAPS FX (`☰ → Statistics → Generate PDF report`, or `☰ → Share → Glooko` with clinic
  ProConnect / AGP PDF / CSV export).

## 2. Architecture: transport-agnostic Follower mode

About 90% of Follower mode (read-only home screen, widget, Live Update, Quick Settings tile,
cadence-aligned polling, Signal loss, local alert engine) is transport-independent. It sits
behind two small interfaces in `:core`:

- **`SyncPublisher`** (primary phone): publishes a `SharedSnapshot` whenever a new reading,
  Auto mode update, Boost/Ease-off change, or *Treated* mark is recorded.
- **`SyncSource`** (follower phone): fetches the latest `SharedSnapshot` (with conditional
  `If-None-Match` / `seq` checks so unchanged polls return `304 Not Modified`).

```text
Primary phone                            Bring-your-own relay              Follower phone
─────────────                            ────────────────────              ──────────────
CamapsListener                           (Cloudflare Worker +              FollowerSyncReceiver
  └─▶ GlucoseRepository                   Durable Object, or                 └─▶ SyncSource
        └─▶ SyncPublisher                 self-hosted HTTP)                        └─▶ GlucoseRepository
              └─▶ AES-256-GCM ──PUT──▶   Opaque ciphertext   ──GET──▶ AES-256-GCM ──▶ AlertPolicy / UI
                                         (48 h TTL, no keys)
```

**Leaving the door open for Nightscout:** a future `NightscoutSyncAdapter` can implement
`SyncPublisher` and `SyncSource` against Nightscout API v3/v1 (mapping readings to `entries`,
*Treated* marks to `treatments`, and Auto mode / Boost / Ease-off to `devicestatus`), reusing
the entire Follower UI, polling scheduler, and alert pipeline unchanged.

## 3. E2EE relay design and security model

### Keys and tokens (generated on-device by Primary)

- `channelId`: 128-bit random URL-safe identifier (routes to one Durable Object).
- `encryptionKey`: 256-bit random symmetric key. **Never sent to the relay.**
- `writeToken`: 256-bit random bearer token held only by Primary (relay stores `SHA-256`).
- `readToken`: 256-bit random bearer token shared with Follower (relay stores `SHA-256`).
- **Multiple followers:** support a small list of hashed `readToken`s per channel (e.g., up
  to 5) so each follower phone gets its own token. Revoking a lost phone deletes its token and
  rotates `encryptionKey` (or creates a new channel) for forward privacy.

### Cryptography (standard JCA, zero extra crypto dependencies)

- **Cipher:** `AES/GCM/NoPadding` with a 256-bit key, a fresh random 96-bit IV per upload,
  and a 128-bit authentication tag.
- **Associated Authenticated Data (AAD):** `v1|<channelId>|<seq>` binds the ciphertext to
  its channel and sequence number, preventing cross-channel substitution and silent rollback.
- **Replay / rollback check:** Follower rejects any payload with `seq <= lastSeq` (except
  explicit channel reset) and always judges freshness from the reading's own `timeMillis`,
  never from when the follower fetched it.
- **Local storage:** Sync secrets are stored locally wrapped with Android Keystore (never in
  Android cloud backup — `android:allowBackup="false"` is already set — and strictly excluded
  from `RangemoLog` and Bug Reports).

### Encrypted snapshot (`SharedSnapshot`, JSON v1)

Each upload encrypts a self-contained rolling snapshot (~2–8 KB plaintext, gzipped before
encryption):

- `schemaVersion`: `1`
- `seq`: monotonically increasing integer
- `publishedAt`: primary wall-clock epoch ms
- `readings`: last 24 hours of `(timeMillis, mmol, bound)` — keeps the 3-hour graph and
  Stuck-high duration intact even after the follower was offline or freshly paired (~288
  readings)
- `autoMode` & `statusTime`: CamAPS FX Auto mode (`On`, `Off`, `Attempting`)
- `activeMode`: optional `(mode: BOOST | EASE_OFF, endsAt)`
- `treatments`: *Treated* timestamps from the last 24 hours
- `activeAlerts`: timestamps when each unanswered alert started ringing on Primary
  (`urgentLowSince`, `lowSince`, `veryHighSince`, `stuckHighSince`). Cleared only when the
  user takes a **corrective action** or glucose recovers — **dismissing/swiping an alert does
  not clear it**.
- `lastAction`: optional latest corrective action (`TREATED`, `EASE_OFF`, `BOOST`, `BOLUS` +
  timestamp).
- `helpRequestedAt`: optional timestamp when the user tapped **Help** on an alert to notify
  followers immediately.
- `events`: primary and CamAPS FX history events from the last 24 hours (alerts, actions,
  Auto mode changes, Boost/Ease-off start/end, meal prefill taps, and observed final bolus
  and carb amounts), merged without duplicates into the follower's 90-day local `events.csv`.

### Minimal relay HTTP contract

Any server implementing these three HTTPS endpoints works with Rangemo:

| Method & Path | Auth | Behavior |
|---|---|---|
| `PUT /v1/channels/{channelId}` | `Bearer <writeToken>` | Creates channel on first write (storing `SHA-256` of `writeToken` and `readToken`s) or overwrites latest ciphertext blob + `seq` + `updatedAt`. Enforces 32 KB max body and 48-hour TTL. |
| `GET /v1/channels/{channelId}` | `Bearer <readToken>` | Returns latest ciphertext blob + `seq` (or `304 Not Modified` when `If-None-Match` matches `seq`). |
| `DELETE /v1/channels/{channelId}` | `Bearer <writeToken>` | Immediately deletes the ciphertext and write token (revocation), keeping only the read token hashes for 30 days so a follower's `GET` gets `410 Gone` and deletes its copy; anyone else gets `404`. |

The relay logs no request bodies, no auth headers, and no client IPs beyond platform defaults.

### Bring-your-own relay hosting

- **Reference implementation (`relay/`):** ~100-line Cloudflare Worker backed by SQLite
  **Durable Objects** (one DO per channel), with a `wrangler deploy` guide and a one-click
  "Deploy to Cloudflare" button.
  - **Why Durable Objects over KV:** immediate strong consistency right after the primary
    uploads (KV can be up to 60 seconds stale across edge regions).
  - **Cost & reliability:** $0/mo on Cloudflare's Workers Free plan (100,000 requests/day,
    100,000 DO row writes/day, 5M row reads/day; one family with 1–2 followers uses ~600–1,000
    requests/day). The free plan hard-stops at limits rather than surprise-billing; Workers
    Paid is $5/mo with Spend Management caps if ever needed.
- **Self-hosted alternative:** a tiny container (e.g., Go/Node + SQLite) behind HTTPS/Caddy
  or Cloudflare Tunnel speaking the exact same 3-endpoint contract.

## 4. Pairing and setup UX

### Primary phone (`⋮ → Settings → Share with follower`)

1. Enter the relay base URL (`https://...`; cleartext `http://` rejected in release builds).
2. Tap **Start sharing** — generates keys, registers the channel on the relay, and displays a
   QR code plus a copyable invite URI:
   `rangemo://follow#v=1&url=<relayUrl>&ch=<channelId>&rt=<readToken>&k=<base64urlKey>`
   *(Using the URL fragment `#` ensures keys never appear in HTTP server logs if tapped in a
   browser.)*
3. Shows last successful upload time and any error, with **Pause sharing** and **Stop &
   revoke** (`DELETE` on the relay + wipe local keys). Followers that check in within 30 days
   get `410 Gone`, delete the person's readings and events and pairing, and say "<name>
   stopped sharing" on the home screen (maintainer's decision, 2026-11-30). The relay keeps a
   channel's token hashes (never its data) for 30 days after the last upload, so a revoke after
   a pause still leaves the marker. A 404 (ciphertext expired after 48 hours unused, or an
   older relay without the marker) keeps the follower's copy, since the person may simply be
   offline.

### Follower phone (onboarding or `⋮ → Settings → Mode`)

1. Accepts the Disclaimer (updated to note that Follower mode also depends on network access
   on both phones and relay availability).
2. Chooses **Follow someone** from the top of the setup screen or `⋮ → Settings → Mode`.
3. Pastes the invite link (or taps a `rangemo://follow#...` link) and sets a short name (e.g., "Alex").
4. Skips Notification Access, CamAPS FX shortcuts (Accessibility), CamAPS FX notification
   minimization, and all meal bolus reminders — none are needed on a follower phone. Every
   remaining Follower permission and reliability prompt (notifications, full-screen alerts,
   Live Updates, exact alarms, unrestricted battery, unused-app restrictions) is optional and
   dismissible via **Not now** (and restorable from `⋮ → Settings → Permission prompts`), while
   relay connection failures stay visible.

## 5. Sync cadence and Doze reliability

- **Primary uploads:** triggered whenever `GlucoseRepository` accepts a new reading, Auto
  mode change, Boost/Ease-off change, active-alert start/clear, corrective action (*Treated*,
  *Ease-off*, *Boost*, *Bolus*), or **Help** tap. Runs asynchronously with backoff on transient
  failures; because every upload sends the full 24-hour snapshot, temporary offline periods
  self-heal on the next upload with no per-reading queue drift.
- **Follower polling and Android Doze:**
  - `Alarms.set` uses `setExactAndAllowWhileIdle`, which Android Doze throttles to **at most
    once every 9 minutes per app** unless the user sets Rangemo to **Unrestricted battery**
    (`PowerManager.isIgnoringBatteryOptimizations`). Running a separate `SignalWatch`
    allow-while-idle alarm alongside polling would also compete for that same quota.
  - **Consolidated wake-up (no `SignalWatch` contention):** in Follower mode, the separate
    `SignalWatch` alarm is not scheduled; instead, `FollowerSyncReceiver` runs
    `Heartbeat.check` and `FollowerEscalationPolicy.evaluate` after every poll attempt (whether
    the fetch succeeded, returned `304`, or failed) and on app start / reboot, so polling never
    starves the 15-minute Signal loss check or the 5-minute escalation check.
  - **With Unrestricted battery (required prerequisite for 5-minute idle cadence):** Rangemo
    already checks `isIgnoringBatteryOptimizations` and links to battery settings without
    declaring `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (`SPEC.md` §4.17). With Unrestricted
    battery enabled, Doze does not throttle `setExactAndAllowWhileIdle`, so after receiving a
    reading at time `T`, Follower schedules its next fetch for `T + 5m 20s`, with retries at
    `+30s`, `+60s`, `+2m`, then every `2m` until a new reading arrives or Signal loss fires at
    15 minutes. When an unanswered alert is pending escalation at `E`, Follower clamps its next
    check to `E + 10s` so it verifies right on time whether a corrective action arrived.
  - **Without Unrestricted battery (Doze fallback):** `FollowerPollPolicy` spaces idle fetches
    to at least 9 minutes rather than scheduling sub-9-minute retries that Doze will defer
    (so readings can lag up to ~9 minutes and Signal loss can trigger around 15–18 minutes in
    deep Doze), while the home screen warns that alerts may be delayed.
  - `BootReceiver` re-arms the follower poll alarm on `BOOT_COMPLETED` and
    `MY_PACKAGE_REPLACED` (`SPEC.md` §4.17).
  - **Push wake-ups for instant Help / escalations:** v1 avoids Google Play Services / Firebase
    SDK dependencies and persistent foreground services, so **Help** arrives on the follower's
    next poll (within ~5 minutes with Unrestricted battery). Adding optional push wake-ups
    (UnifiedPush or FCM) strictly for **Help** and unanswered escalations is the natural next
    step for <2-second delivery.

## 6. Follower UI and alert behavior

### Unanswered-alert escalation and Help (default)

Instead of waking a parent or spouse for every alert the user is already handling, Follower
mode defaults to **escalating only when the patient asks for Help or hasn't taken a corrective
action**:

- **Help button (notify + dial):** When sharing is enabled on Primary, Urgent low and Low
  notifications (and the full-screen Urgent low screen) include a **Help** action that
  immediately publishes `helpRequestedAt` so followers alarm right away without waiting for the
  escalation timer — and, if a family phone number is configured, also opens the phone dialer
  (`ACTION_DIAL`, needing no `CALL_PHONE` permission) prefilled with that number. Follower's
  escalated notifications likewise offer a **Call** action (`ACTION_DIAL`) when a number is
  configured.
- **Default escalation:** Escalate **Urgent low** if no corrective action is recorded within
  **5 minutes** (configurable: Off, Now, 5m, 10m, 15m) and **Stuck high** after **15 minutes**
  (configurable: Off, Now, 15m, 30m). Low and Very high are Off by default and optionally
  configurable with a delay or Now for parents of younger kids.
- **Corrective actions only:**
  - Urgent low / Low: **Treated** or **Ease-off** (or glucose recovering above threshold).
  - Very high / Stuck high: **Boost** (tapped in Rangemo or observed active in CamAPS FX),
    **Bolus**, **Changed**, or **Wait** (on Stuck high during the first 2 hours; clears
    Stuck high escalation without touching Very high), or glucose recovering below threshold.
  - **Dismissing / swiping away an alert on Primary does NOT count as a corrective action** and
    does not cancel the escalation timer.
- **Fail-safe if Primary goes offline:** Once Follower sees an active `urgentLowSince = T`, it
  still escalates at `T + 5 min` if no corrective action or recovery arrives (even if the
  primary phone loses network or battery dies).

### Reused from Primary

- Current value, trend arrow, reading age, stale grey-out (>10 min), 3-hour graph with
  vertical event lines (bolus/meal, Boost, Ease-off, *Treated*, *Changed*), Auto mode,
  active Boost/Ease-off countdowns.
- Status notification, Android 16 Live Update chip and promoted card (display-only, no
  CamAPS FX action buttons).
- Read-only home screen widget and Glucose Quick Settings tile.
- Local 90-day `readings.csv` and `events.csv`, Event history (primary events + follower-local
  escalations/dismissals/signal loss), CSV export, and Weekly report.
- Alarm audio pipeline (`AlarmSoundService` looping tones, DND bypass, full-screen Urgent low)
  using the **follower's own** display unit and escalation/alert settings.

### Changed or hidden in Follower mode

- **Hidden:** Boost, Ease-off, and carb buttons (home screen, widget, notifications), Meal
  Quick Settings tile, launcher meal shortcuts, CamAPS FX shortcuts setting, CamAPS FX alerts
  setting, Delivery/Reservation/Calendar/Daily meal reminders, and Notification Listener
  reliability warnings.
- **Follower alert actions:** **Dismiss** and **Call** (local to the follower phone) instead of
  Treated / Boost / Ease-off / Bolus. Every follower interaction — tapping the notification to
  open Rangemo, tapping **Call**, **Open Rangemo**, or **Dismiss** (on the notification,
  full-screen alert, or in-app banner), or swiping away the notification or *"Alarm sounding"*
  — immediately stops and dismisses the alert on the follower's phone without affecting Primary.
- **Explicit failure states (Principle #3):** Follower distinguishes:
  - *"No glucose from [Name] for 15 min"* — relay is reachable, primary hasn't uploaded a
    fresh reading.
  - *"Can't reach relay for 15 min"* — follower is offline or relay returned errors.
- **Primary activity context:** Follower displays synced bolus/meal, Boost, Ease-off,
  *Treated*, and *Changed* lines on the 3-hour app and widget charts (plus *"Treated X min
  ago"* in status/alert text).

## 7. Privacy, permissions, and Play policy impact

Implementing this feature changes current decisions in `SPEC.md` and requires maintainer
sign-off before implementation and before any Google Play release:

1. **`SPEC.md` §1 & §5 updates:**
   - Move `INTERNET` from debug-only to `app/src/main/AndroidManifest.xml` (release builds).
   - Sharing is **off by default**; when off, release builds make zero network requests.
   - When on, only AES-256-GCM ciphertext is transmitted to the user-configured relay URL.
   - `RangemoLog` and Bug Reports must redact all tokens, keys, and invite URIs (logging only
     a short channel prefix and HTTP status code).
2. **Google Play Data Safety:**
   - Not declared as collected: Play exempts data "unreadable by you or anyone other than the
     sender and recipient", which end-to-end encryption to the user's own relay is
     (`docs/play-store/README.md`).
3. **Optional `CAMERA` permission:**
   - Only needed if we add an in-app QR scanner (e.g., CameraX + ZXing). Starting with QR
     display on Primary + copy/paste invite link on Follower avoids adding `CAMERA` in v1.
4. **Background execution:**
   - Uses the existing `SCHEDULE_EXACT_ALARM` + `systemExempted` alarm-sound service already
     tracked in `TODO.md` for Play review, plus the existing user-guided Unrestricted battery
     check (`SPEC.md` §4.17, without declaring `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) for
     5-minute idle polling. Consolidating Signal loss and escalation checks into the follower
     poll cycle preserves Doze alarm quota and avoids adding a new persistent foreground
     service in v1.

## 8. Decided and open product choices

### Decided

- **Unanswered-alert escalation:** Follower defaults to escalating an Urgent low after 5
  minutes and a Stuck high after 15 minutes without a **corrective action** (*Treated* or
  *Ease-off*; *Boost* or *Bolus* for highs). Dismissing or swiping an alert on Primary does
  **not** count as a corrective action.

### Still open (confirm before PR 3 / PR 4)

1. **Multiple followers in v1:** Support per-follower revocable `readToken`s from day one, or
   start with a single shared read token per channel?
2. **Single APK vs separate flavor:** Plan assumes one APK with a Primary / Follower mode
   switch (simplest maintenance and single Play listing). Confirm.
3. **QR scanning in v1:** Start with QR code display + copy/paste invite URI (zero new
   permissions beyond `INTERNET`), or include an in-app camera QR scanner (`CAMERA` + ZXing)
   in v1?
4. **Primary upload-failure visibility:** Silent warning card on Primary's home screen when
   uploads fail for >15 min, or also a notification?
5. **Follower idle delivery:** Confirm starting with Unrestricted-battery-backed polling
   (Doze-safe ≥9-min fallback when restricted, zero Play Services), or add push wake-ups
   (UnifiedPush or FCM) in v1?

## 9. Proposed implementation order

1. **PR 1 (`:core`):** `SharedSnapshot` model & JSON/GZIP codec, `SharingCrypto` (AES-256-GCM +
   AAD + replay guard), `SyncPublisher` / `SyncSource` interfaces, `FollowerEscalationPolicy`
   (corrective-action-only escalation), `FollowerPollPolicy`, and unit tests (≥95% line
   coverage).
2. **PR 2 (`relay/`):** Minimal Cloudflare Worker + Durable Object E2EE relay (`PUT`/`GET`/
   `DELETE`, SHA-256 token checks, 48-hour TTL, 32 KB limit), automated tests, and deploy
   docs.
3. **PR 3 (`:app` Primary sharing):** `INTERNET` permission in main manifest (after Play Data
   Safety sign-off), `E2eeRelayClient`, upload hook in `GlucoseRepository`, Settings → Share
   with follower UI (URL, QR display, copy invite link, revoke), log redaction, unit tests, and
   light/dark screenshots.
4. **PR 4 (`:app` Follower mode):** Primary/Follower mode onboarding and switching, read-only
   Home/Widget/Live Update/Tile views, `FollowerSyncReceiver` consolidated polling + escalation
   + `Heartbeat.check` + `BootReceiver` wiring, distinct Signal loss states, unit tests, and
   light/dark screenshots.
5. **Follow-ups (as needed):** In-app QR camera scanner; optional `NightscoutSyncAdapter`
   implementing `SyncPublisher` / `SyncSource`.
