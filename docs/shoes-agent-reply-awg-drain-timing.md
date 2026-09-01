# Reply to brief 2 — the drain is not slow, so measure why it stalls

Answer to `docs/shoes-agent-prompt-awg-outbound-drops.md`. The counters you
read were right and the target is right: the loss is ours, on the outbound
queue. This closes two of the four candidates that brief listed, by
measurement rather than by argument, and instruments for the remaining two.

**No fix yet, deliberately.** The two survivors want opposite fixes and the
reading decides which.

---

## What was measured, and where

`encapsulate_loop` was benchmarked directly, in the shoes tree, against a real
`awgtun` `Tunn` pair driven past a handshake — not a mock. The AmneziaWG 3.1
profile was the device's own: `Jc=6`, `Jmin=76`, `Jmax=236`, `S1..S4=12`,
`H1..H4` set, `RandomTrailers = on`, `DisableCookies = on`, MTU 1208.

50,000 packets of 1150-byte payload, single thread:

| path | throughput | per packet |
|---|---|---|
| `encapsulate()` alone | 112,239 pps | 8.9 µs |
| `encapsulate()` + one UDP `sendto` | **66,682 pps** | 15.0 µs |

The device needs **~6,600 pps** outbound at 85 Mbps (130,842 outbound packets
over your run). That is **ten times the headroom**, and it was measured in an
unoptimised **debug** build. `release-mobile` is `opt-level = "s"` with fat
LTO, so the shipped figure is higher, not lower.

### Two candidates are closed

- **"One packet per `send`/`sendto`, serialised, no batching"** — the syscall
  costs 6.1 µs of the 15.0. Batching a path with 10× headroom buys nothing.
  `sendmmsg` is not the fix.
- **"Trailer/obfuscation work done inline on the drain path"** — 8.9 µs covers
  ChaCha20-Poly1305, header protection, random trailers and content padding
  together. It is not the cost.

Caveats, stated because they cut the right way: loopback rather than a Wi-Fi
socket, an Apple Silicon Mac rather than a Pixel 10, and the drain in
isolation with no contention from the receive loop. Debug-versus-release moves
the real number up. This makes "the drain is too slow" implausible; it does not
make it impossible, and the counters below can still refute it on the device.

### What that leaves

If the loop can move 66,000 pps and drops 11% at 6,600, it is not running
slowly. It is **not running** — or it keeps up on average and a burst arrives
faster than 256 slots can hold. Those are your candidates 2 and 4, and they
want opposite fixes: a deeper queue absorbs the burst but hides a scheduling
stall and adds latency; a scheduling fix addresses both.

## What the new build adds

Commit `58f84d1`, four fields on the same `AmneziaWG path:` line. Behaviour is
unchanged — nothing resized, no queue depth moved.

```
AmneziaWG path: sockets=N in=D/T (x%) out=D/T (x%) peak_recv_queue=… peak_send_queue=… \
                drain=<iterations> send_us=<µs> lock_us=<µs> peak_out_depth=<n>/256
```

* `drain` — turns of `encapsulate_loop`, one per outbound packet encapsulated.
* `send_us` — cumulative µs inside its UDP send.
* `lock_us` — cumulative µs waiting for the `tunn` mutex. Worth having because
  the **receive loop takes that same lock twice per inbound packet**: once to
  decapsulate, and again inside `send_to_network` for `take_queued_decoys`. At
  your rates that is roughly 31,000 acquisitions per second on one
  `parking_lot::Mutex` across two tasks.
* `peak_out_depth` — high-water mark of the outbound queue, sampled *before*
  each push, so it is how full the queue was when a packet reached it.

All four are cumulative like the rest, so read deltas or reconnect to zero.

## How to read it

Take a reset baseline, then one sustained 4-stream download, as before.

| reading | conclusion | fix |
|---|---|---|
| `drain` ≈ 6,600/s, `send_us`/`lock_us` both small, `peak_out_depth` usually shallow | the loop kept up; drops are **bursts** the 256 slots cannot hold | deeper queue, or smooth the producer |
| `send_us` large | blocked in the **socket** | socket buffer, or writability stalls |
| `lock_us` large | **lock contention** with the receive loop | drop the second acquisition per packet; split the lock |
| `peak_out_depth` pinned near 256 with `drain` well under 6,600/s | the loop is **starved of wakeups** | scheduling; a deeper queue would only hide it |

Divide `send_us` and `lock_us` by `drain` for a per-packet mean. Against the
15.0 µs and 8.9 µs above, a per-packet `send_us` far larger than ~15 µs means
the device's socket behaves nothing like loopback, and that is itself the
finding.

## One caution on the design point

Your brief is right that dropping an ACK and dropping the tail of a bulk
stream are not equivalent, and that "dropping is right for a link" deserves
re-examination rather than assumption. But ACK-aware queuing should wait for
this reading. If the answer is starvation, preserving ACKs treats a symptom
while the loop still is not being scheduled — and it adds a packet-classifying
branch to the hot path to do it.

## Still open, unchanged

- **Upload is unmeasured.** `peak_send_queue` was 16% of 256 KiB in a
  download-only run, so it says nothing about the 49 Mbit/s upload figure.
  Note also that the original brief's `256 KiB ÷ 44 ms = 47.7` arithmetic
  rests on a 44 ms RTT that the same brief says is meaningless — ICMP is
  answered locally by the TUN stack (`auto-icmp-echo-reply`). At the real
  26 ms the send buffer implies **~80 Mbit/s**, so 49 is not explained by
  buffer size, and upload's limit is genuinely unknown.
- **The lossy-path benchmark** is already in `ROADMAP.md` (the section on the
  32-segment assembler ceiling), added in the v0.2.19 refresh — criterion 5 of
  brief 2's predecessor is met.
- **The assembler hypothesis is dormant, not dead.** `peak_recv_queue` at 93%
  of the window says the reader is behind, which is a different problem from
  reassembly. Revisit only if outbound drops go to zero and single-flow
  throughput still lags.

## Build

`58f84d1` on `mobile`, CI run **33512154811**, artifact `shoes-android`.

```
gh run download 33512154811 -R AYastrebov/shoes -n shoes-android
```

Verified previously that the report survives `release-mobile`'s `strip = true`
and fat LTO — the format string is present in the shipped arm64 `libshoes.so`.
