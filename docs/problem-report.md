# The problem report

A problem report is plain English text that KVN builds on the device from the
engine log, redacts, and shows to the user, who copies it and posts it where
the developers read, such as a public chat. KVN sends nothing by itself.

The report is on the Report screen: Settings, then Logs, then
**Problem report**. Copy puts exactly the shown text on the clipboard.

## The short report

```
KVN problem report
App: KVN 0.9.5 (412)
Platform: Android 16 (API 36), Google Pixel 9
Engine: shoes 0.9.5
Protocol: VLESS · REALITY
DNS: Cloudflare
Created: 2026-11-09T14:40:12

Log, last 2 lines:
[2026-11-09T14:31:58.120 WARN shoes::tun] Failed to connect to <ip-1>:443: TCP connect to <server-1>:443 timed out after 10s
[2026-11-09T14:32:08.431 WARN shoes::tun] Failed to connect to <ip-2>:443: TCP connect to <server-1>:443 timed out after 10s
```

- The header is the app version, the platform line, the pinned shoes release,
  the selected config's protocol label (`none` without a config, `unknown`
  for a link that no longer parses), the DNS provider's name (`Custom` for a
  custom resolver), and the device's local time without a zone. The platform
  line is the OS version with the device model on Android, the machine
  identifier on iOS, and the CPU architecture on desktop.
- The header holds no name the user gave a config or a device, no address,
  and no identifier of the install. It is not redacted, because it is built
  from those facts alone.
- The log part is as many of the newest lines of the current log segment as
  fit. The whole text is at most 3,500 characters, so it fits one Telegram
  message, and it ends on a whole line. An empty log gives `Log: empty`.
- The report reads whole lines only (`DiagnosticsLog.lastLines`, the newest
  16 KiB): a line cut in the middle may hold half a value, which the redactor
  would not know. A newest line that does not fit, in the read or in the
  report, is named and not cut:
  `Log: the newest line is too long for the short report`.
- The report is built when the user opens the screen, and `ReportViewModel`
  holds it. What the user reads is what Copy takes: the report does not
  follow the live log, and a redraw of the screen, such as after a change of
  theme or language, shows the same report.
- Copy says "Report copied" only when the clipboard took the text, and
  "Could not copy" when it refused.

## What the redactor replaces

The redactor (`Redactor` in `shared`, package `com.github.kvn.diagnostics`)
takes text and the saved configs and returns text. It works in two steps.

First, the values KVN knows, longest first:

| Placeholder | Replaces |
|---|---|
| `<link-N>` | a saved share link or `.conf` text as a whole, also one that no longer parses |
| `<server-N>` | a server host |
| `<sni-N>` | an SNI |
| `<uuid-N>` | a VLESS UUID |
| `<user-N>` | a username |
| `<secret-N>` | a password, a key, a REALITY short ID, a certificate pin, a camouflage secret, a Phobos key, an AmneziaWG `I1` to `I5` packet |
| `<group-N>`, `<path-N>` | an OpenConnect group and path, and the path of a custom DoH resolver unless it is `/dns-query` |
| `<addr-N>` | the address a WireGuard or AmneziaWG server assigned to the tunnel |
| `<net-N>` | a home network |
| `<dns-N>` | the address and the TLS name of a custom resolver |

A host, an SNI, or an address is replaced in any letter case, and only where
it stands as a whole name: `api.example.com` is not the saved `example.com`,
and the second step takes it as a hostname of its own. Every other value is
replaced exactly as written, wherever it stands.

Second, what reads as a value KVN cannot know:

| Placeholder | Replaces |
|---|---|
| `<ip-N>` | an IPv4 or IPv6 address: with a port, in brackets, in a CIDR, in a list, inside `Some(…)` |
| `<host-N>` | a hostname with at least one dot: with a port, quoted, with a trailing dot, inside a URL |
| `<uuid-N>` | a UUID |
| `<secret-N>` | any run of 22 or more characters of the base64 alphabets (`A-Z a-z 0-9 + / _ -`), a hex run of 16 or more, a quoted hex run of 8 or more, a colon-separated fingerprint |
| `<home>` | the home directory in a path: `/Users/name`, `/home/name`, `C:\Users\name` |

