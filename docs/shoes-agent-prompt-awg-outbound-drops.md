# Agent brief 2 — the outbound queue drops ACKs under load

Follow-up to `docs/shoes-agent-prompt-awg-throughput.md`. That brief asked
where the loss came from. The instrumentation you added in `ab0371a` answered
it on a real device, and the answer changes the target: **the loss is ours, and
it is on the outbound queue.** Paste the section below to an agent in the shoes
repo.

---

You are fixing a throughput defect in shoes on Android. Your own instrumentation
(`ab0371a`, `AmneziaWG path:` line) has already located it. Do not re-run the
window-sizing investigation — it is closed, see "Ruled out" below.

## What the counters said

Pixel 10, Android 17, AmneziaWG 3.1 peer 26 ms away, AAR built from `ab0371a`
(CI run 33508291008). Counters zeroed by reconnecting the tunnel, idle baseline
taken immediately before the run:

```
idle  : in=0/251     (0.00%)  out=0/260      (0.00%)  peak_recv_queue=2095    peak_send_queue=40788
load  : in=704/181877 (0.39%) out=6947/130842 (5.31%) peak_recv_queue=977520  peak_send_queue=40788
```

That load line is one 4-stream HTTP download from a Danish mirror at
**84.8 Mbps**, 0.81 cores. Reading the 5-second deltas rather than the
cumulative share, the worst window dropped **5094 outbound packets out of
46560 — 10.9%**.

Three conclusions follow, and the second and third close doors:

1. **We drop outbound packets under load: 5.3% cumulative, ~11% at peak.**
   On a download the outbound direction is almost entirely ACKs. Dropping one
   ACK in ten makes the remote sender retransmit and collapse its congestion
   window, which is exactly the symptom the first brief reported — a single
   flow oscillating 17→46 Mbps where the direct path is a flat 117.
2. **The receive window is not the lever.** `peak_recv_queue=977520` is 93% of
   the 1 MiB Android compiles in. The window is nearly full, not unused, so the
   reader is behind and a larger window would buffer more without moving more.
   Do not raise it.
3. **The send buffer is not the lever either**, at least for download:
   `peak_send_queue=40788` is 16% of its 256 KiB.

## Where it happens

- `src/amneziawg/netstack.rs:380` — `self.ip_to_tunnel.try_send(packet)`, the
  drop site your commit instrumented.
- `src/amneziawg/tunnel.rs:381` — the channel behind it,
  `mpsc::channel::<Vec<u8>>(256)`. **256 packets deep.**
- `src/amneziawg/tunnel.rs:441` — `encapsulate_loop(tunn, udp, ip_to_tunnel_rx, …)`,
  the consumer that encapsulates and writes to the UDP socket.

So the stack produces packets faster than `encapsulate_loop` drains them, the
256-slot queue fills, and `try_send` discards. At 84.8 Mbps the process used
0.81 of 8 cores, so the drain is not starved of CPU — find out what it is
waiting on before changing any number.

## The question to answer first

**Why can't `encapsulate_loop` keep up at ~85 Mbps while the process is at
0.8 cores?** Candidates worth separating, in the order they are cheap to test:

- One packet per `send`/`sendto` syscall, serialised, with no batching.
- The loop awaiting something per packet (a lock, the tunnel state, a timer)
  that serialises it against the receive path.
- Trailer/obfuscation work done inline on the drain path.
- The queue simply being too shallow to absorb a burst that the loop would
  otherwise clear.

Measure which before you fix. A deeper queue papers over a slow drain and
raises latency; a faster drain fixes both.

## Design point worth weighing

Discarding is defensible for a link — the inner TCP retransmits, as your commit
message says. But this queue does not carry only data: on a download it carries
**the ACKs that keep the remote sender's window open**, and those are the packets
whose loss costs the most. Dropping the tail of a bulk stream and dropping an
ACK are not equivalent, and the current code cannot tell them apart. Whether the
answer is backpressure instead of discard, a deeper queue, a faster drain, or
not discarding pure-ACK segments, is yours to determine — but treat "dropping is
right for a link" as the thing being re-examined, not as settled.

## Ruled out — do not redo

- CPU: 0.5–1.14 cores of 8 across every run.
- The receive window (point 2 above).
- The 256 KiB send buffer, for download (point 3).
- Build configuration: `network-extension` is not a default feature and
  `build-android.sh` passes only `--features control-stats`, so the 1 MiB window
  really is compiled in.
- The exit VPS: it carries 113–147 Mbps in aggregate through the same tunnel.

## Acceptance criteria

1. `out=` drop share stays at or near zero through a sustained 4-stream
   download at ≥85 Mbps, shown by the same counters from a reset baseline.
2. Single-flow download improves, or evidence shows what still limits it.
3. `peak_recv_queue` falls well below the window — if the reader keeps up, the
   queue should not sit at 93%.
4. No added latency for interactive traffic if the fix involves a deeper queue;
   say what you measured.
5. Upload is still unmeasured (see caveat) — do not claim it fixed without a
   measurement.

## Caveats on this data

- Per-flow throughput in this session was noisy (2.8, 16.3, 33.2 Mbps single
  stream where the stock build measured 55.8), because other apps shared the
  tunnel — `sockets=` reached 10. The **drop ratios** are the trustworthy part;
  they come from a reset baseline. Treat absolute per-flow numbers as indicative.
- Upload was not exercised: these are download tests, so `peak_send_queue`
  says nothing about the 49 Mbit/s upload figure. It needs a fast plain-HTTP
  upload endpoint, which we did not have.
- The counters are cumulative and never reset within a tunnel session. Read
  deltas between samples, or reconnect to zero them, as was done here.
