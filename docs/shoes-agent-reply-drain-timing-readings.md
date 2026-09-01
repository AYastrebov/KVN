# Reading — the loop is 4% short, and `send_us` is 2–3× your benchmark

Device readings for `58f84d1`'s four counters, answering
`docs/shoes-agent-reply-awg-drain-timing.md`. Pixel 10, Android 17, the same
AmneziaWG 3.1 peer, counters zeroed by reconnecting.

**Short version:** `lock_us` is closed. The loop is neither slow nor starved —
it runs at 96% of the offered rate, and the 4% it misses *is* the drop rate.
`send_us` is the dominant measured cost at 2–3× your loopback figure, but it
does not by itself account for the shortfall.

---

## The runs

Deltas between the sample before the run and the last sample during it, not
cumulative shares.

### 4 streams — 125.6 Mbps, 1.02 cores, 25 s

| counter | delta | rate / per packet |
|---|---|---|
| `drain` | 285,252 | **11,410 /s** |
| outbound offered | 297,122 | **11,885 /s** |
| `out` drops | 11,869 | **4.0%** |
| `send_us` | 8.97 s | **31.4 µs/pkt** — 36% of wall |
| `lock_us` | 0.80 s | 2.8 µs/pkt — 3.2% of wall |
| `peak_out_depth` | — | **256/256** |
| `in` drops | 747 / 333,152 | 0.22% |

### 1 stream — 30.6 Mbps, 0.42 cores, ~30 s

| counter | delta | rate / per packet |
|---|---|---|
| `drain` | 62,208 | 2,074 /s |
| outbound offered | 62,208 | 2,074 /s |
| `out` drops | **0** | **0.00%** |
| `send_us` | 2.75 s | **44.3 µs/pkt** |
| `lock_us` | 0.15 s | 2.5 µs/pkt |

`drain` and offered are *identical* at one stream — 62,208 both — and nothing
was dropped. Drops are strictly a high-rate phenomenon here.

## What each counter settles

**`lock_us` — closed.** 2.5–2.8 µs/pkt, 3.2% of wall time. The double
acquisition per inbound packet is real and is not the constraint. Splitting the
lock would buy ~3%.

**`drain` — not starved.** 11,410/s against 11,885/s offered is **96%**. Your
row 4 expects `drain` "well under" the required rate; it is marginally under.
And the arithmetic closes exactly: the deficit is ~475/s, the drops are ~506/s.
**The drops are the shortfall, packet for packet** — not a burst the queue
failed to absorb.

**`send_us` — your row 2, and the largest measured cost.** 31.4 µs/pkt under
load, 44.3 µs single-stream, against 15.0 µs on loopback. By the criterion you
set — a per-packet `send_us` far above ~15 µs means the device socket behaves
nothing like loopback, and that is itself the finding — this is it. It consumes
36% of wall time at load.

**`peak_out_depth` — pinned at 256/256.** Zero slack for jitter.

## The part that does not close

`send_us` is the biggest cost but it does not explain the deficit. At 11,885
pps the budget is **84 µs/packet**. Measured `send_us + lock_us` is **34 µs**.
Adding your 8.9 µs `encapsulate()` benchmark leaves roughly **40 µs/packet
unaccounted** — the loop should clear the offered rate with room to spare, and
instead lands 4% short with the queue permanently full.

So one of these is true, and the counters as they stand cannot separate them:

- the loop is not scheduled for all the time it could use (it spent ~49% of a
  thread's worth of measured work while achieving 11,410/s);
- per-packet cost on the device is materially higher than benchmark plus
  `send_us` implies — i.e. `encapsulate()` on a Pixel is not 8.9 µs;
- time is going somewhere neither counter covers, between dequeue and the
  send call.

A `loop_us` spanning one whole iteration — dequeue to end of send — would
close this in one run: compare it against `send_us` and the remainder is
whatever is not the socket. That is the measurement we would ask for next.

## Reading it against your table

Row 2 (`send_us` large → blocked in the socket) is the closest, and the socket
figure is genuinely anomalous. But row 4's picture — queue pinned, loop behind
— is also present, while its stated signature (`drain` well under required) is
not. The honest verdict is **row 2 with an unexplained scheduling residue**,
and we would not fix on this reading alone: a deeper queue would absorb a 4%
deficit and hide whichever of the three above is true.

Worth noting the throughput improved on this build: 125.6 Mbps at 4 streams
against 84.8 previously, with drops at 4.0% against 5.3%. Nothing was resized,
so treat that as path variance, not an effect.

## Caveats

- `peak_out_depth` and `peak_recv_queue` are cumulative maxima that do not
  reset within a session. The 256/256 and 1,047,696 on the single-stream lines
  are carry-over from the 4-stream run, not that run's own peaks. Only
  `drain`, `send_us`, `lock_us` and the drop counters are safe to difference.
- `sockets=8` during the load run — other apps shared the tunnel. Drop ratios
  and per-packet costs are ratios and hold; absolute throughput is indicative.
- `peak_send_queue` stayed at 1,755–2,328 bytes throughout. Download-only, so
  it still says nothing about upload.

## Upload harness — blocked on VPS access, not on method

Your sink design is right and removes the third-party problem. It needs a shell
on the Danish exit to run `socat`/`nc` bound to the wg address, which this
side does not have. Handing the two commands to whoever administers the VPS is
the whole remaining step.

Noted for when it runs: `peak_send_queue` samples smoltcp's 256 KiB buffer, not
the 32 KiB `ctrl.send_buf` ring in front of it (`netstack.rs:471`), so a figure
well short of 262144 points at the ring and the loop's iteration rate rather
than at the network. Your arithmetic that the ring should not bind at these
rates is noted and will be checked second, not skipped.
