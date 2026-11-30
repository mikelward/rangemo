# Play Console

What to enter in Play Console for Rangemo (`app.rangemo`), worked out from what the release
build does. The listing's text and graphics are in [`play/`](../../play); upload them by hand
under Grow → Store presence → Main store listing until a publishing workflow exists. Keep this
page in step with [`docs/PRIVACY.md`](../PRIVACY.md) and `SPEC.md` §5: a change in what leaves
the phone changes all three.

Checked against Play's policy pages on 2026-11-30; quotes are from those pages. Google revises
these forms, so re-read the Console's own wording when you file them. **Check** marks what the
pages didn't settle.

## Before the first upload

1. **Check the privacy policy loads** at `https://github.com/mikelward/rangemo/blob/main/docs/PRIVACY.md`, the URL
   the listing, Data safety and the app's About all give; Play checks that it does. (GitHub
   Pages would give a tidier URL; change it in all three if you turn it on.)
2. **Decide background location** below. It can block review, and it's the maintainer's call
   (`AGENTS.md`, *Play policy questions*).
3. **Record the demonstration videos** the Accessibility, background location and foreground
   service declarations ask for, on a real phone with CamAPS FX.

## Store listing

| Field | Answer |
|---|---|
| App name | `play/listings/en-US/title.txt` |
| Short description | `play/listings/en-US/short-description.txt` |
| Full description | `play/listings/en-US/full-description.txt` |
| App icon | `play/icon-512.png` |
| Feature graphic | `play/listings/en-US/feature-graphic.png` |
| Phone screenshots | `play/listings/en-US/phone-screenshots/`, in name order |
| App category | Medical |
| Tags | Diabetes, Health monitoring (pick the nearest Play offers) |
| Contact email | play@mikelward.com |
| Website | https://github.com/mikelward/rangemo |
| Privacy policy | https://github.com/mikelward/rangemo/blob/main/docs/PRIVACY.md |

