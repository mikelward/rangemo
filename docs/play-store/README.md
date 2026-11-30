# Play Console

What to enter in Play Console for Rangemo (`app.rangemo`), worked out from what the release
build does. The listing's text and graphics are in [`play/`](../../play); upload them by hand
under Grow → Store presence → Main store listing until a publishing workflow exists. Keep this
page in step with [`docs/PRIVACY.md`](../PRIVACY.md) and `SPEC.md` §5: a change in what leaves
the phone changes all three.

**Not yet checked against Play's policy pages**, which this repo's agents couldn't reach
(`support.google.com` and `play.google` are outside their network). Every answer below marked
**Check** is a reading of the app, not of the current policy text; re-read the Console's own
wording when you file it.

## Before the first upload

1. **Host the privacy policy.** Data safety, the listing and the permission declarations all
   take its URL, and Play checks that it loads. The planned URL is
   `https://mikelward.github.io/rangemo/PRIVACY.html`, from `docs/PRIVACY.md` through GitHub
   Pages, as the sibling apps do.
2. **Decide the open policy questions** below (Accessibility, background location, full-screen
   intent). Each can block review; each is the maintainer's call (`AGENTS.md`, *Play policy
   questions*).
3. **Record the demonstration videos** the Accessibility and background location declarations
   ask for, on a real phone with CamAPS FX.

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
| Privacy policy | https://mikelward.github.io/rangemo/PRIVACY.html |

The full description carries what Play asks of a health app that isn't a medical device: that
it isn't one, that it doesn't diagnose or treat, to consult a healthcare professional, and what
else it depends on (CamAPS FX on the same phone). It also says Rangemo isn't CamDiab's, so the
CamAPS FX name reads as compatibility, not endorsement. **Check** Play's current disclaimer
wording (Health Content and Services policy).

### Graphics

`PlayListingScreenshotTest` draws every graphic with Android itself, from the launcher icon's
layers and the app's own screens with the screenshot fixtures, so none can drift from the app:

```sh
./gradlew :app:testDebugUnitTest --tests app.rangemo.PlayListingScreenshotTest -Proborazzi.test.record=true
```

CI re-records them with the other screenshots and fails if the committed ones differ.

