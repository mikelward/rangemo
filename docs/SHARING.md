# Steadmo: Follower sharing plan

**Status:** Plan (not built yet) · **Date:** 2026-11-29 · **Platform:** Android 15+ (primary and follower)

A design for letting a parent or spouse on Android see live glucose, trend, loop state, and
Steadmo alerts from a primary Steadmo phone — starting with a bring-your-own **end-to-end
encrypted (E2EE) relay** while keeping a thin transport boundary so a **Nightscout** adapter
can be added later.

## 1. Goals and non-goals

### Goals

1. Let one or more Android followers (parent, spouse) view live glucose, trend arrow, age,
   3-hour graph, Auto mode, active Boost/Ease-off countdowns, and *Treated* marks.
2. Run Steadmo's alert engine locally on the follower's phone with the follower's own units,
   thresholds, and snooze settings (Urgent low, Low, Very high, Stuck high, trend alerts, and
   Signal loss).
3. Keep plaintext glucose off every server: end-to-end encrypted with keys held only on the
   paired phones, with zero accounts and no shared Steadmo-operated server for strangers.
4. Keep the transport behind a small `:core` interface so Nightscout (API v3/v1) can plug
   into the same Follower mode later without reworking the UI or alerts.

### Non-goals (for v1)

- **Remote dosing or remote control.** Follower mode is strictly read-only; it never opens
  CamAPS FX on the primary phone, never changes primary settings, and never silences the
  primary phone's alarms.
