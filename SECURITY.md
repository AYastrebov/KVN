# Security

## Reporting a vulnerability

Please report it privately, not in a public issue: open the repository's
**Security** tab and choose **Report a vulnerability**.

Include the KVN version (Settings → App version), the platform, and the steps
to reproduce it. Leave out real credentials: a share link, a `.conf` file and
the raw log all contain them.

## What counts

Anything that breaks what KVN promises, in particular:

- traffic or DNS leaving outside the tunnel while KVN says it is connected;
- another app on the device learning the exit address or the server through
  KVN, or any listener KVN opens;
- saved servers or keys readable by another app or user;
- the desktop service (`shoesd`) accepting a command from someone who should
  not control it, or being used to gain privileges;
- a secret that survives in a problem report.

Known limits are in the README, under
[What KVN does and does not hide](README.md#what-kvn-does-and-does-not-hide),
and in the [roadmap](ROADMAP.md).

Problems in the engine can be reported here too; say so if you know that is
where they are.

## Supported versions

KVN is in alpha. Fixes go into the latest version only.
