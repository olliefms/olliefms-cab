# Contributing to OllieFMS Cab

## Licensing and the CLA

The app is owned by OG Holdings US, Inc. and licensed under the GNU Affero
General Public License, version 3.

Every contributor signs the
[OllieFMS Contributor License Agreement](https://github.com/olliefms/olliefms-server/blob/main/docs/legal/CLA.md)
before their first pull request is merged; one signature covers every OllieFMS
project. To sign, post the comment that section 7 of the agreement gives on your
pull request. Pull requests opened by AI agents or bots count as contributions of
the person or entity that runs them, who must have signed.

## Building it

With a JDK 17 or newer and the Android SDK (`ANDROID_HOME`):

```sh
scripts/get-sdk.sh        # fetches the OllieFMS Kotlin SDK, at the commit in sdk-version
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug
./gradlew :app:installDebug   # onto a tablet connected by USB
```

The app tests draw every screen into `app/build/screens`. Look at them after
changing one.

`scripts/get-sdk.sh main` moves to the SDK's newest commit and records it in
`sdk-version`.

Read [AGENTS.md](AGENTS.md) for the codebase's rules.
