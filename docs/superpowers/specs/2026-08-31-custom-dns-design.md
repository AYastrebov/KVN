# Custom DNS resolver (Plain / DoT / DoH)

**Date:** 2026-08-31
**Status:** design, approved in chat; not yet implemented

## Goal

The DNS dropdown offers Cloudflare, Google, Quad9 and System. It gains one
**Custom** entry: a single user-defined resolver — plain UDP, DNS-over-TLS,
or DNS-over-HTTPS — entered as structured fields, persisted globally, and
carried to both platforms the same way the presets are. One custom slot, not
a list: someone who runs their own resolver has exactly one, and a managed
list can be added later without changing this model.

## What the setting really controls (honesty constraints)

Two facts shape the UI text and the validation; both come from how shoes
works, not from this change:

1. **shoes' own lookups use the encrypted transport; device apps do not.**
   The platform advertises one resolver IP into the tunnel (Android
   `addDnsServer`, iOS `dns-servers.txt` → `NEDNSSettings`); apps send plain
   :53 queries to it and shoes forwards them through the tunnel unchanged.
   The DoT/DoH upgrade applies to the hostnames shoes itself resolves (the
   proxy or WireGuard endpoint, since shoes 0.2.18). The custom IP is
   advertised as-is, so a resolver that does not also answer plain :53
   leaves apps without DNS — the supporting text says so. The end state
   where shoes intercepts TUN :53 and answers it via the configured `dns:`
   group is an upstream ask, recorded, not built here.
2. **The resolver address must be an IP literal.** shoes rejects a hostname
   DNS URL without `bootstrap_url` at config load in TUN mode (0.2.18's
   validation rule — the leak guard KVN asked for). The form enforces IP
   up front; the TLS certificate name is a separate optional field.

## Data model (`shared`)

```kotlin
sealed interface DnsChoice {
    data class Preset(val provider: DnsProvider) : DnsChoice

    @Serializable
    data class Custom(
        val type: CustomDnsType,      // PLAIN, DOT, DOH
        val ip: String,               // IP literal, v4 or v6
        val port: Int? = null,        // null → 53 / 853 / 443 by type
        val tlsName: String? = null,  // DoT/DoH server_name; null → cert must match the IP
        val dohPath: String = "/dns-query",
    ) : DnsChoice
}

enum class CustomDnsType { PLAIN, DOT, DOH }
```

`DnsProvider` stays exactly as it is — the preset table. `Custom` derives
two values, in `shared` so both platforms and the generator share one
definition:

- **shoes URL:** `udp://ip:port`, `tls://ip:port`,
  `https://ip:port<dohPath>`. The port is always written — the type's
  default (53/853/443) when the field is blank — so the emitted URL never
  depends on shoes' scheme-default behaviour. IPv6 literals are bracketed
  in the URL.
- **advertised IP:** `ip`, with no secondary (the presets keep theirs).

DNS-over-HTTP/3 (`h3://`) is out of scope — shoes supports it, but the
type selector stays at the three transports users actually configure.

## Config generation (`shared`)

`ShoesConfigGenerator.generate` takes `DnsChoice` instead of `DnsProvider`
(the old overload can delegate during the change; nothing outside KVN calls
it). `appendDnsConfig` emits:

- `Preset(System)` → nothing, as today.
- `Preset(other)` → the provider's `dohUrl`, unchanged.
- `Custom` → the derived URL; plus `server_name: "<tlsName>"` when set on a
  DoT/DoH entry — a documented `DnsServerSpec` field, needed when the
  certificate is not issued to the IP (e.g. 9.9.9.9 with
  `dns.quad9.net`). `ip_strategy` and `timeout_secs` stay as the block
  writes them today.

## Persistence and hand-off

- **`ConfigSnapshot`** keeps `dnsProvider: String` (preset name, or the
  literal `"Custom"`) and gains `customDns: String? = null` — the
  kotlinx-serialization JSON of `DnsChoice.Custom`. Old snapshots
  deserialize unchanged (new field defaults null). `"Custom"` with a null
  or unparseable blob falls back to `System`.
- **`VpnViewModel`** holds `dnsChoice: StateFlow<DnsChoice>`; the dropdown
  writes presets or the custom value through it. `VpnController.start`
  takes `DnsChoice`.
- **Android:** `AndroidVpnController` puts one new intent extra beside
  `EXTRA_DNS_PROVIDER` — `EXTRA_DNS_CUSTOM`, the same JSON — and
  `KVNVpnService` reconstructs the choice (`"Custom"` + blob → `Custom`,
  else the enum lookup it does today). `addDnsServer` advertises the
  choice's IP. The restart-on-network-change path reuses the stored choice
  like it reuses the URL.
- **iOS:** no new plumbing — `IosVpnController` already derives the
  comma-joined advertised IPs and hands the generator the DNS setting; both
  take the values from `DnsChoice`.

## UI (`sharedUI`, bottom sheet)

`DnsProviderSelector` becomes a `DnsChoice` selector. The dropdown lists
the four presets plus **Custom**. Selecting Custom reveals inline fields
under the dropdown, in the sheet:

- type selector: Plain / DoT / DoH (`LabelledDropdown`, like the forms)
- IP address; supporting text: must be an IP, and the device's own queries
  use plain DNS on port 53 against it — the encrypted transport covers the
  app's tunnel lookups
- port, numeric, hint shows the type's default (53/853/443)
- TLS hostname (DoT/DoH only); supporting text: needed when the
  certificate is not issued to the IP
- path (DoH only), default `/dns-query`

An incomplete or invalid custom entry does not half-apply: the previous
valid selection stays active until the custom fields validate, the same
completeness-gating idiom the config forms use (no inline error
components). Strings land in `values/strings.xml` + `values-ru`, `-de`,
`-nl`.

## Validation (form model, commonMain)

- `ip`: `isIpLiteral` (exists in `shared`)
- `port`: blank or 1–65535
- `dohPath`: starts with `/`
- `tlsName`: free text, optional (a wrong name fails TLS verification at
  connect, which shoes reports; the form cannot know the server's cert)

## Testing

Unit, in the existing suites' style:

- URL derivation per type: defaults, explicit ports, IPv6 bracketing,
  DoH path
- generator YAML: custom DoT emits `tls://…` + `server_name`; plain custom
  emits `udp://…` and no `server_name`; `System` emits no block
- `Custom` JSON round-trips through `ConfigSnapshot` (and the same blob
  shape through the intent extra's serializer); an old snapshot without
  `customDns` still loads; `"Custom"` with a null blob falls back to System
- validation edges: hostname in the IP field, port 0/65536, path without
  `/`
- completeness gating: invalid custom keeps the previous choice

Manual, emulator: select Custom DoT `9.9.9.9` with TLS name
`dns.quad9.net`, connect, confirm the generated YAML carries
`tls://9.9.9.9` + `server_name: "dns.quad9.net"` and the tunnel resolves.

## Out of scope

- Multiple named custom resolvers (the model leaves room; the UI decision
  is deferred until wanted).
- `h3://` DoH3.
- shoes-side TUN :53 interception through the `dns:` group — the follow-up
  upstream ask that would make app traffic use the custom transport too.
- Per-server DNS selection; the setting stays global.