Placeholders are numbered per kind in order of first appearance, and one
value keeps one placeholder through one report, so a reader can follow
`<ip-2>` across lines. The numbers mean nothing across two reports.

These stay readable, because a failure is hard to read without them:

- the time, the level, and the module path of an engine line;
- ports, prefix lengths, durations, error words, and OS error numbers;
- source file names with their line numbers, when they are part of a path
  (`src/tun/mod.rs:630`), and the path in front of them, however long;
- loopback addresses, `0.0.0.0`, and `::`;
- the tunnel's own addresses (`10.0.0.1`, `10.0.0.2`, `fd00::2`), which are
  the same on every install;
- the addresses of the built-in DNS presets.

shoes prints an IPv6 destination as `address:port` without brackets. A last
group of digits behind what is already a whole address is read as that port:
it stays, and the address keeps one placeholder whatever the port. In its own
brackets or in front of a prefix length the run is the address alone; the
bracket that closes a list does not count. A bare address that ends in a
group of digits, such as `2001:db8::1:5`, is read the same way and shows its
last group as `<ip-1>:5`, because nothing in the text tells the two apart.
For the same reason an address the port was read off is never taken for a
readable one: `fd00::2:1234` becomes `<ip-1>:1234`, while `fd00::2` and
`[fd00::2]:1234` stay.

## What the redactor guarantees

- No value from the table of known values appears in the report in the form
  KVN saved it or hands it to the engine, if it is four characters or longer.
- No IPv4 address, IPv6 address, dotted hostname, or UUID appears, in the
  forms listed above, except the addresses listed as readable.
- No run of 22 or more base64 characters appears, whatever it looks like,
  except the path of a source location.
- Where two rules disagree, the redactor removes. A file name that reads as a
  hostname may become a placeholder; an address never stays.
- If the report cannot be prepared, the screen says so and Copy is off. There
  is no unredacted fallback. A config store that cannot be read counts: the
  report reads it with `ConfigStore.loadOrThrow`, because without the saved
  values the redactor would let them through.

Adding a protocol to `ServerConfig` does not compile until `KnownValue.kt`
lists which of its fields are secret.

## What the redactor does not guarantee

Read the text before posting it. The redactor cannot catch:

- A saved value shorter than four characters. It is not replaced by value,
  because replacing `a` or `/` everywhere would destroy the text. A
  three-character password or group survives unless a pattern happens to
  match it.
- A value KVN no longer has. The redactor knows the configs saved when the
  report is built. A password or username of a config that was deleted or
  edited since the log line was written is unknown to it.
- A name without a dot that is not saved, such as `nas` or `router`.
- A value in another spelling: percent-encoded, base64-encoded, or an IPv6
  address the engine prints in a different notation than the saved one. The
  address is still replaced, as `<ip-N>`.
- A key shorter than 22 characters that no config holds.
- Free text, such as a login banner a server sends, an e-mail address before
  its `@`, or a person's name.
- The parts of a link that no longer parses. The link is replaced as a whole;
  its host and keys are caught only by the patterns.

The redactor also removes more than it must:

- A Kotlin class name such as `java.lang.IllegalStateException`, a bare file
  name such as `shoes.log`, and the app's own package name in a path read as
  hostnames. Stack frames therefore lose their names for now.
- A version with four parts reads as an address.
- An identifier or a directory path of 22 characters or more without a space
  or a dot reads as a key, such as the error name `NoCipherSuitesInCommon`,
  because a key need not look random.

The Logs screen itself shows the log as it is, and its Share action still
sends the unredacted files.

## Tests and the corpus

`shared/src/commonTest/.../diagnostics` holds the redactor's tests:
`RedactionFixtures.kt` has one saved config of each config type with the
values a report must not show, and `RedactorPatternsTest` has one line per
line shape shoes writes at info level and above, each with the exact text
that must come out. A test here states what must go and what must stay: a
redactor that returns an empty string passes every "no secret survives"
check.

When a log shows a line shape the corpus lacks, add the line to
`RedactorPatternsTest` before changing a rule.
