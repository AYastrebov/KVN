# AmneziaWG config editor

**Date:** 2026-08-27
**Status:** design, approved in chat; not yet implemented

## Goal

Let a user create a WireGuard or AmneziaWG server entry from scratch, and edit
an existing one, through real form fields rather than by pasting a `.conf`.
Cover AmneziaWG 2.0, 3.0 and 3.1.

## Why this does not exist today

`ServerConfig.formProtocolOrNull()` returns `null` for `WireGuardConfig` and
`AmneziaWgConfig`, so `ConfigForm` shows `NotEditableCard` instead of fields.
That `null` is deliberate and correct as things stand: the form serialises
through `FormInput.toShareLink()`, and there is no share-link form of a
WireGuard config to serialise to. Opening one in the form would coerce it to
VLESS on save.

So the missing piece is not a screen. It is a writer.

## What already works, and is not changing

Three things that look like they would need building already exist:

- **Storage.** `SavedConfig.shareLink` holds the raw `[Interface]…` INI text
  for these configs — `parseShareLink` routes on `startsWith("[Interface]")`.
  No new storage layer, no new persisted field, no migration.
- **Navigation.** `Screen.EditConfig(id)` → `EditConfigScreen` → `ConfigForm`
  is wired and works for the URL protocols.
- **Edit safety.** `VpnViewModel.updateConfig` already stops the tunnel when
  the edited config is the live one.

## Approach

Add a parallel WireGuard path rather than extending `FormInput`.

`FormInput` is one flat data class holding every protocol's fields, with
`isComplete()` and `toShareLink()` as `when`s over it. Absorbing ~30 more
fields would make it ~45 fields of which most are meaningless for any given
protocol, and grow both `when`s to match.

Refactoring `FormInput` into a sealed per-protocol hierarchy is the cleaner
end state, but it rewrites three protocols that work today in order to serve a
fourth, which is unrelated refactoring.

The parallel path also records a real distinction that a shared abstraction
would blur: the URL protocols serialise to a share link, WireGuard serialises
to INI. A single `toShareLink()` spanning both would be misnamed.

If the sealed hierarchy earns its keep later, this is a step toward it — each
protocol family already owning its own input type and serialiser.

## Components

### `shared` — `WireGuardConfigWriter.kt` (new)

The only new logic in `shared`, and the load-bearing piece:

```kotlin
fun writeWireGuardConfig(config: ServerConfig): String
```

Accepts `WireGuardConfig` or `AmneziaWgConfig`; throws
`IllegalArgumentException` for anything else. Mirrors
`WireGuardConfigParser.kt`, using the same key spellings from
`amneziawg-tools/src/config.c`.

Two rules govern the output:

1. **Write by omission.** An unset optional field emits no line at all —
   never `Key = `. A blank value is not the same as an absent one to shoes: it
   parses the value and rejects the empty string with
   `invalid CPS chain: empty chain`, which fails the whole config rather than
   that one field. This is the bug fixed in `d7549f6`, and the writer is the
   third place that has to honour the rule, after the parser and
   `ShoesConfigGenerator`.
2. **A plain WireGuard config emits no AmneziaWG keys.** `WireGuardConfig`
   writes `[Interface]`/`[Peer]` only, so a plain entry round-trips as plain
   rather than acquiring an obfuscation block that changes what goes on the
   wire.

Field mapping, `AmneziaWgConfig` → `.conf`:

| Model | `.conf` key | Section | Emitted when |
|---|---|---|---|
| `privateKey` | `PrivateKey` | Interface | always |
| `localAddresses` | `Address` | Interface | always, comma-joined |
| `mtu` | `MTU` | Interface | always |
| `jc`, `jmin`, `jmax`, `s1`–`s4` | `Jc`, `Jmin`, `Jmax`, `S1`–`S4` | Interface | non-zero |
| `h1`–`h4` | `H1`–`H4` | Interface | non-blank |
| `i1`–`i5` | `I1`–`I5` | Interface | non-blank |
| `headerProtectionKey` | `HeaderProtectionKey` | Interface | non-blank |
| `contentPaddingAddition` | `ContentPaddingAddition` | Interface | non-blank |
| `rekeyAfterTime`, `rekeyTimeout`, `rejectAfterTime`, `keepaliveTimeout`, `maxHandshakeAttempts` | same names | Interface | non-blank |
| `randomTrailers`, `disableCookies` | `RandomTrailers`, `DisableCookies` | Interface | `true` only, as `on` |
| `peerPublicKey` | `PublicKey` | Peer | always |
| `presharedKey` | `PresharedKey` | Peer | non-blank |
| `host`, `port` | `Endpoint` (`host:port`) | Peer | always |
| `allowedIps` | `AllowedIPs` | Peer | always, comma-joined |
| `persistentKeepalive` | `PersistentKeepalive` | Peer | non-null and `persistentKeepaliveInterval` unset |
| `persistentKeepaliveInterval` | `PersistentKeepalive` | Peer | non-blank; takes precedence |

`jc`–`s4` are `Int` with a `0` default meaning "off", so zero is written by
omission like the nullable fields. The two 3.1 booleans default to `false` and
are likewise written by omission — a tunnel that sets neither is
byte-identical to one from before 3.1 existed.

`persistentKeepalive` and `persistentKeepaliveInterval` are the scalar and
range forms of one `.conf` key, so exactly one line is emitted; the range wins
when both are set, matching how the parser derives them.

`tag` is **not** written. A WireGuard `.conf` has no name field, and
`parseWireGuardConfig` takes the tag as a parameter that `parseShareLink`
never passes — so an imported config always has `tag == null` and its name
lives in `SavedConfig.displayName`. Editing the name updates `SavedConfig`,
not the `.conf`.

### `sharedUI` — three new files, two edited

**`WireGuardFormModel.kt` (new)** — `WireGuardFormInput` holding the fields as
entered (strings, so a half-typed range is representable), plus:

- `fun ServerConfig.toWireGuardInput(displayName: String): WireGuardFormInput?`
- `fun WireGuardFormInput.validate(): List<FieldError>`
- `fun WireGuardFormInput.toConfText(): String` — builds the config and calls
  `writeWireGuardConfig`

**`WireGuardForm.kt` (new)** — the composable. Separate from `ConfigForm.kt`
(298 lines already) because the sections below are substantial.

**`FormSection.kt` (new)** — a collapsible titled section, used by the
grouping. Lives beside `FormFields.kt`'s existing `FormCard`,
`LabelledDropdown` and `FormField` and follows their conventions.

**`ConfigFormModel.kt` (edited)** — `FormProtocol` gains `WIREGUARD` and
`AMNEZIAWG`; `formProtocolOrNull()` maps the two config types to them.
`FormInput` is untouched.

**`ConfigForm.kt` (edited)** — dispatches to `WireGuardForm` for the two new
protocols, to the existing form otherwise.

Strings for every new label go in
`sharedUI/src/commonMain/composeResources/values/strings.xml`, with the
existing `values-ru`, `values-de` and `values-nl` translations updated to
match.

## Field grouping

35 fields, in five sections. The grouping follows the comment blocks already
in `AmneziaWgConfig` rather than a new one — `S3`/`S4` sit with the 2.0
parameters there, and this keeps model and UI telling the same story.

35 rather than the model's 36 because `persistentKeepalive` and
`persistentKeepaliveInterval` are one `.conf` key and get one field. It takes
either form; the input decides which model field is populated, and the writer
emits the single `PersistentKeepalive` line.

