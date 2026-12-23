# OllieFMS Cab

The truck's own Android tablet app, for
[olliefms-server](https://github.com/olliefms/olliefms-server). The fleet pairs
a tablet to a truck; no driver signs in. It sends the truck's location, shows
the trip, and lets each company choose what else it does: check calls, hooking
and dropping trailers, each driver's hours left, and the permit book, kept on
the tablet for an inspection without signal. The hours are for planning only:
it is not an electronic logbook.

The drivers' phone app and the [office app](https://github.com/olliefms/olliefms-app)
are separate.

**Status:** early. It pairs, sends location in the background and shows the
trip, and is on trial on one tablet. It needs an olliefms-server with
pairing codes: update the server before the tablets. There is no download yet: [build it](CONTRIBUTING.md).

## Setting up a tablet

Android 10 or newer, with GPS. The server must have an `https` address.

1. Install the app and open it.
2. In OllieFMS, open Settings, Truck tablets, and add a tablet to the truck.
   Scan the code it shows, or type the server's address and the code. For a company on
   olliefms.com, its name there is enough.
3. Allow what the app asks for. "Allow all the time" and "Run in the background"
   let location start again by itself after the tablet restarts. With a screen
   lock, Android waits until somebody unlocks the tablet once: use none on a
   tablet that stays in the truck.

Some makers stop background apps in settings of their own. On Samsung tablets,
also add OllieFMS Cab under Battery, Never auto sleeping apps.

A driver can uninstall or stop any app on an ordinary tablet. To prevent it, use
[company-managed tablets](docs/managed-tablets.md).

What the tablet shows, and how often it sends location off its charger, are set
in OllieFMS for the whole company or for one truck. Points and entries made
without signal are kept on the tablet and sent later, with their own times.

Changes made in the office reach the tablet within seconds while it is on power
or on screen, and within 5 minutes otherwise, or up to 30 when it is on
battery. If your reverse proxy buffers answers, let `/v1/me/changes/stream`
through as you do `/v1/events/stream`.

The tablet shows the company's logo and uses its main color for its main
buttons, lighter or darker where it would be hard to see. Set both in OllieFMS.
A see-through PNG looks best. Every 5 minutes, or up to 30 when it is on
battery, it also reports its battery, whether it has power, its app and Android
versions, and how much it has still to send.

What the tablet sends can't be recorded now and opened later by a quantum
computer, if the proxy in front of your server can do its part:
[check it](https://github.com/olliefms/olliefms-server/blob/main/docs/operations/encryption.md).

While the truck moves, the screen shows only the next stop, and no setting
changes that. Stopped, it shows what other drivers said about the stop, hazards
first. If the GPS is lost for five minutes, a "Parked" button lets the
driver unlock it.

To move a tablet to another truck, retire it in OllieFMS. It then asks for a new
code. What it had not sent by then is dropped.

## Licence

Copyright © 2026 OG Holdings US, Inc. Free software under the
[GNU AGPL, version 3](LICENSE). [TRADEMARKS.md](TRADEMARKS.md) covers the name.