- **Replacing CamAPS FX or Dexcom alarms** (or CamAPS FX's own Companion SMS). Follower
  alerts add a companion view and depend on internet connectivity on both phones.
- **A Steadmo-hosted public multi-tenant relay.** Users deploy their own tiny relay (e.g., on
  Cloudflare's free tier) rather than relying on the maintainer to run live alert
  infrastructure for third parties.
- **iOS or web follower apps.** Android-only for v1; Nightscout remains the natural future
  path if cross-platform/web viewing is ever needed.
- **Clinician reports.** Steadmo only reads CamAPS FX's notification and lacks insulin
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
  from `SteadmoLog` and Bug Reports).

### Encrypted snapshot (`SharedSnapshot`, JSON v1)

Each upload encrypts a self-contained rolling snapshot (~2–8 KB plaintext, gzipped before
encryption):

- `schemaVersion`: `1`
- `seq`: monotonically increasing integer
- `publishedAt`: primary wall-clock epoch ms
- `readings`: last 24 hours of `(timeMillis, mmol, bound)` — keeps the 3-hour graph and
  Stuck-high duration intact even after the follower was offline or freshly paired (~288
  readings)
- `status` & `statusTime`: CamAPS FX Auto mode (`On`, `Off`, `Attempting`)
- `activeMode`: optional `(mode: BOOST | EASE_OFF, endsAt)`
- `treatments`: *Treated* timestamps from the last 24 hours
- `primaryAck`: optional lightweight status (`treatedAt`, `lowAckAt`, `urgentLowAckAt`,
  `highAckAt`) so a parent can see whether the user is awake and responding

### Minimal relay HTTP contract

Any server implementing these three HTTPS endpoints works with Steadmo:

| Method & Path | Auth | Behavior |
|---|---|---|
| `PUT /v1/channels/{channelId}` | `Bearer <writeToken>` | Creates channel on first write (storing `SHA-256` of `writeToken` and `readToken`s) or overwrites latest ciphertext blob + `seq` + `updatedAt`. Enforces 32 KB max body and 48-hour TTL. |
| `GET /v1/channels/{channelId}` | `Bearer <readToken>` | Returns latest ciphertext blob + `seq` (or `304 Not Modified` when `If-None-Match` matches `seq`). |
| `DELETE /v1/channels/{channelId}` | `Bearer <writeToken>` | Immediately deletes channel state and tokens (revocation). |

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
   `steadmo://follow#v=1&url=<relayUrl>&ch=<channelId>&rt=<readToken>&k=<base64urlKey>`
   *(Using the URL fragment `#` ensures keys never appear in HTTP server logs if tapped in a
   browser.)*
3. Shows last successful upload time and any error, with **Pause sharing** and **Stop &
   revoke** (`DELETE` on the relay + wipe local keys).

### Follower phone (onboarding or `⋮ → Settings → Mode`)

1. Accepts the Disclaimer (updated to note that Follower mode also depends on network access
   on both phones and relay availability).
2. Chooses **My own CamAPS FX** (Primary) or **Follow someone** (Follower).
3. Scans the QR code or pastes the invite link and sets a short name (e.g., "Alex").
4. Skips Notification Access, CamAPS FX shortcuts (Accessibility), and CamAPS FX notification
   minimization prompts — none are needed on a follower phone.

## 5. Sync cadence and Doze reliability

- **Primary uploads:** triggered whenever `GlucoseRepository` accepts a new reading, Auto
  mode change, Boost/Ease-off change, or *Treated* tap. Runs asynchronously with backoff on
  transient failures; because every upload sends the full 24-hour snapshot, temporary offline
  periods self-heal on the next upload with no per-reading queue drift.
- **Follower polling and Android Doze:**
  - `Alarms.set` uses `setExactAndAllowWhileIdle`, which Android Doze throttles to **at most
    once every 9 minutes per app** unless the user sets Steadmo to **Unrestricted battery**
    (`PowerManager.isIgnoringBatteryOptimizations`). Running a separate `SignalWatch`
    allow-while-idle alarm alongside polling would also compete for that same quota.
  - **Consolidated wake-up (no `SignalWatch` contention):** in Follower mode, the separate
    `SignalWatch` alarm is not scheduled; instead, `FollowerSyncReceiver` runs
    `Heartbeat.check` after every poll attempt (whether the fetch succeeded, returned `304`,
    or failed) and on app start / reboot, so polling never starves the 15-minute Signal loss
    check.
  - **With Unrestricted battery (required prerequisite for 5-minute idle cadence):** Steadmo
    already checks `isIgnoringBatteryOptimizations` and links to battery settings without
    declaring `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (`SPEC.md` §4.17). With Unrestricted
    battery enabled, Doze does not throttle `setExactAndAllowWhileIdle`, so after receiving a
    reading at time `T`, Follower schedules its next fetch for `T + 5m 20s`, with retries at
    `+30s`, `+60s`, `+2m`, then every `2m` until a new reading arrives or Signal loss fires at
    15 minutes. Follower setup and the home-screen warning card call out Unrestricted battery
    as required for timely alerts.
  - **Without Unrestricted battery (Doze fallback):** `FollowerPollPolicy` spaces idle fetches
    to at least 9 minutes rather than scheduling sub-9-minute retries that Doze will defer
    (so readings can lag up to ~9 minutes and Signal loss can trigger around 15–18 minutes in
    deep Doze), while the home screen warns that alerts may be delayed.
  - `BootReceiver` re-arms the follower poll alarm on `BOOT_COMPLETED` and
    `MY_PACKAGE_REPLACED` (`SPEC.md` §4.17).
  - **Why no FCM / foreground WebSocket in v1:** avoids Google Play Services / Firebase SDK
    dependencies, keeps Steadmo 100% Apache 2.0 and reproducible from source, avoids sending
    device tokens or alert timing metadata to Google, and avoids a new persistent foreground
    service for Play review. If 5-minute idle delivery without Unrestricted battery (or
    sub-minute *Treated* sync) is wanted later, push wake-ups (UnifiedPush or FCM) can trigger
    the same `SyncSource` fetch.

## 6. Follower UI and alert behavior

### Reused from Primary

- Current value, trend arrow, reading age, stale grey-out (>10 min), 3-hour graph with
  *Treated* ticks, Auto mode, active Boost/Ease-off countdowns.
- Status notification, Android 16 Live Update chip and promoted card (display-only, no
  CamAPS FX action buttons).
- Read-only home screen widget and Glucose Quick Settings tile.
- Local 14-day `readings.csv` and Weekly report.
- Full alert suite (`UrgentLow`, `LowAlert`, `HighAlert`, `VeryHigh`, `AlertPolicy`,
  `AlarmSoundService` looping tones, DND bypass, full-screen Urgent low) using the
  **follower's own** configurable thresholds, display unit, and snooze settings.

### Changed or hidden in Follower mode

- **Hidden:** Boost, Ease-off, and carb buttons (home screen, widget, notifications), Meal
  Quick Settings tile, launcher meal shortcuts, CamAPS FX shortcuts setting, CamAPS FX alerts
  setting, Delivery/Reservation/Calendar/Daily meal reminders, and Notification Listener
  reliability warnings.
- **Follower alert actions:** **Dismiss / Snooze** (local to the follower phone) instead of
  Treated / Boost / Ease-off / Bolus.
- **Explicit failure states (Principle #3):** Follower distinguishes:
  - *"No glucose from [Name] for 15 min"* — relay is reachable, primary hasn't uploaded a
    fresh reading.
  - *"Can't reach relay for 15 min"* — follower is offline or relay returned errors.
- **Primary activity context:** Follower displays when Primary tapped *Treated* (tick on
  graph + *"Treated X min ago"* in status/alert text) and holds off rise alerts for 45 min.

## 7. Privacy, permissions, and Play policy impact

Implementing this feature changes current decisions in `SPEC.md` and requires maintainer
sign-off before implementation and before any Google Play release:

1. **`SPEC.md` §1 & §5 updates:**
   - Move `INTERNET` from debug-only to `app/src/main/AndroidManifest.xml` (release builds).
   - Sharing is **off by default**; when off, release builds make zero network requests.
   - When on, only AES-256-GCM ciphertext is transmitted to the user-configured relay URL.
   - `SteadmoLog` and Bug Reports must redact all tokens, keys, and invite URIs (logging only
     a short channel prefix and HTTP status code).
2. **Google Play Data Safety:**
   - Declare *Health and fitness → Health info* as transmitted off-device (optional /
     user-initiated, encrypted in transit, ephemeral with 48-hour TTL and user-initiated
     deletion via Stop & revoke) and update the Privacy Policy.
3. **Optional `CAMERA` permission:**
   - Only needed if we add an in-app QR scanner (e.g., CameraX + ZXing). Starting with QR
     display on Primary + copy/paste invite link on Follower avoids adding `CAMERA` in v1.
4. **Background execution:**
   - Uses the existing `SCHEDULE_EXACT_ALARM` + `systemExempted` alarm-sound service already
     tracked in `TODO.md` for Play review, plus the existing user-guided Unrestricted battery
     check (`SPEC.md` §4.17, without declaring `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) for
     5-minute idle polling. Consolidating Signal loss into the follower poll cycle preserves
     Doze alarm quota and avoids adding a new persistent foreground service in v1.

