# Working on OllieFMS Cab

The design record, with the reasons, is https://claude.ai/artifact/RSjKocoLeyRxFaKGvzfuvv
(CB1 to CB16). The mockups are https://claude.ai/artifact/E1EzY5tept3k6WNaxRMmC8.

## Layout

- `core/`: plain Kotlin with no Android in it, so its tests run anywhere. A rule goes here, not in a screen.
  - `Pairing.kt`: the office's one-time code, scanned or typed.
  - `Motion.kt`: when the truck counts as driven, which locks the screen.
  - `LocationPlan.kt`: how often to record location, and when to pause.
  - `TripNow.kt`: which trip and stop the truck is on, early or late, and times as shown.
  - `CheckCalls.kt`: what a check call and its new ETA send.
  - `Outbox.kt`: keeps what the driver did until the server has it.
- `sdk-version`: the commit of olliefms-sdk this builds against. `scripts/get-sdk.sh` puts its source in `.sdk/`.

## Rules

- **Nothing to press or read while driving** except the next stop. No setting turns that off.
- **Nothing the driver did is lost.** Every change goes through `Outbox`, with its own time and one idempotency key.
  Location goes through the SDK's `PositionReporter`.
- **Features follow the company's choices** from `GET /v1/me`, never a guess from scopes.
- **Hours are planning only.** Never call them a log or a record of duty status.
- **Times show on the stop's own clock.**
- **Labels are the trade's usual words**, one or two of them. No text that explains what the screen already shows.
- **Touch targets are at least 70 dp**, and nothing needs typing that a button can do.
- Every server call goes through the SDK.

## Before a pull request

`./gradlew :core:test`
