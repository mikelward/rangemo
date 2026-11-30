# Rangemo privacy policy

Rangemo shows glucose readings from CamAPS FX on your phone. It has no account and no server of
its own, and the developer receives nothing from it.

## What stays on your phone

- **Glucose readings, trend and CamAPS FX status**, read from CamAPS FX's notification through
  the notification access you grant. Rangemo keeps 90 days of readings and events (alerts,
  treatments, meals, boluses, Boost and Ease-off) in its own storage.
- **CamAPS FX shortcuts**, if you turn them on in Accessibility: they see CamAPS FX's screens
  only, to tap through to the meal entry and type the carbs in, and to read Boost and Ease-off
  timers and confirmed bolus amounts for your history.
- **Your calendar**, if you turn on calendar meals: read to find meal times and restaurant
  bookings. Rangemo keeps only an upcoming meal's title and start time, to remind you.
- **Delivery apps' notifications**, if you turn on delivery prompts: read to notice an order,
  and not stored.
- **Your location**, if you turn on restaurant arrival: used to notice when you've arrived at
  a restaurant. Places you ignore are kept so Rangemo doesn't ask again. (Rangemo from Google
  Play doesn't have restaurant arrival and never reads your location.)
- **Settings and the debug log.** The log records what Rangemo decided and why, with no
  locations, place names, tokens or keys.

## What leaves your phone, and only if you turn it on

- **Follower sharing.** Your recent readings and events are encrypted on your phone
  (end-to-end, AES-256-GCM) and sent to the relay you set up, where they expire after 48
  hours. Only the follower you invite holds the key; the relay and the developer can't read
  them. Your follower's phone keeps up to 90 days of what it receives. Stop & revoke deletes
  what's on the relay at once, and your follower's phone deletes your history the next time
  it checks in. The relay remembers the revocation (just a scrambled form of the follower's
  access key, no data) for 30 days; a phone that checks in later, or a revoke more than 30
  days after you last shared, can't be reached.
- **Restaurant arrival** (not in Rangemo from Google Play). To find nearby restaurants without tracking you, Rangemo sends a
  point rounded to about 5.5 km to OpenStreetMap's public Overpass servers
  (`overpass-api.de`, or `overpass.kumi.systems` if that fails) and gets back the eating
  places within 10 km. It sends no glucose, no exact position, no times and no identifier.
  Those servers' own policies apply to the request.
- **Things you share yourself.** A bug report, a weekly report or a CSV export goes only
  where you send it, through the app you pick.

Rangemo has no ads, no analytics and no crash reporting.

## Deleting your data

Uninstall Rangemo, or clear its storage in Android's App info, and everything it kept is gone.
Stop & revoke in sharing settings deletes what's on your relay, and your followers' copies
when their phones next check in.

## Children

Rangemo isn't designed for children under 13.

## Changes and contact

Changes to this policy are published here, and in the app's
[source](https://github.com/mikelward/rangemo); the app's About links here. Questions: play@mikelward.com.