## 8. Open product decisions (confirm before building)

1. **Primary *Treated* vs Follower alarms:** When Primary taps *Treated*, should Follower's
   active Low / Urgent low alarm quiet automatically, or stay sounding until the follower
   dismisses it while showing *"Treated at HH:MM"*?
2. **Multiple followers in v1:** Support per-follower revocable `readToken`s from day one, or
   start with a single shared read token per channel?
3. **Single APK vs separate flavor:** Plan assumes one APK with a Primary / Follower mode
   switch (simplest maintenance and single Play listing). Confirm.
4. **QR scanning in v1:** Start with QR code display + copy/paste invite URI (zero new
   permissions beyond `INTERNET`), or include an in-app camera QR scanner (`CAMERA` + ZXing)
   in v1?
5. **Primary upload-failure visibility:** Silent warning card on Primary's home screen when
   uploads fail for >15 min, or also a notification?
6. **Follower idle delivery:** Confirm starting with Unrestricted-battery-backed polling
   (Doze-safe ≥9-min fallback when restricted, zero Play Services), or add push wake-ups
   (UnifiedPush or FCM) in v1?

## 9. Proposed implementation order

1. **PR 1 (`:core`):** `SharedSnapshot` model & JSON codec, `E2eeCrypto` (AES-256-GCM + AAD +
   replay guard), `SyncPublisher` / `SyncSource` interfaces, `FollowerPollPolicy`, and unit
   tests (≥95% line coverage).
2. **PR 2 (`relay/`):** Minimal Cloudflare Worker + Durable Object E2EE relay (`PUT`/`GET`/
   `DELETE`, SHA-256 token checks, 48-hour TTL, 32 KB limit), automated tests, and deploy
   docs.
3. **PR 3 (`:app` Primary sharing):** `INTERNET` permission in main manifest,
   `E2eeRelayClient`, upload hook in `GlucoseRepository`, Settings → Share with follower UI
   (URL, QR display, copy invite link, revoke), log redaction, unit tests, and light/dark
   screenshots.
4. **PR 4 (`:app` Follower mode):** Primary/Follower mode onboarding and switching, read-only
   Home/Widget/Live Update/Tile views, `FollowerSyncReceiver` cadence-aligned polling +
   `BootReceiver` wiring, distinct Signal loss states, unit tests, and light/dark screenshots.
5. **Follow-ups (as needed):** In-app QR camera scanner; optional `NightscoutSyncAdapter`
   implementing `SyncPublisher` / `SyncSource`.
