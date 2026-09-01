# Agent brief — AmneziaWG per-connection throughput on Android

Paste the section below to an agent working in the **shoes** repo
(`AYastrebov/shoes`, `mobile` branch). It is written to be self-contained:
everything it needs is either in the brief or in the shoes tree.

---

You are investigating a throughput defect in shoes 0.2.19 on Android. Work in
the shoes repository. **Do not propose a fix before you have reproduced and
measured** — this brief is a report of symptoms and exclusions, not a diagnosis
to implement.

## The symptom

A Pixel 10 on a 345/316 Mbit/s Wi-Fi link, tunnelling through an AmneziaWG 3.1
peer 26 ms away, gets **62 Mbit/s down / 49 Mbit/s up**. The same phone with
the tunnel off gets 117 Mbit/s single-stream to a fast HTTP server (that
server, not the link, was the limit).

The tunnel is not slow in aggregate. Against a Danish mirror — a short leg from
the Danish exit — through the same tunnel, same session:

| streams | throughput |
|---|---|
| 1 | 55.8 – 58.3 Mbit/s |
| 2 | 110.6 Mbit/s |
| 4 | 113.3 Mbit/s (one run reached 147.2) |

**The bottleneck is per connection.** A speedtest reports roughly per-flow
behaviour, which is why the user sees 62 while the tunnel moves ~113.

## Environment

- shoes 0.2.19, Android AAR, `arm64-v8a`, in-process JNI inside a `VpnService`
  (the KVN client). TUN MTU 9000, `device_fd` handed to `shoes_start_with_fd`.
- Peer: AmneziaWG **3.1**, `MTU = 1208`, `Jc=6 Jmin=76 Jmax=236`, `S1..S4=12`,
  `H1..H4` set, an `I1` chain, `HeaderProtectionKey` set, `RandomTrailers = on`,
  `DisableCookies = on`, `AllowedIPs = 0.0.0.0/0`. Endpoint on a Danish VPS.
- RTT phone → endpoint, measured directly outside the tunnel: **26.0 ms** avg
  (`ping`, 0% loss). The client's own through-tunnel ping reports 44 ms.
- Measurement method: `nc` + `dd` on the device (no curl/wget on the image),
  plain-HTTP GETs of large files, 15–20 s per run, throughput from `dd`'s own
  byte and elapsed-time report. Note ICMP is answered locally by the TUN stack,
  so `ping` through the tunnel measures nothing — don't use it.

## What is already ruled out — do not re-derive these

1. **CPU.** Process CPU never exceeded **1.14 of 8 cores**, and that was at
   147 Mbit/s. At the 25 Mbit/s single-flow figure the whole process used 0.55
   cores and the busiest thread, `shoes-smoltcp-d`, used **12.7% of one core**.
   Per-thread sampling came from `/proc/<pid>/task/*/stat`.
2. **A global or shared cap.** Aggregate reaches 113–147 Mbit/s through the
   same tunnel and the same VPS.
3. **The exit VPS.** It carries that same 113–147 Mbit/s aggregate, so it is
   not what holds a single flow to 58.
4. **Build misconfiguration.** `network-extension` is not a default feature and
   `scripts/build-android.sh` passes only `--features control-stats`, so
   `default_remote_rx_window_size()` really does compile to 1 MiB on Android.
   Verified by reading `Cargo.toml` and the build script.
5. **Third-party path quality confounding the result.** Some servers cap the
   tunnel far below its capability (a Hetzner DE path plateaued at ~33 Mbit/s
   for 1, 4 *and* 8 streams). The Danish-mirror numbers above are the ones to
   trust; always confirm a test server can exceed your target rate *directly*
   before drawing conclusions through the tunnel.

## The two problems, which are not the same problem

### A. Download — the 1 MiB receive window is not translating into throughput

Per-flow download scales inversely with distance from the exit, so it is a
`window / RTT` limit rather than a fixed pipeline cap:

| server (from the Danish exit) | per-flow |
|---|---|
| `mirrors.dotsrc.org` (DK) | 55.8 Mbit/s |
| `nbg1-speed.hetzner.com` (DE) | 28.1 Mbit/s |
| `hel1-speed.hetzner.com` (FI) | 26.0 Mbit/s |