The full description carries what Play asks of a health app that isn't a medical device, in
the policy's words: that it is "not a medical device and does not diagnose, treat, cure, or
prevent any medical condition", a reminder to "consult a healthcare professional for medical
advice, diagnosis, or treatment", and what else it relies on (CamAPS FX with its CGM and pump),
since such an app "must not imply that it can function independently". It also documents the
accessibility service ("The use of the Accessibility API must be documented in the Google Play
listing") and background location (its disclosure "Must be within the app itself as well as in
the app description"), and says Rangemo isn't CamDiab's, so the CamAPS FX name reads as
compatibility, not endorsement.

### Graphics

`PlayListingScreenshotTest` draws every graphic with Android itself, from the launcher icon's
layers and the app's own screens with the screenshot fixtures, so none can drift from the app:

```sh
./gradlew :app:testDebugUnitTest --tests app.rangemo.PlayListingScreenshotTest -Proborazzi.test.record=true
```

CI re-records them with the other screenshots and fails if the committed ones differ.

| File | Size | Notes |
|---|---|---|
| `icon-512.png` | 512 × 512, 32-bit PNG, every pixel opaque | The adaptive icon's layers cropped to the 72dp a launcher shows; Play rounds the corners. |
| `feature-graphic.png` | 1024 × 500, 24-bit PNG (no alpha, as Play requires) | The mark, the name and the short description, inside a 72 px margin Play may crop. |
| `phone-screenshots/*.png` | 1080 × 1920 (9:16), 24-bit PNG | A caption over the screen, with no device frame (Play advises against "Device imagery"). Four or more at this size qualify for Play's recommendations; the caption takes under 20% of the height, as Play advises. |

The feature graphic's tagline is `short-description.txt`; change both together. Captions and
the order are in the test.

## App content

| Section | Answer |
|---|---|
| Privacy policy | https://github.com/mikelward/rangemo/blob/main/docs/PRIVACY.md |
| Ads | No ads. |
| App access | All functionality is available without special access: there's no account. Instructions for reviewers: "Rangemo reads glucose from the CamAPS FX app's notification on the same phone, so without CamAPS FX it shows its setup screen. ⋮ → Settings → Test alerts shows each alert, ⋮ → Event history and ⋮ → Weekly report open without data, and the screenshots show it with CamAPS FX." **Check** whether review wants more; a demo mode would answer it (`TODO.md`). |
| Content rating | Questionnaire below. |
| Target audience | 13 and over; not designed for children, so leave the under-13 groups unticked. Type 1 diabetes starts young, but under-13 brings the Families policy, and a younger child's phone is usually followed by a parent rather than set up alone. A guess, logged in `TODO.md`. |
| News app | No. |
| Government app | No. |
| Financial features | None. |
| Health apps | Tick **Diseases and Conditions Management** ("like diabetes") and **Medication and Treatment Management** (meal and bolus reminders). Not **Medical Device Apps**: that's for apps "regulated as medical devices" or "interfacing with medical device hardware", and Rangemo is neither; it reads another app's notification. |
| Data safety | Below. |
| Advertising ID | Not used; no ad or analytics SDK. |
| Account deletion | No accounts, so nothing to delete. History is deleted with the app or Android's Clear storage. |
| Permission declarations | Below: Accessibility API, background location, full-screen intent, foreground service. |

### Content rating questionnaire

- Category: **All other app types**.
- Violence, sexuality, language, controlled substances, gambling, horror: **No** to all.
- **Users can interact or exchange content: Yes**, to be safe. Follower sharing sends readings
  and alerts to one person the user invites, through the user's own relay; there's no chat, no
  profile and nothing public.
- **Shares the user's current physical location: No.** Restaurant arrival uses location on the
  phone; nothing with a location goes to another user.
- **Digital purchases: No.**

Expect Everyone / PEGI 3, with "Users Interact".

## Data safety

Play counts data as **collected** when it leaves the phone, "irrespective of whether data is
transmitted to you or a third-party server", and **shared** when it goes to a third party. Rangemo's own server doesn't exist, so almost nothing qualifies:

| What leaves | Counts? | Why |
|---|---|---|
| Follower sharing to the user's relay | No | End-to-end encrypted (AES-256-GCM) to a relay the user runs; neither the relay nor the developer can read it. Play exempts data "unreadable by you or anyone other than the sender and recipient". |
| Restaurant arrival's venue download | **Yes: Approximate location** | A grid point snapped to about 5.5 km (Play's approximate location is an "area greater than or equal to 3 square kilometers") goes to the public OpenStreetMap Overpass servers (`overpass-api.de`, `overpass.kumi.systems`) to fetch nearby venues. |
| Bug reports, weekly reports, CSV exports | No | Only when the user shares them, to an app they pick: user-initiated sharing. |
| The update check | No | Debug builds only; the Play build has none. |

**Overview answers**

- Does the app collect or share user data: **Yes** (the restaurant download alone).
- Encrypted in transit: **Yes** (HTTPS).
- Can users request deletion: **No**. Play's "Yes" means offering "a mechanism to request data
  deletion" or deleting automatically "within 90 days"; Rangemo keeps nothing off the phone and
  can't delete from the public Overpass servers.

**Data types**

| Play's category | Collected | Shared | Ephemeral | Required? | Purposes |
|---|---|---|---|---|---|
| Location: Approximate location | Yes | Yes, to OpenStreetMap's Overpass servers (a third party, not a contracted service provider) | No: the servers' retention is outside Rangemo's control | Optional | App functionality |

Everything else is **not collected**: health info (glucose and doses stay on the phone),
calendar, contacts, precise location, app activity, crash logs, device IDs. If crash reports or
analytics ever ship, add them here and in the policy.

## Permission declarations

### Accessibility API (`CamapsShortcutsService`, `isAccessibilityTool="false"`)

Allowed, with a declaration, an in-app disclosure and a video. The policy bars using the API to
"autonomously initiate, plan, and execute actions" but "does not prohibit deterministic,
rule-based automation… 'If Trigger X occurs, perform Action Y'". Rangemo acts only within 20
seconds of the user's own tap, on CamAPS FX's screens only, following fixed steps (`SPEC.md`
§4.6).

- **Disclosure.** It must "describe the data being accessed", "explain how the data will be used
  and/or shared", "require affirmative user action for consent (for example, tap to accept…)",
  be shown "in the normal usage of the app" (not only in settings), and "cannot be substituted
  with AccessibilityService_description". `ShortcutsDialog` opens from the home screen's
  suggestion card and from ⋮ → Settings, says what the service does and reads (Boost and
  Ease-off timers, confirmed bolus amounts), that it stays on the phone unless shared with a
  follower or exported, and asks: Agree opens
  Accessibility settings, No thanks closes it.