| Section | Fields | Default state |
|---|---|---|
| Identity | name, server address, port | open |
| Keys & peer | private key, peer public key, preshared key, `Address`, `AllowedIPs`, MTU, `PersistentKeepalive` (number or range) | open |
| AmneziaWG 2.0 | `Jc`, `Jmin`, `Jmax`, `S1`–`S4`, `H1`–`H4` | open when any is set, else collapsed |
| AmneziaWG 3.0 | `I1`–`I5`, `HeaderProtectionKey`, `ContentPaddingAddition`, `RekeyAfterTime`, `RekeyTimeout`, `RejectAfterTime`, `KeepaliveTimeout`, `MaxHandshakeAttempts` | open when any is set, else collapsed |
| AmneziaWG 3.1 | `RandomTrailers`, `DisableCookies` | open when either is on, else collapsed |

**Naming hazard to handle explicitly.** A WireGuard `.conf` uses `Address` for
the local tunnel IP and `Endpoint` for the server, while the existing form's
`address_hint` string means the server address. The two must be labelled
distinctly — "Server address" in Identity, "Tunnel address" for
`localAddresses` — or a user will put the wrong value in the wrong box and get
a config that parses cleanly and cannot connect.

**No version selector.** A config *is* 3.1 because it sets those keys. Version
is derived from content, and leaving the AmneziaWG sections empty writes plain
WireGuard. This is what makes "cover plain WireGuard too" fall out with no
mode switch: the same form serves both, and the protocol saved is whichever
the entered fields describe.

## Validation

Two rules must surface as inline field errors, not exceptions:

- **Header protection needs padding.** `AmneziaWgConfig`'s `init` requires
  `S1`–`S4` each ≥ 12 when `headerProtectionKey` is non-blank, and `require`
  throws. The form must check before constructing, or Save crashes.
- **Ranges.** `H1`–`H4` and the five 3.0 timing fields take a number or an
  inclusive `low-high` range. Reject anything else at the field.

Save stays disabled while any error stands. Completeness, mirroring
`FormInput.isComplete()`: name, server address, private key, peer public key
and tunnel address are all required.

## Testing

**Round-trip is the backbone.** `parse(write(parse(x))) == parse(x)` for four
fixtures: plain WireGuard, AmneziaWG 2.0, 3.0, and the real scanned 3.1 peer
config. That last one is the valuable case — it exercises blank `I2`–`I5`,
ranged `H1`–`H4`, a header-protection key with large `S` values, and both 3.1
toggles at once.

Alongside it:

- unset fields emit no line — assert no `= ` with nothing after it, and assert
  the specific keys are absent
- a `WireGuardConfig` round-trips as `WireGuardConfig`, never gaining AWG keys
- zero-valued `Jc`–`S4` and `false` booleans are omitted, not written
- `persistentKeepaliveInterval` wins over `persistentKeepalive`, one line only
- validation rejects header-protection-with-small-S before constructing
- `formProtocolOrNull()` returns the new values, and the existing
  `ConfigFormModelTest` cases still hold

**Engine validation.** Generated `.conf` → `ShoesConfigGenerator` →
`shoes --dry-run`, via the temporary `androidHostTest` dump the project uses
for this, deleted afterwards. This is what catches a config that is
structurally valid Kotlin but not something shoes will load — the failure mode
behind the bug that started this work.

**Device check.** Edit the scanned AmneziaWG server, save, connect, confirm
traffic. The unit suite cannot reach this, and it is the only evidence that
the round-trip preserved something the wire actually depends on.

## Out of scope

- **In-app keypair generation.** Keys are typed or pasted. AmneziaWG
  deployment issues the peer server-side and hands over a whole `.conf`, so
  generation is a convenience for self-hosting rather than part of the editor.
  Revisit separately; it would need X25519 in `commonMain`.
- **A raw `.conf` text mode.** The grouped form is the deliverable. Pasting a
  whole `.conf` already works through the existing import path.
- **Editing NaiveProxy and mieru**, which also return `null` from
  `formProtocolOrNull()`. Same gap, different protocols, not this change.
- **Sharing a WireGuard config back out** as a link or QR. There is no
  standard link form to produce.