But the *effective* window those rates imply is only ~150–210 KiB, against the
1 MiB Android is compiled for. And the flow is not steady: sampling tun0 in
`/proc/net/dev` every 500 ms gave

```
34 46 32 36 33 22 27 30 31 32 35 38 42 38 45 41 30 17 29 29 35 34 36 33 28 29 25 10 17
```

— oscillation between 17 and 46 Mbit/s, the shape of loss-driven congestion
control, where the direct path to the same server is flat at 117.

**Prime suspect, which your own docs already name.**
`default_remote_rx_window_size` records that `Cargo.toml` pins smoltcp to
`assembler-max-segment-count-32`, that a large window puts far more segments in
flight than the assembler can track holes for, and that past 32 holes smoltcp
drops the arriving segment *without even a duplicate ACK*, so recovery waits out
an RTO instead of fast-retransmitting. It then says every measurement behind the
window sizing ran on a clean path, "which is where that does not show", and
ROADMAP.md carries the lossy-path benchmark that would settle it.

This is that path. Treat the hypothesis as unproven but well-motivated.

**First experiment (cheap, decisive):** measure single-flow download on a real
mobile path at 256 KiB, 1 MiB and 4 MiB receive windows. If the *smaller*
window is faster, or if throughput is flat across them, the window is not the
lever and the assembler ceiling (or another loss mechanism) is. If throughput
scales with the window, the loss is elsewhere and the window sizing is sound.

Instrument before you tune. What is missing is visibility: count assembler
rejections, RTO-driven retransmits, and out-of-order arrivals per socket, and
log them at debug. A counter that shows the 32-hole limit being hit converts
this from suspicion to a measurement.

### B. Upload — the 256 KiB send buffer, and why it cannot simply be raised

`256 KiB ÷ 44 ms = 47.7 Mbit/s`; measured 49. This one is arithmetic, and
`buffer_sizing.rs` already documents the same 49 Mbit/s figure and states that
upload "is *not* known to be well-sized".

**Do not just raise `default_remote_tx_window_size`.** The module records that
taking both buffers to 2 MiB dropped upload from 49 to 16.6 Mbit/s, because
smoltcp does not pace and a send buffer larger than the tunnel's queue bursts
into drops that Cubic reads as congestion. The blocker is pacing, not the
constant. Either add pacing on the send path, or establish empirically the
largest buffer that does not collapse on a real path, and say which you did.

## Constraints

- **Memory.** Android's per-connection budget is already 1.4375 MiB against a
  256-connection ceiling (~368 MiB worst case), and the receive window is the
  one buffer that goes fully resident. `MOBILE.md` notes the Android figure is
  extrapolated from macOS RSS, not measured on a device. Any increase needs a
  device RSS measurement, and a `VpnService` that gets low-memory-killed takes
  the tunnel down with it.
- **Do not change the Network Extension budget.** iOS is killed at ~50 MB and
  that path is not what this report is about.
- **The FFI surface must not change.** Downstream pins the AAR and the
  XCFramework to one release; a signature change is a separate, announced piece
  of work.

## Acceptance criteria

1. A written root cause supported by counters or packet-level evidence, not by
   the throughput number alone.
2. Single-flow download on a real mobile path improves materially, or the brief
   is answered with evidence showing why the current figure is the honest
   ceiling for this architecture.
3. Upload improves without reproducing the 49 → 16.6 Mbit/s collapse.
4. No RSS regression beyond the documented Android budget, measured on a device.
5. The lossy-path benchmark ROADMAP.md is missing gets added, so the next
   window change is not made blind again.

## Reproducing without this phone

`docker-amneziawg` (`ghcr.io/ayastrebov/docker-amneziawg`, `AWG_VERSION=3.1`,
kernel-module datapath) on a public host reproduces the peer. The part that
matters and a lab will not give you for free is a path with real loss and
reordering — a clean path is precisely where this defect does not appear. Add
loss/reordering deliberately (`netem`) if you cannot test over Wi-Fi.