- **Declaration.** Purpose: App functionality. Collects or shares personal data through it:
  No. The history it adds to leaves the phone only end-to-end encrypted or when the user
  exports it, both of which Data safety exempts.
  Description: "CamAPS FX, an insulin pump app, opens only at its home screen. After the user
  taps a meal, Boost or Ease-off button in Rangemo, the service taps through CamAPS FX to that
  screen and types the meal's carbs in; the user confirms everything in CamAPS FX. It also
  reads CamAPS FX's Boost and Ease-off timers and confirmed bolus amounts for the user's
  history. It sees CamAPS FX's screens only and can't perform gestures. What it reads goes
  to no server of ours; it leaves the phone only if the user shares their history with a
  follower (end-to-end encrypted, to the user's own relay) or exports it."
- **Video.** Open Rangemo; show the whole disclosure; accept and turn the service on; show
  declining and how the disclosure comes back; then a meal shortcut in use.
- If Play still refuses, a Play build without the service works: the buttons open CamAPS FX.

### Background location (`ACCESS_BACKGROUND_LOCATION`) — open, the maintainer's call

1. Declare it anyway, describing the pre-bolus reminder on arrival as the reason.
2. Ship the Play build without `ACCESS_BACKGROUND_LOCATION`: arrival prompts then work only while
   Rangemo is open, or not at all. Google's suggested alternative is foreground location;
   geofencing still needs `ACCESS_BACKGROUND_LOCATION`.

The policy: use it "only… if it's required for the core functionality… Without this core
feature, your app is broken or rendered unusable"; reviewers ask "Could the app deliver the
same experience without accessing the location in the background?", and "We can only evaluate
one feature at a time." An optional reminder that's off by default fails that test, so option 2
is the likelier path to approval.

The in-app disclosure (`RestaurantDisclosureDialog`, before the request) and the listing both
say location is used in the background, as the policy asks.

### Full-screen intent (`USE_FULL_SCREEN_INTENT`)

Play grants it by default only when "the core functionality of their app falls under… setting
an alarm [or] receiving phone or video calls"; otherwise "apps must request permission from the
user". Rangemo isn't an alarm clock, so declare that honestly and expect no pre-grant. It
already asks: the home screen shows a card to allow full-screen alarms (`home-full-screen`
screenshot), and without it the urgent low still sounds as a notification on the alarm stream.
Use case for the form: "Rangemo's urgent low glucose alarm takes over the screen, over the lock
screen, once a dangerously low reading has sounded for 5 minutes unanswered."

### Foreground service (`systemExempted`, `AlarmSoundService`)

Android reserves `systemExempted` for, among others, "Apps holding SCHEDULE_EXACT_ALARM or
USE_EXACT_ALARM permission", which Rangemo asks for. Play's foreground service criteria don't
apply to `systemExempted`, but the declaration still describes each use. The type isn't in
Play's use-case list, so enter it manually:

- Use case: "Loops the low and high glucose alarms' sound until the user answers or swipes the
  alarm away, so it keeps sounding with the screen off."
- Impact if deferred or interrupted: "An urgent low alarm goes quiet while the user may be
  unresponsive."
- Video: ⋮ → Settings → Test alerts → urgent low with the screen off; the sound continues until
  answered.

### No declaration needed

`POST_NOTIFICATIONS`, `INTERNET`, `SCHEDULE_EXACT_ALARM` (Rangemo doesn't use
`USE_EXACT_ALARM`), `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, and notification access (granted by
the user in Android's settings; the listing says why it's needed).

- `READ_CALENDAR` files no form, but the Health apps policy lists calendar access as
  health-sensitive: the app "must prominently disclose… and have the user provide affirmative
  consent" before asking. Turning calendar meals on shows `CalendarDisclosureDialog` first, and
  asks for access only on Continue.
- `POST_PROMOTED_NOTIFICATIONS` (Live Updates) has no Play declaration. Android's Live Update
  guidance lists "alerts" among inappropriate uses and wants user-initiated activities, so the
  system or a phone maker may demote the out-of-range chip; that's a design question, not a
  form.

## Testing track

Internal testing first: add testers by email list and share the opt-in link. Fill in App
content before the first release; Play holds the rollout until it's done. Release signing is in
`docs/RELEASES.md`.
