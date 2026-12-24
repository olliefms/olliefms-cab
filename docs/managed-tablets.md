# Company-managed tablets

How to set up truck tablets so that a driver can't remove OllieFMS Cab or stop
its location. For the person who manages a fleet's devices. Pairing itself is in
the [README](../README.md#setting-up-a-tablet).

On an ordinary tablet anyone holding it can uninstall or force stop any app,
Cab included. Only a tablet the company manages can refuse. You need:

- a device management service (EMM or MDM) that supports Android Enterprise
  **fully managed** or **dedicated** devices. Your carrier or tablet dealer may
  offer one;
- tablets that are new or factory reset. An ordinary tablet can't be made
  managed without erasing it;
- Android 11 or later on them. Cab runs on Android 10, but blocking force stop
  needs 11.

A **work profile** is not enough: since Android 12 it can't grant location in
advance.

## 1. Give your service the app

- **When Cab is on Google Play:** approve it in your service's managed Google
  Play store. It is not there yet.
- **Until then:** build a release signed with a key of your own, and keep that key: every
  update needs it. Upload it to your service as a private app, as an APK or app
  bundle, whichever it takes. An app
  ID can be used once in all of Google Play, and one
  [published privately can never be made public](https://support.google.com/work/android/answer/6145139).
  So **build it with an app ID of your own** (`applicationId` in
  `app/build.gradle.kts`), never `org.olliefms.cab`. A changed copy that you give
  to others also needs its own name: see [TRADEMARKS.md](../TRADEMARKS.md).

Moving from your own build to the one on Google Play means pairing each tablet
again, since Android sees two different apps.

## 2. Set the policy

Names differ between services. The last column is the name in Google's
[Android Management API](https://developers.google.com/android/management/reference/rest/v1/enterprises.policies),
which many use.

| Set | To | Why | Google's name |
| --- | --- | --- | --- |
| Install | Forced | Installs by itself; the driver can't remove it | `installType: FORCE_INSTALLED` |
| User control of the app | Off | No force stop and no clearing its data. Android 11 or later | `userControlSettings: USER_CONTROL_DISALLOWED` |
| Precise and approximate location | Granted | Nobody has to allow it, or can take it away | `permissionGrants` |
| Location in the background | Granted, listed after the two above | Location starts again after a restart | `permissionGrants`: `ACCESS_BACKGROUND_LOCATION` |
| Notifications | Granted | Shows the next stop behind another app. Android 13 or later | `permissionGrants`: `POST_NOTIFICATIONS` |
| Camera | Granted, or leave it to be asked | Scans the pairing code | `permissionGrants`: `CAMERA` |
| Location on the tablet | Always on | Otherwise the driver can switch it off in the quick settings | `locationMode: LOCATION_ENFORCED` |
| Factory reset | Blocked | A reset removes the management too | `factoryResetDisabled` |
| Safe mode | Blocked | Safe mode starts without installed apps | `safeBootDisabled`, or developer settings disabled |
| Screen lock | None, on a tablet that stays in the truck | After a restart Android waits for somebody to unlock it once | `passwordPolicies` |
| Updates | High priority | See [Updates](#updates) | `autoUpdateMode: AUTO_UPDATE_HIGH_PRIORITY` |

Do **not** opt out of sensor permissions when you enrol the tablets
(`EXTRA_PROVISIONING_SENSORS_PERMISSION_GRANT_OPT_OUT`): location could then
not be granted by policy.

Allow your GPS and ELD apps too. In a policy that lists the allowed apps, one
that is missing is uninstalled. Don't lock the tablet to Cab alone
(single-app kiosk mode) if drivers need the others.

**Always-on VPN.** Android runs one VPN at a time. If your ELD app brings its
own, don't force another.

### Battery

Cab does not support a standard policy for this one yet. Cab asks for it once, as
**Run in the background**: allow it while you set the tablet up. Without it,
location still starts after a restart and after an update, but Android may refuse
to start it again if something else ended it.

On Samsung, Knox Service Plugin can allow it for every tablet, under
[Battery optimization allowlist](https://docs.samsungknox.com/admin/knox-platform-for-enterprise/kbas/kba-1735-apps-not-working-when-the-device-is-in-battery-optimization-mode/).
It needs a Knox Platform for Enterprise premium license.

### Server address

Cab takes one managed setting, `server`: your OllieFMS server's address, or the
company's name on olliefms.com. Whoever types a pairing code then types nothing
else. A scanned code has the address in it and needs no setting.

## 3. Enrol and pair each tablet

1. Turn on the new or reset tablet. On the first screen,
   [tap the same spot six times](https://support.google.com/work/android/answer/9566881)
   and scan your service's enrolment code. Tablets bought through a zero-touch
   reseller, or enrolled with Samsung's Knox Mobile Enrollment, skip this.
2. Wait for Cab to install, and open it.
3. In OllieFMS, open Settings, Truck tablets, and add a tablet to the truck. The
   code works once, for 15 minutes, so make it with the tablet in hand.
4. Scan it, then allow **Run in the background**.

## 4. Check one before the rest

- Settings, Apps, OllieFMS Cab: uninstall and force stop are greyed out or
  refused.
- Restart the tablet and don't open Cab. Its notification comes back, and
  the truck's location in OllieFMS moves on.
- Put your GPS or ELD app in front and drive. The location keeps coming.

## Updates

Android closes an app while it updates it. Cab starts again by itself, and
keeps its pairing and whatever it had not sent. Android doesn't let it come back
onto the screen by itself, so if it was there, a notification asks for a tap. Google Play normally waits for
charging, Wi-Fi and an app not in use, and Cab is always in use, so choose high priority
or a maintenance window at night.

Update your OllieFMS server before the tablets.

## What it can't stop

- A tablet that is switched off, has no signal, or is left behind.
- Someone who takes it out of management with the tablet maker's own tools.

In OllieFMS, Settings, Truck tablets shows when each one was last seen, its
battery, and whether it has power. The server also
[tells the office when a tablet goes quiet](https://github.com/olliefms/olliefms-server/blob/main/docs/operations/truck-tablets.md#a-tablet-that-goes-quiet),
after four hours by default for one with power on a dispatched trip.

## How this is tested

`scripts/test-managed.sh` puts a virtual tablet under management with this
policy on every change, on Android 10 and 16. It then tries to uninstall Cab
and to force stop it (not on Android 10), updates it, and restarts the tablet. The app
has to survive the first two, and location has to arrive from a simulated GPS after the
update and the restart. It uses Android's own management functions, not a
commercial service, and has not been tried on a managed Samsung tablet.
