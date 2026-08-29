# Form editors for NaiveProxy, mieru — and an honest Hysteria2 form

**Date:** 2026-08-29
**Status:** design, approved in chat; not yet implemented

## Goal

Every protocol KVN supports becomes editable through form fields. Two are not
today: NaiveProxy and mieru show `NotEditableCard` instead of a form. And one
that *is* editable lies about it: the Hysteria2 form silently drops
`portHopping` and `verify` on save. This change adds the two missing editors
and makes the Hysteria2 form carry what its config carries.

## Current state

`formProtocolOrNull()` returns `null` for `NaiveProxyConfig` and
`MieruConfig`, so `ConfigForm` refuses to open them. That refusal is the
mechanism that stops the form from rewriting a config it cannot represent —
the missing piece is representation, not navigation or storage. Both
protocols already parse from share links (`naive+https://`, `mierus://`) into
`SavedConfig.shareLink`, and `Screen.EditConfig` is wired.

The Hysteria2 gap is worse because it is invisible. `Hysteria2Config` models
`portHopping` and `verify`; `ConfigFormState` seeds neither, and
`FormInput.toShareLink()` writes a single-port link with no `insecure=1`.
Editing *any* field of a port-hopping or self-signed-server config strips
those settings on save. That breaks `formProtocolOrNull()`'s documented
contract — "null when the form would lose fields by opening it" — from the
other side: it returns `HYSTERIA2` for a config the form then loses fields
of.

## Approach

Extend `FormInput`, the existing flat share-link form model.

The AmneziaWG editor (spec of 2026-08-27) went the other way — a parallel
`WireGuardFormInput` — for two reasons that do not apply here: ~35 fields
that would have swamped the flat model, and INI serialisation that
`toShareLink()` could not honestly be named for. NaiveProxy and mieru are
share-link protocols with two to four fields each, and Hysteria2 already
lives in `FormInput`. Three new `FormInput` fields and two enum entries
follow the pattern the file already has.

A sealed per-protocol hierarchy remains the cleaner end state and remains not
worth it: it rewrites five working protocols to admit two trivial ones.

## Components

### `shared` — `percentEncode` (new, in `ShareLinkParser.kt`)

```kotlin
fun percentEncode(s: String): String
```

The inverse of `percentDecode`, needed because the new links carry
`username:password@` userinfo: a password containing `:`, `@` or `#` written
raw produces a link the parser mis-splits. Public, not internal — its caller
is `FormInput.toShareLink()` in `sharedUI`, a different module.

`percentDecode` is deliberately byte-naive: it decodes each `%XX` to one char
and maps `+` to space, with no UTF-8 grouping. The encoder must be its exact
inverse, no more: encode only the ASCII characters that break link structure
(`%`, `:`, `@`, `#`, `?`, `&`, `=`, `+`, `/`, space — space as `%20`), pass
everything else through verbatim. Encoding non-ASCII as UTF-8 `%XX` sequences
would *not* round-trip through this decoder; leaving it raw does.

This also fixes a latent Hysteria2 bug in passing: `parseHysteria2Url`
percent-decodes the password, but the writer never encoded it, so a password
containing `@` already failed to round-trip. The Hysteria2, NaiveProxy and
mieru userinfo all go through `percentEncode` now.

No other `shared` change. Parsers, config models, storage and navigation are
untouched.

### `sharedUI` — `ConfigFormModel.kt`

**`FormProtocol`** gains:

```kotlin
NAIVEPROXY("NaiveProxy", DEFAULT_TLS_PORT),
MIERU("mieru", DEFAULT_TLS_PORT),
```

NaiveProxy genuinely runs on HTTPS, so 443 is the right default. mieru has no
conventional port; 443 is only a seed the user overwrites, and any other
number would be equally arbitrary.

**`formProtocolOrNull()` becomes `formProtocol()`**, non-null. With these two
mapped, every `ServerConfig` variant has a form — the null case is dead. The
`when` stays exhaustive, so a future protocol is forced to pick a form at
compile time. `ConfigForm`'s not-editable check becomes
`initial != null && initialConfig == null`, which is what `NotEditableCard`
is really for: removed-protocol links (VMess, Trojan) and unparseable ones,
where `configOrNull()` returns null. Its KDoc is rewritten to say so.

**`FormInput`** gains three fields:

```kotlin
val username: String = "",     // NaiveProxy and mieru; both are user:password protocols
val portHopping: String = "",  // Hysteria2 multi-port spec, e.g. "20000-50000"
val insecure: Boolean = false, // Hysteria2: skip certificate verification (verify = !insecure)
```

**`isComplete()`** gains:

- `NAIVEPROXY`, `MIERU` → `username.isNotBlank() && password.isNotBlank()`
  (they share `password` with Hysteria2, as `ssPassword` precedent allows —
  one protocol is shown at a time)
- `HYSTERIA2` additionally requires
  `portHopping.isBlank() || isValidPortSpec(portHopping)` — an invalid spec
  would throw in `Hysteria2Config.init` downstream, or be rejected by shoes
  at config load, which on a phone is a tunnel that never starts

**`toShareLink()`** gains two branches and amends one:

| Protocol | Link written |
|---|---|
| NaiveProxy | `naive+https://user:pass@host:port#tag` |
| mieru | `mierus://user:pass@host?port=N&protocol=TCP#tag` |
| Hysteria2 | authority becomes `host:portHopping` when hopping is set; `insecure=1` joins the query when verify is off |

Details each branch must honour:

- **NaiveProxy has no SNI field.** `parseNaiveProxyUrl` always sets
  `sni = host`, and the link grammar has nowhere to carry a divergent value.
  The parser is the only constructor of `NaiveProxyConfig` in practice, so
  nothing is lost.
- **mieru's port goes in the query, not the authority.** `parseMieruUrl`
  requires repeated `port`/`protocol` parameters paired by position and
  rejects an authority port; the writer emits exactly one TCP pair. The
  local-tuning parameters a foreign link may carry (`multiplexing`,
  `handshake-mode`, `mtu`, `traffic-pattern`) were already dropped at parse,
  so the form loses nothing the model still had.
- **Hysteria2's `port` field is dead when hopping is set** — upstream
  semantics, already documented on `Hysteria2Config.portHopping`. The
  authority carries the spec; re-parsing derives `port` as the spec's first
  value, which is also what the port box shows on next edit.
- Userinfo (and the Hysteria2 password) go through `percentEncode`. Tags keep
  the existing convention: `#` stripped, written raw.

### `sharedUI` — `ConfigFormState.kt`

Seeds the new fields when editing:

- `username` from `NaiveProxyConfig` / `MieruConfig`
- `password` from those two as well (extending the existing
  `hysteria2?.password` chain)
- `portHopping` from `Hysteria2Config.portHopping.orEmpty()`
- `insecure` from `!Hysteria2Config.verify`

`toInput()` passes them through.

### `sharedUI` — `ConfigForm.kt`

- `CredentialField` (the box beside the port): password for both new
  protocols, `secret = true`.
- `NaiveProxyFields`: a username field. Supporting text names HTTP Basic
  Auth, so the user knows which credential pair their provider means.
- `MieruFields`: a username field. Supporting text carries the clock-skew
  warning — the key derives from password, username and the clock rounded to
  two minutes, so more than ~4 minutes of skew means no connection at all.
  This is the support question the protocol generates; the form is the right
  place to pre-empt it.
- `Hysteria2Fields` gains:
  - a port-hopping text field, supporting text saying it replaces the single
    port and that iOS requires a literal IP address with it (Android resolves
    the hostname first; iOS rejects the config up front). Not a validation
    error — hostname-plus-hopping works on Android.
  - a "Verify server certificate" switch, default on, mapped to
    `insecure = !checked`. Off is for self-signed test servers only, and the
    supporting text says so.

Strings for every new label go in
`sharedUI/src/commonMain/composeResources/values/strings.xml`, with
`values-ru`, `values-de` and `values-nl` updated to match.

## Deliberate exceptions to "no field loss"

Documented in the `formProtocol()` KDoc rather than fixed, both VLESS:

- **`fingerprint` (`fp`)** is parsed-only and never reaches shoes (rustls has
  no uTLS equivalent). Editing rewrites the link without it. Preserving an
  inert field would mean a hidden pass-through in the form for a value that
  changes nothing KVN does.
- **Non-vision `flow` values.** The vision switch writes `xtls-rprx-vision`
  or nothing; vision is the only flow shoes honours, so an exotic flow was
  already ignored at config generation.

Everything else round-trips: after this change, opening any parseable saved
config in the form and pressing Save without edits produces a link that
parses back to an equal `ServerConfig` (modulo the two fields above).

## Validation

- Hysteria2 port hopping: `isValidPortSpec` at `isComplete()` level — Save
  stays disabled on an invalid spec. No other new field has an invalid state
  beyond blankness; blankness is handled by `isComplete()`.
- No new throwing paths: `Hysteria2Config.init`'s `require` on the port spec
  is unreachable from the form because `isComplete()` checks the same
  predicate first.

## Testing

All in the existing test files' style, `kotlin.test`.

**`shared` — `ShareLinkParserTest` (or a small `PercentEncodeTest`):**

- `percentDecode(percentEncode(s)) == s` for a hostile string covering every
  encoded character (`p@ss:w%rd#1+x/y`, with a space)
- non-ASCII passes through unencoded and survives the round-trip

**`sharedUI` — `ConfigFormModelTest`:**

- NaiveProxy round-trip: `FormInput` → link → `parseShareLink` →
  `NaiveProxyConfig` with the same username, password, host, port, tag —
  including a password containing `:` and `@`
- mieru round-trip likewise, asserting the written link satisfies the
  parser's paired `port`/`protocol` grammar
- Hysteria2 with `portHopping` and `insecure` round-trips — the bug this
  fixes; assert `portHopping` and `verify == false` survive, and that the
  authority carries the spec
- Hysteria2 without hopping still writes a plain single-port authority
- completeness: both new protocols require username and password; an invalid
  port-hopping spec makes Hysteria2 incomplete
- `formProtocol()` mapping for the two new types; the existing
  `protocolsTheFormCannotExpressRefuseToMap` test is retired with the null
  case it asserts (its comment explains the VLESS-coercion hazard, which the
  exhaustive `when` now prevents at compile time)

**Manual device check.** Create a mieru entry by form, connect, confirm
traffic (mieru's clock-derived key makes it the protocol where a wrong field
presents as "unreachable"). Edit a Hysteria2 port-hopping config, change only
the name, save, re-open — the hopping spec is still there.

## Out of scope

- **Preserving VLESS `fp` / exotic `flow`** — see the exceptions section.
- **A NaiveProxy SNI field** — the link cannot carry one.
- **mieru multi-endpoint editing** — the model keeps one TCP endpoint by
  design; the parser already picks it from multi-endpoint links.
- **Hysteria2 bandwidth/Brutal options** — shoes rejects them; nothing to
  edit.
- **Sealed `FormInput` refactor** — still the eventual shape, still not this
  change.
