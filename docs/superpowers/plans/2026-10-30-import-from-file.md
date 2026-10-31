# Import from file — plan

**Date:** 2026-10-30
**Branches:** `feat/import-conf-file` (phase 1, merged as #49);
`feat/amnezia-vpn-key` (phase 5)
**Why now:** a tester on a Honor 30 (no Google services) could not add an
AmneziaWG 3.1 server by `vpn://` link, pasted config or QR, and asked for
`.conf` file import. QR on phones without Google services is out of scope
for now.

## Goal

The Add screen's *Import from file* takes the files people are actually
handed for every protocol KVN supports, and turns each into one or more saved
servers. Nothing in a file can make KVN open a listener or change its routing:
only the outbound server parameters are read.

## What files exist, per protocol

Checked against each project's docs on 2026-10-30 where marked ✓; the rest
from what the clients write, to confirm with a real file before the parser.

| Protocol | Files people get | KVN reads today |
|---|---|---|
| VLESS + REALITY | text file of `vless://` links; base64 subscription; Xray client JSON (`outbounds[]`, `protocol: vless`); sing-box JSON (`outbounds[]`, `type: vless`); Clash/Mihomo YAML (`proxies:`) | one link |
| Hysteria2 | `hy2://` link; official client YAML ✓ (`server`, `auth`, `tls.sni`/`insecure`/`pinSHA256`, `obfs.type: salamander` + `obfs.salamander.password`; `server` may itself be a `hysteria2://` URI); sing-box; Clash | one link |
| Shadowsocks 2022 | `ss://` link; SIP008 JSON ✓ (`version: 1`, `servers[]` of `id`, `remarks`, `server`, `server_port`, `password`, `method`, `plugin`); `ss-local` `config.json`; sing-box; Clash | one link |
| NaiveProxy | naive `config.json` ✓ (`listen`, `proxy: https://user:pass@host[:port]`, `quic://` too, comma-separated chains) | one link |
| mieru | mieru client JSON ✓ (`profiles[]` → `user.name`/`password`, `servers[]` → `ipAddress`/`domainName`, `portBindings[]` of `port` or `portRange` + `protocol`; `activeProfile`) | one link |
| WireGuard | `.conf` INI | yes |
| AmneziaWG 2.0 / 3.x | `.conf` INI; Amnezia JSON export; Amnezia `vpn://` key (base64 of zlib-compressed JSON) | INI, JSON; not `vpn://` |

## Design

### One entry point in `shared`

```kotlin
data class ConfigFileImport(
    val configs: List<ServerConfig>,   // in file order
    val skipped: List<Skipped>,        // what was seen and not taken, and why
)
data class Skipped(val label: String, val reason: String)

fun parseConfigFile(text: String, fileName: String?): ConfigFileImport
```

It lives beside `parseShareLink` in `com.github.kvn.engine`, platform-free,
so Android, desktop and later iOS share it. `parseShareLink` stays the
single-config path for paste, QR and deep links.

### Recognising the format — by content, never by extension

In this order, first match wins:

1. Strip a UTF-8 byte-order mark.
2. **INI**: the first line that is not blank or a `#`/`;` comment is
   `[Interface]`.
3. **JSON** (starts with `{` or `[`), classified by shape:
   - Amnezia export (`"type": "awg"` …) — existing parser;
   - SIP008: `version` + `servers[]` with `server_port`;
   - ss-local: top-level `server`, `server_port`, `method`, `password`;
   - naive: top-level `proxy` string;
   - mieru: `profiles[]` with `user` and `servers`;
   - Hysteria2 client JSON: top-level `server` + `auth`;
   - sing-box: `outbounds[]` entries with `type`;
   - Xray: `outbounds[]` entries with `protocol` + `settings`.
4. **YAML** (phase 4): Clash/Mihomo `proxies:`; Hysteria2 client YAML.
5. **Base64 subscription**: the whole text decodes (standard or URL-safe)
   to lines of share links.
6. **Share links**: every non-blank line through `parseShareLink`.

Anything else: one `Skipped` saying the format is not recognised.

### Safety rules for multi-entry configs

- From Xray, sing-box and Clash files read **only outbounds/proxies**.
  `inbounds`, `route`/`routing`, `dns`, `log`, `experimental` are ignored,
  never translated — KVN's own config generation stays the only source of
  listeners, rules and DNS (AGENTS.md security rules).
- Outbounds that are not a server (`direct`, `block`, `dns`, `selector`,
  `urltest`, `freedom`, `blackhole`, …) are dropped silently.
- VMess and Trojan entries become `Skipped` with the existing
  `REMOVED_SCHEMES` reason; other unsupported types with "not supported".
- A field KVN's model cannot hold (e.g. a sing-box transport KVN does not
  support) makes that entry `Skipped` with the field named — never a
  half-imported server that cannot connect.
- mieru `portRange` bindings: KVN's model holds one port; take the first
  `port`/start of the first range of the right protocol, and say so in a
  test. naive proxy chains (`a,b`) are skipped.

### Limits

- Read at most **1 MiB** (today 64 KiB): subscriptions and full client
  configs outgrow 64 KiB; nothing legitimate needs more.
- At most **200** entries per file; past that, one `Skipped` for the rest.

### UI

- One config: as today — saved, back to the list.
- Several: all added, then a snackbar *"Added N servers"* plus *"M skipped"*
  with a *Details* action listing each `Skipped` label and reason.
- None: the first `Skipped` reason as today's error snackbar.
- Duplicates go through the existing `findSameServer` check and count as
  skipped ("already added").
- Display name: the entry's own name (tag, `remarks`, `profileName`, sing-box
  `tag`, Clash `name`); for a single unnamed entry, the file name (phase 1).
