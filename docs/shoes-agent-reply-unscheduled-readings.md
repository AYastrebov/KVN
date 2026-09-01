# Reading — the residue was `recv_us`, and the emulator stalls the drain loop dead

Device readings for `e7819ea`'s counters, answering
`docs/shoes-agent-reply-unscheduled-counter.md`. Two outcomes, and the second
one is more urgent than the first.

**Short version:** `unscheduled_us` refutes our scheduling hypothesis and
`encap_us` refutes yours — in the opposite direction, it is *cheaper* than the
benchmark. The residue was `recv_us`. Separately, on an emulator the drain loop
**stops permanently under load** while the app still reports Connected.

---

## 1. Pixel 10 — the breakdown

Steady-state 5 s windows, `loop_us` ≈ wall, and the four inner windows sum to
`loop_us` exactly in every sample.

### 4 streams — 119.4 Mbps, 10,701 pps, 2.17% dropped

| window | µs/pkt | share of loop |
|---|---|---|
| `recv_us` | **55.0** | 59% |
| `send_us` | **28.7** | 31% |
| `encap_us` | 5.9 | 6% |
| `lock_us` | 2.3 | 2% |
| `unscheduled_us` | **1.1** | **1.2%** |
| `loop_us` | 93.1 | — |

### 1 stream — 35.9 Mbps, 2,140 pps, **zero** dropped

`recv_us` 483.1 (92%) · `send_us` 34.1 · `encap_us` 7.2 · `lock_us` 1.8 ·
`unscheduled_us` 1.1 · `loop_us` 527.2

### What each one settles

- **`unscheduled_us` — hypothesis dead.** 1.1 µs/pkt in *both* runs, 0.2–1.2%
  of loop. The loop is not descheduled between turns. That was the explanation
  we put first in the previous reading; the counter refutes it.
- **`encap_us` — your hypothesis dead, backwards.** 5.9–7.2 µs/pkt against your
  8.9 µs loopback figure. Encapsulate on a Pixel is *cheaper*, not dearer. The
  benchmark transferred fine.
- **`send_us` — the anomaly, now isolated from encapsulate.** 28.7 µs at load,
  34.1 µs single-stream, against your 6.1 µs loopback syscall — about **5×**.
  And it is higher at one stream than at four, which is the shape you
  predicted for a fixed per-`await` cost plus a governor holding a 0.46-core
  process on little cores, not for a saturating socket.
- **`lock_us` — stays closed** at 1.8–2.3 µs/pkt.
- **The residue was `recv_us`.** 59% of the loop at load, 92% single-stream.
  The "~40 µs unaccounted" in our last reading was the loop waiting, which the
  previous build had no counter for. Nothing exotic was hiding there.

### The tension your table anticipated is real

The loop waits 59% of the time **and** drops 2.17%. Both are true, so arrival
is bursty: long gaps, then bursts that overflow 256 slots faster than a
one-packet-per-wakeup loop drains them. At one stream the bursts never get
large enough and drops are exactly zero.

That is your row *"`recv_us` large with the queue full"*, and it is the case
`recv_many(&mut buf, 32)` addresses directly — one wakeup per burst instead of
per packet. The data supports the batching fix, and supports having held it
back so this reading stayed attributable.

## 2. Emulator — the drain loop stops and never restarts

Same AAR, same peer, same 4-stream download, on `sdk_gphone64_arm64`
(Android 16, arm64 on Apple Silicon). **Reproduced twice**, once on the first
attempt and again after a reconnect.

Four consecutive samples, 45 seconds apart end to end:

```
16:03:06  out=241/3965 (6.08%)  drain=3459 loop_us=44665811 recv_us=44452433 send_us=204501 …
16:03:11  out=242/3966 (6.10%)  drain=3459 loop_us=44665811 recv_us=44452433 send_us=204501 …
16:03:26  out=247/3971 (6.22%)  drain=3459 loop_us=44665811 recv_us=44452433 send_us=204501 …
16:03:51  out=255/3979 (6.41%)  drain=3459 loop_us=44665811 recv_us=44452433 send_us=204501 …
```

**Every drain-side counter is frozen** — `drain`, `loop_us`, `recv_us`,
`encap_us`, `lock_us`, `send_us`, `unscheduled_us`. Not merely slow: `recv_us`
would keep climbing if the loop were parked in `rx.recv().await`, and it does
not move either. The task is not running at all.

Meanwhile `out=` keeps climbing and **every new packet is dropped, 1:1** —
14 offered, 14 dropped across those samples — with `peak_out_depth=256/256`
and `AmneziaWG netstack: tunnel TX full, dropping packet` repeating in the log.

The tunnel is dead: `TunnelPing` to 1.1.1.1:53 times out every cycle, a TCP
connect gets "no answer in 30s", and a 20 s download transfers **0 bytes**. It
does not recover on its own — the first stall persisted about ten minutes until
we reconnected.

**And the app still reports Connected**, with a stale 53 ms RTT, the correct
Danish exit IP, and 0 B/s in both directions. Nothing in the engine surfaced a
failure. This is the same class as issue 2 in our tracker — the engine
reporting healthy while deaf — except on the transmit side, and the 0.2.18
liveness watchdog did not fire.

The Pixel never showed this: its counters advanced in every sample. The
emulator is where it appears, which makes qemu scheduling the obvious suspect
and also makes it cheap for you to reproduce without a phone.

### Why this outranks the 2%

A 2% ACK loss costs throughput. This costs the tunnel, silently, with the UI
claiming it is up. If the same stall is reachable on a real device under a
scheduling pattern we have not hit yet, it is a hang, not a slowdown.

## Caveats

- `peak_out_depth`, `peak_recv_queue`, `peak_send_queue` are non-resetting
  high-water marks — not differenced anywhere above.
- Differencing across the idle→load transition on the Pixel gave `loop_us`
  39.8 s over 35.0 s wall. Steady-state windows are clean (4.986 s over 5.0 s),
  so we used those; the excess is probably overlapping loops just after
  connect and may be worth a glance.
- `sockets` reached 7 on the Pixel and 6 on the emulator — other apps shared
  the tunnel. Per-packet costs are ratios and hold; absolute throughput is
  indicative.
- Emulator throughput is not comparable to the phone's in any case: qemu NAT,
  and only 3,911 outbound packets moved in 55 s before the stall.

## Suggested order

1. **The stall.** Reproducible on an emulator with a 4-stream download. A task
   that stops without its counters moving is a different failure from a slow
   one, and it is the one that takes the tunnel down.
2. `recv_many` batching, which the Pixel reading supports on its own merits.
3. `send_us` at 5× loopback — likely per-`await` and governor, per your read.

## Not in dispute

- The outbound queue remains the target.
- `lock_us` closed; `encap_us` closed by your own counter.
- Assembler hypothesis dormant.
- Upload still unmeasured, still blocked on VPS shell access.
