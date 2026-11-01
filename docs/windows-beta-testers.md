# KVN for Windows — beta tester guide

Thank you for testing KVN. This page is everything you need to install it,
use it, update it and remove it.

## Before you start

- **Windows 10 (version 1803 or later) or Windows 11, 64-bit Intel/AMD.**
  Windows on ARM is not tested yet.
- **Your Windows account must be an administrator.** KVN's background service
  only accepts administrators. On a standard account KVN installs but cannot
  connect.
- **A server from whoever invited you**, as a share link or a `.conf` file.

## Install

1. Run `KVN-<version>.msi`.
2. **"Windows protected your PC"** appears because this beta is not signed
   yet. Click **More info**, then **Run anyway**.
3. Click through the setup: **Next**, **Install**, then **Yes** at the
   Windows prompt. It says "Unknown publisher"; that's expected for the same
   reason.
4. Click **Finish**.

You now have **KVN** in the Start menu and on the desktop. Setup also
installed KVN's background service (`shoesd`), which owns the VPN
connection, so KVN never asks for administrator rights again.

## Use

- Open KVN, add your server with **+** (paste the link, or import the
  `.conf` file), and press the power button.
- **Closing the window keeps KVN running** in the notification area (the
  tray, by the clock). Right-click its icon to open, connect, disconnect or
  quit.
- **Quit while connected** asks whether to disconnect first. If you choose
  to keep the tunnel, the VPN stays up without the app; open KVN again to
  see it or turn it off.
- Opening KVN a second time just brings the open window forward.

## Update

Run the newer `.msi` over the old one; there's no need to uninstall first.
Setup closes KVN if it is open, and **the VPN disconnects during the
update**. Open KVN and connect again afterwards. Your servers are kept.

If setup stops straight away with an error, it found a KVN it was not
allowed to close: one started with "Run as administrator", or one running in
another Windows account on this PC. Quit that KVN (tray icon → Quit) and run
setup again. Nothing was changed.

## Uninstall

**Settings → Apps → Installed apps → KVN → ⋯ → Uninstall.** This removes KVN
and its background service, and puts your network settings back as they
were, even if you were connected.

Your saved servers stay in `%APPDATA%\KVN`, so a reinstall keeps them. Delete
that folder too if you want them gone.

## Reporting a problem

Please include:

- what you did and what you expected;
- the KVN version (Settings → Apps shows it);
- the log file `shoes.log`: in KVN, **Settings → Logs → Share** opens the
  folder it is in (`%APPDATA%\KVN`).

Logs may contain server addresses. Send them to the person who invited you,
not to a public place.