- Strings in all four locales.

### Opening files from other apps (Android)

A `VIEW`/`SEND` intent for files shared from Telegram or a file manager. To
decide: registering `text/plain` and `application/json` makes KVN offer to
open every text file; registering only `application/octet-stream` misses
many. Proposal: `SEND` (share sheet) for `text/*`, `application/json`,
`application/octet-stream` — the share sheet is opt-in per action, so it does
not hijack *Open*.

## Phases

1. **Single config per file** — done on the branch: Android picker
   (`OpenDocument`), desktop `FileDialog` (`.conf`/`.json`/`.txt`), iOS hidden;
   BOM stripped; file name as the fallback server name; tests pass, iOS
   compiles. Ship in the next tester build.
2. **Text formats**: several links per file, base64 subscriptions, INI after
   comments, `ConfigFileImport` + the N-added/M-skipped UI, 1 MiB limit,
   Android share-sheet target. No new dependency.
3. **JSON client configs**: SIP008, ss-local, naive, mieru, Hysteria2 JSON,
   sing-box, Xray — all through `kotlinx.serialization` `JsonElement`. No new
   dependency.
4. **YAML**: Clash/Mihomo `proxies:` and the Hysteria2 client YAML. Needs a
   YAML parser — a new dependency.
5. **Amnezia `vpn://`** (file, paste, QR and deep link): base64 → zlib
   (Qt's `qCompress` = 4-byte length + zlib stream) → JSON → the AWG config
   inside. zlib through `java.util.zip` on Android/desktop and `platform.zlib`
   on iOS — no dependency. Written on `feat/amnezia-vpn-key`; see *Phase 5
   notes* below.
6. **iOS picker**: `UIDocumentPickerViewController` — needs Xcode to build
   and a device to try.

## Tests (each phase)

- One fixture per format, **fake keys only**, asserting every field mapped.
- A file with only inbounds, only `direct`/`block`, or only VMess/Trojan
  imports nothing and says why.
- A Clash/sing-box file mixing supported and unsupported entries imports
  exactly the supported ones, in order.
- Limits: 1 MiB + 1 byte is refused; entry 201 is reported skipped.
- BOM, CRLF line endings, trailing blank lines.
- `:shared:allTests` and `:sharedUI:build` (iOS targets), both gates.

## Not verified by tests alone

- The Android and desktop pickers themselves need a run on a device and on
  each desktop OS; the parser tests cannot reach them.
- Real exports from Amnezia, 3x-ui, Hiddify, v2rayN/v2rayNG, NekoBox,
  Clash Verge and the Hysteria2 client: collect one of each (fake or
  throwaway server) before phases 3–4 are called done.

## Decisions (2026-10-30)

- Phase 1 ships now, ahead of the rest.
- Amnezia `vpn://` comes right after phase 1 (phase 5 above, done second).
- Several servers per file — subscriptions, multi-outbound sing-box/Xray,
  Clash, SIP008 with more than one server — is **deferred** to a later
  subscriptions feature. Until then a file must hold exactly one server; a
  file with more is refused with a message saying so, never imported in part.
  The multi-entry UI and the 200-entry limit above wait for that feature.
- Android: the share sheet (`SEND`) only, not *Open* (`VIEW`).
- YAML (phase 4) later, after phases 2–3.

Order from here: 1 (ship) → 5 (`vpn://`) → 2 (single-server text formats,
share sheet, 1 MiB) → 3 (single-server JSON client configs) → 4 (YAML) and
subscriptions, each when asked for.

## Phase 5 notes (2026-10-31)

Format, from the Amnezia client's `importController.cpp` (`dev`):
`vpn://` + base64url without padding of `qCompress(json)`; the client also
takes the JSON base64-encoded without compression. The JSON is the client's
server record: `containers[]` of `{container, <protocol>: {last_config, …}}`,
`defaultContainer`, `description`, `hostName`, `dns1`/`dns2`. AmneziaWG
(`amnezia-awg`, `amnezia-awg2`) sits under `awg`, WireGuard under
`wireguard`; `last_config` is a string of JSON whose `config` is the whole
client `.conf`, which the INI parser reads (its `DNS = $PRIMARY_DNS` line is
ignored, as KVN ignores `DNS`).

Taken from awg-manager (`~/VibeProjects/awg-manager`), which reads the same
keys: a `#name` fragment after the payload names the server; Amnezia Premium
and other API keys (`api_config`, `auth_data`, `api_key`/`api_endpoint`) are
refused, since they hold an account rather than a server (decided
2026-10-31); base64 is read in
either alphabet with or without padding; a malformed inner config fails the
key rather than importing a weaker server.

Added beyond that: the declared length is checked before inflating, and
inflation stops at 1 MiB, so a small key cannot expand without bound; the
server JSON pasted or opened as a file (starting with `{`) is read too.

Where KVN differs from awg-manager: the `.conf` the Premium portal gives
*is* imported (decided 2026-10-31). It starts with a `# VPN Key: vpn://…`
comment naming the subscription; awg-manager refuses any text containing
`vpn://`, KVN skips comments ahead of `[Interface]` — pulled forward from
phase 2 — and reads the server below them. The key in the comment is not
read.

Not in phase 5:
- Xray containers (`amnezia-xray`, and awg-manager's `vpn://` of a bare Xray
  client JSON): they need the Xray outbound reader from phase 3, after which
  they are a small addition. Refused for now, naming the containers found.
- Amnezia's multi-part QR codes (`parseQrCodeChunk`): a binary chunked
  format, not a `vpn://` string. Not verified what Amnezia's *Share → QR*
  shows for an AmneziaWG server.
