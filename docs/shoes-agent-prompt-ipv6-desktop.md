# Brief — `shoesd` carries IPv6

`shoesd` installs `::/1` and `8000::/1` as reject routes for the life of a
session and refuses an IPv6 address in `Start.exclude` and `Start.dns`. That
was v1's leak guard: fail v6 fast so Happy Eyeballs falls back to v4. This
brief asks the daemon to carry v6 instead, on Linux and macOS, and to say so
in `Hello`, so a client can choose its config shape per session. Windows
keeps the rejects until wintun can take a v6 address, and simply does not
advertise the capability.

Read first: `src/bin/shoesd/host/plan.rs` (`tunnel_routes`,
`exclusion_routes`, `apply`, `revert`), `src/bin/shoesd/supervisor.rs`
(`device_policy`, `DeviceOverride`), `src/bin/shoesd/service.rs`
(`capabilities`, `refuse_ipv6`), the three `host/<os>/` arms, and
`AGENTS.md`. Per AGENTS.md this is larger than a bug fix, so it starts with a
spec and a plan before code.

KVN's side is designed in
`docs/superpowers/specs/2026-10-24-desktop-ipv6-design.md` in the KVN repo;
this brief is what that design says it will consume. Everything the earlier
daemon briefs decided still stands unless this one says otherwise.

---

## What already works, read at `v0.8.0`

- **The netstack forwards v6.** `stack_common.rs` registers `::1/0` and a v6
  default route on the smoltcp interface and parses `Ipv6Packet`s. Nothing
  there changes.
- **Every route arm handles both families.** Linux's `ip` infers the family
  from the literal; macOS's arm picks `-inet6`; Windows fills `AF_INET6`
  rows. `Via::Interface` exists on all three.
- **`capabilities` is a repeated string** clients ignore unknown values of,
  and the Linux arm already contributes a host-probed `dns-backend:` entry.
  Adding `ipv6` costs no protocol change.

What is missing is a v6 address on the device, interface routes where the
rejects are, the two refusals, and the word in `Hello`.

## The work

1. **A ULA on the tunnel device, from the host arm.** `fd00:6b76:6e00::2/64`
   (`kvn` in hex, so a capture names its owner). Linux: `ip -6 addr add …
   dev <name>` after the device is up, through the same `Ip` wrapper
   `routes.rs` uses. macOS: `ifconfig utunN inet6 fd00:6b76:6e00::2
   prefixlen 64` through the arm's existing `ifconfig` path (it already
   chooses `-inet6`). Not through `TunConfig`, which stays v4 and
   platform-neutral: this address is host policy, like the routes, and it is
   recorded in `AppliedState` and removed on revert like them. The address
   exists so the kernel accepts the routes and selects a v6 source;
   nothing listens on it.

2. **`tunnel_routes`: `::/1` and `8000::/1` via the interface** where the arm
   set the address, the rejects where it did not (Windows). Same shape as
   v4 and for the same reasons the function's KDoc gives: more specific than
   the physical default, so it survives for exclusions and a crash. Update
   that KDoc — its "v1 does not carry IPv6" paragraph becomes history.

3. **`refuse_ipv6`:** keep it for `exclude` (a v6 exclusion needs a v6
   default gateway `default_gateway()` does not read; say so in the error),
   drop it for `dns` where the capability is set (a v6 resolver is now
   reachable through the tunnel). Where the capability is not set, both
   refusals stay as they are.

4. **`capabilities` gains `"ipv6"`** exactly when this host arm will set the
   address — decided once at startup like the DNS backend, never per
   `Hello`.

5. **Tests.** `tunnel_routes` both ways; `apply` installs the address before
   the routes and `revert` removes it after them (a route on a device whose
   address is gone is already gone — `delete_route`'s not-there-is-success
   rule applies); `recover()` after a simulated crash undoes a recorded
   address; the capability matches the arm; `Start` with a v6 `dns` entry is
   accepted and with a v6 `exclude` still refused, each with the message a
   client shows.

6. **Release assets** as today, with `CHANGELOG.md` saying which platforms
   carry v6 and which do not, and the `docs/MACOS.md` / Linux notes updated.

## What this brief does not ask for

- A v6 proxy address (`exclude`). It needs `default_gateway()` to read the
  v6 table too and a v6 host route; worth doing, separately.
- Windows. The wintun configuration path cannot express an IPv6 address
  (`src/tun/mod.rs:276`); until it can, Windows keeps the rejects and does
  not advertise `ipv6`. The client needs no branch for it.
- Any change to `TunConfig`, the FFI, or the mobile builds.

## How KVN will verify it

On the Linux host that ran the first live session: `Hello` lists `ipv6`;
`ip -6 route show` has the two halves on `shoesd` and no `unreachable`
entries; `ip -6 addr show dev shoesd` has the ULA; `curl -6
https://api6.ipify.org` exits through the VPS's v6 address with the tunnel
up and the home address with it down; after stop both route tables are
byte-identical to before; `kill -9` leaves no v6 route behind, since they
went with the device. macOS is not available to KVN; the arm's own tests
carry it.