| File | Size | Notes |
|---|---|---|
| `icon-512.png` | 512 × 512, opaque | The adaptive icon's layers cropped to the 72dp a launcher shows; Play rounds the corners. |
| `feature-graphic.png` | 1024 × 500 | The mark, the name and the short description, inside a 72 px margin Play may crop. |
| `phone-screenshots/*.png` | 1080 × 2160 (2:1, Play's limit) | A caption over the screen in a phone frame; 1080 px wide, so they qualify for Play's recommendations. |

The feature graphic's tagline is `short-description.txt`; change both together. Captions and
the order are in the test.

## App content

| Section | Answer |
|---|---|
| Privacy policy | https://mikelward.github.io/rangemo/PRIVACY.html |
| Ads | No ads. |
| App access | All functionality is available without special access: there's no account. Instructions for reviewers: "Rangemo reads glucose from the CamAPS FX app's notification on the same phone, so without CamAPS FX it shows its setup screen. ⋮ → Settings → Test alerts shows each alert, ⋮ → Event history and ⋮ → Weekly report open without data, and the screenshots show it with CamAPS FX." **Check** whether review wants more; a demo mode would answer it (`TODO.md`). |
| Content rating | Questionnaire below. |
| Target audience | 13 and over; not designed for children, so leave the under-13 groups unticked. Type 1 diabetes starts young, but under-13 brings the Families policy, and a younger child's phone is usually followed by a parent rather than set up alone. A guess, logged in `TODO.md`. |
| News app | No. |
| Government app | No. |
| Financial features | None. |
| Health apps | Yes, it's a health app: tick the diabetes / disease management feature (the nearest to "shows glucose readings from another app and alerts on them"). Not a medical device: Rangemo claims no regulatory clearance. **Check** the categories against the form. |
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

Play counts data as **collected** when it leaves the phone, and **shared** when it goes to a
third party. Rangemo's own server doesn't exist, so almost nothing qualifies:

| What leaves | Counts? | Why |
|---|---|---|
| Follower sharing to the user's relay | No | End-to-end encrypted (AES-256-GCM) to a relay the user runs; neither the relay nor the developer can read it. Play exempts end-to-end encrypted data. |
| Restaurant arrival's venue download | **Yes: Approximate location** | A grid point snapped to about 5.5 km goes to the public OpenStreetMap Overpass servers (`overpass-api.de`, `overpass.kumi.systems`) to fetch nearby venues. |
| Bug reports, weekly reports, CSV exports | No | Only when the user shares them, to an app they pick: user-initiated sharing. |
| The update check | No | Debug builds only; the Play build has none. |

**Overview answers**

- Does the app collect or share user data: **Yes** (the restaurant download alone).
- Encrypted in transit: **Yes** (HTTPS).
- Can users request deletion: **Yes**: the download carries no identifier and nothing is kept
  for the user to ask about; turning Restaurant arrival off stops it. **Check** whether Play
  wants "No" when there's nothing to delete.

**Data types**

| Play's category | Collected | Shared | Ephemeral | Required? | Purposes |
|---|---|---|---|---|---|
| Location: Approximate location | Yes | Yes, to OpenStreetMap's Overpass servers (a third party, not a contracted service provider) | Yes | Optional | App functionality |

Everything else is **not collected**: health info (glucose and doses stay on the phone),
calendar, contacts, precise location, app activity, crash logs, device IDs. If crash reports or
analytics ever ship, add them here and in the policy.

## Permission declarations

### Accessibility API (`CamapsShortcutsService`, `isAccessibilityTool="false"`) — open

Play lets an app that isn't an accessibility tool use the Accessibility API only with a
declaration, an in-app prominent disclosure with consent before the user turns it on, and a
video. Its October 2025 update bars using it to "autonomously initiate, plan, and execute
actions"; Rangemo acts only within 20 seconds of the user's own tap, on CamAPS FX's screens
only, following fixed steps (`SPEC.md` §4.6), which reads as the user-initiated, rule-based use
the policy allows. **Check** the text (Play Console Help, "Use of the AccessibilityService
API").

- Disclosure today: ⋮ → Settings → CamAPS FX shortcuts explains what it does and its risks, then
  opens Android's Accessibility settings. **Check** that it meets the disclosure rules (what data
  it reads, how it's used, a clear accept), or add an explicit "Allow" step.
- Declaration text: "CamAPS FX, an insulin pump app, opens only at its home screen. After the
  user taps a meal, Boost or Ease-off button in Rangemo, the service taps through CamAPS FX to
  that screen and types the meal's carbs in; the user confirms everything in CamAPS FX. It also
  reads CamAPS FX's Boost and Ease-off timers and confirmed bolus amounts for the user's history.
  It sees CamAPS FX's screens only, can't perform gestures, and nothing it reads leaves the
  phone."
- Risk: the highest of the four. If Play refuses, a Play build without the service still works
  (the buttons open CamAPS FX), so the fallback is a Play flavor without it.

### Background location (`ACCESS_BACKGROUND_LOCATION`) — open

Play grants it only when the feature needing it is core to the app, with a declaration and a
video. Restaurant arrival prompts are optional and off by default, and the app's core is
showing glucose, so this is likely refused. Options, the maintainer's call:

1. Declare it anyway, describing the pre-bolus reminder on arrival as the reason.
2. Ship the Play build without `ACCESS_BACKGROUND_LOCATION`: arrival prompts then work only while
   Rangemo is open, or not at all.

The prominent disclosure exists (`RestaurantDisclosureDialog`, shown before the request).

### Full-screen intent (`USE_FULL_SCREEN_INTENT`) — open

From Android 14, Play grants it by default only to calling and alarm apps; others must declare,
and Play revokes it from the rest at install. The urgent low alarm is an alarm, so declare it
as one: "Rangemo's urgent low glucose alarm takes over the screen, over the lock screen, so a
dangerously low reading that has sounded for 5 minutes unanswered wakes the user." If refused,
Rangemo already copes: the home screen offers a card to allow full-screen alarms
(`home-full-screen` screenshot), and the alarm still sounds as a notification on the alarm
stream.

### Foreground service (`systemExempted`, `AlarmSoundService`)

Declare the `systemExempted` type for looping an unanswered alarm's sound; Android allows it to
apps holding the exact-alarm permission, which Rangemo asks for. Use case: "Loops the low and high
glucose alarms' sound until the user answers or swipes the alarm away, so it keeps sounding
with the screen off." **Check** that the
form lists `systemExempted`; if it doesn't, the nearest is "special use", which needs its own
justification.

### No declaration needed

`POST_NOTIFICATIONS`, `INTERNET`, `READ_CALENDAR` (read on the phone only, asked for when calendar
meals are turned on), `SCHEDULE_EXACT_ALARM` (Rangemo doesn't use `USE_EXACT_ALARM`),
`POST_PROMOTED_NOTIFICATIONS`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, and notification access
(granted by the user in Android's settings). **Check** `POST_PROMOTED_NOTIFICATIONS` (`TODO.md`).

## Testing track

Internal testing first: add testers by email list and share the opt-in link. Fill in App
content before the first release; Play holds the rollout until it's done. Release signing is in
`docs/RELEASES.md`.
