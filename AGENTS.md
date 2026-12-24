# Working on OllieFMS Cab

The design record, with the reasons, is https://claude.ai/artifact/RSjKocoLeyRxFaKGvzfuvv
(CB1 to CB25). The mockups are https://claude.ai/artifact/E1EzY5tept3k6WNaxRMmC8.

## Layout

- `core/`: plain Kotlin with no Android in it, so its tests run anywhere. A rule goes here, not in a screen.
  - `Pairing.kt`: the office's one-time code, scanned or typed.
  - `Motion.kt`: when the truck counts as driven, which locks the screen. Losing the GPS or restarting never unlocks it.
  - `LocationPlan.kt`: how often to record location, when to pause, and which fixes are too rough to use.
  - `TripNow.kt`: which trip and stop the truck is on, early or late, and times as shown.
  - `CheckCalls.kt`: what a check call and its new ETA send.
  - `Trailers.kt`, `Hours.kt`, `Tips.kt`: hooking and dropping, hours left for planning, and what drivers say of a stop.
  - `Papers.kt`: the permit book, its pages kept as files; `Cab.fetchPapers` gets them beside the sync, not in it.
    The company's logo is kept the same way.
  - `Cab.kt`: a paired tablet, tying these together with the server and what is saved on disk.
    A sync asks for the server's versions first and reads only what differs; `listen` makes one happen at once.
  - `Way.kt`: miles left and the live ETA. The driving time is the router's, or a rule of thumb without one. The server's plan gives only the breaks and rests; the time counts from the last position.
  - `Brand.kt`: the company's colours as the server works them out for these screens, measured before they are used. From an
    older server, its main colour alone, moved until it can be seen by night and by day.
  - `Tablet.kt`: the company's choices, and calls the SDK does not have yet.
  - `Outbox.kt`: keeps what the driver did until the server has it.
- `app/`: the Android app.
  - `CabService.kt`: runs for as long as the tablet is on; location, sending and the notification live here.
  - `Restart.kt`: starts it again after a reboot, an update, or Android closing the app. `CabApp.comeBack` does so for a
    process that was started for nothing, as an update can leave behind, and asks for a tap if the app was on screen.
  - `Tls.kt`: post-quantum key exchange, from Conscrypt. Every connection goes through `CabApp.http`, which has it.
  - `ui/`: the screens, in Compose. `Theme.kt` has every colour, and scales each screen from one of two boards
    (1280 by 800, or 420 by 800 for a split screen). Sizes in the screens are the board's.
- `manager/`: stands in for a company's device manager in `scripts/test-managed.sh`, which CI runs on virtual tablets. Never
  shipped. Its policy is the one in `docs/managed-tablets.md`: change both together.
- `sdk-version`: the commit of olliefms-sdk this builds against. `scripts/get-sdk.sh` puts its source in `.sdk/`.

## Rules

- **Nothing to press or read while driving** except the next stop. No setting turns that off.
- **Nothing the driver did is lost.** Every change goes through `Outbox`, with its own time and one idempotency key.
  Location goes through the SDK's `PositionReporter`.
- **A closed or suspended company is not a refusal** (`shut()` in `Outbox.kt`): keep all that waits, stay paired, ask every 5 minutes.
- **Features follow the company's choices** from `GET /v1/me`, never a guess from scopes.
- **Hours are planning only.** Never call them a log or a record of duty status.
- **Times show on the stop's own clock.**
- **Labels are the trade's usual words**, one or two of them. No text that explains what the screen already shows.
- **Most trucks keep a GPS or ELD app in front.** Location must not depend on the app being seen, and every screen must
  work in a narrow pane.
- **Arrivals and departures are the server's to work out** from the positions. The buttons correct them.
- **Touch targets are at least 60 on the board**, and nothing needs typing that a button can do.
- Every server call goes through the SDK. Send times with `Instant.stamp()`: the server refuses fractions of a second in
  a stop's times.
- No Google Play services: many truck tablets have none.

## Before a pull request

`./gradlew :core:test :app:testDebugUnitTest :app:lintDebug`, then look at `app/build/screens`.

Where Maven Central answers 429, do as CI does: `-I scripts/mirror.init.gradle.kts`, and `ROBOLECTRIC_REPO` for the app
tests.
