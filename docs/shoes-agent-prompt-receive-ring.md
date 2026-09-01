# Brief 3 — instrument the receive-side ring

The outbound queue is understood. This is the other half, and it is the one
that explains the number we started from: a single connection caps at ~30–58
Mbps on a link that carries 345.

**This is not the next thing to fix.** The emulator drain-loop stall
(`docs/shoes-agent-reply-unscheduled-readings.md` §2) outranks it — that one
kills the tunnel while the UI reports Connected. This is the next thing to
*measure*.

---

## Why the receive path, and not something else

Everything upstream of it is eliminated, by measurement rather than argument:

- **Not the receive window.** `peak_recv_queue` sits at **93–100% of the 1 MiB**
  Android compiles in. The window is nearly full, not unused. Enlarging it
  buffers more without moving more.
- **Not our outbound drops.** This is the finding that redirected us. At
  **single stream there are zero outbound drops** — confirmed on both `58f84d1`
  and `e7819ea` — and throughput is still only 35.9 Mbps. The 2–5% ACK loss is
  an aggregate-load phenomenon; it costs the aggregate, not the flow. We
  previously attributed the single-flow ceiling to it, and that was wrong.
- **Not CPU, the VPS, the assembler, encapsulation, the lock, or scheduling.**
  Covered in the earlier briefs; `unscheduled_us` 1.1 µs/pkt and `encap_us`
  *below* your 8.9 µs benchmark closed the last two.

What remains: per-flow download scales inversely with distance from the exit
(55.8 Mbps to Denmark, 28.1 Nuremberg, 26.0 Helsinki) — a `window/RTT` shape —
while the window it would be dividing is 93% occupied. A full receive buffer
with a flow well under its window means **the reader is behind**, and the
reader is the chain you named:

> smoltcp's 1 MiB receive buffer drains into the *same* 32 KiB ring, gated on
> `!ctrl.recv_buf.is_full()`, and the async reader drains that ring onward.

## The code under question

- `netstack.rs:152` — `TCP_PIPE_BUF = default_local_buffer_size()`, **32 KiB on
  Android**.
- `netstack.rs:474` — `recv_buf: RingBuffer::new(vec![0u8; TCP_PIPE_BUF])`.
- `netstack.rs:584` — the enqueue, in the netstack loop:
  ```rust
  if socket.can_recv() && !ctrl.recv_buf.is_full() {
      let _ = socket.recv(|data| {
          let n = ctrl.recv_buf.enqueue_slice(data);
          (n, ())
      });
      if let Some(w) = ctrl.recv_waker.take() { w.wake(); }
  }
  ```
  Two ways to stall here, and they look identical from outside: the guard
  skips the whole block when the ring is full, and `enqueue_slice` takes only
  what fits, leaving the rest in smoltcp — which is what keeps `peak_recv_queue`
  at 93%.
- `netstack.rs:754` — the drain, in `poll_read`: one `dequeue_slice` into the
  caller's unfilled buffer, then `notify_waiters()`, then `Poll::Ready`. One
  poll, one dequeue, bounded by the caller's buffer.

Per-connection download is therefore bounded by
`min(ring space freed per loop iteration × iterations/s, reader buffer × polls/s)`,
and neither term is currently observable.

## The assumption that is on trial

`buffer_sizing.rs` justifies the 32 KiB local buffers this way:

> Nothing there spans a network round trip. When such a buffer fills, the
> reader is a scheduling quantum away, so it only has to cover jitter — a few
> tens of kilobytes is generous, and more is memory spent on nothing.

That is sound *if* the reader really is a scheduling quantum away. On the
receive path the reader is an async task that must be woken, take the lock,
copy out, and hand onward to the TUN-side stack — and `send_us` on this device
already showed one per-`await` cost running ~5× its loopback figure. The
premise deserves a counter, not an assumption.

## What we would want counted

Shape, not prescription — you have designed these better than we would.

- **`rx_ring_full`** — iterations where `socket.can_recv()` was true but the
  guard skipped because the ring was full. **The headline.** Non-zero under
  load is the reader being behind, stated directly.
- **`rx_partial`** — enqueues where `enqueue_slice` took less than `data.len()`.
  The softer form of the same thing, and the one that leaves data in smoltcp.
- **`rx_enqueue_bytes` / `rx_enqueue_calls`** — mean bytes moved per enqueue.
  Far below 32 KiB means many small moves and per-iteration overhead dominating.
- **`peak_rx_ring`** — high-water occupancy of `recv_buf`. Pinned at 32 KiB
  alongside `rx_ring_full` is conclusive.
- **`rx_wait_us`** — time between `notify_waiters()` and the `poll_read` that
  actually dequeues. Separates "the reader is not woken promptly" from "the
  reader is woken and the next stage is slow".
- **`netstack_iters`** — loop iterations per second, so the two terms of the
  bound above can be computed rather than inferred.

Cumulative like the rest, please, and disjoint where they are timing windows.
We difference them; we do not difference the high-water marks.

## How we would read it

| reading | conclusion |
|---|---|
| `rx_ring_full` high, `peak_rx_ring` pinned at 32 KiB | the ring is the bottleneck — reader cannot keep it drained |
| `rx_ring_full` high but `rx_wait_us` small | the reader is woken promptly and the **next stage** (TUN side) is slow |
| `rx_ring_full` high and `rx_wait_us` large | wakeup latency — the same per-`await` cost `send_us` already shows |
| `rx_ring_full` ≈ 0 while `peak_recv_queue` stays 93% | the ring is **not** the constraint; smoltcp is not handing data over for another reason, and the question moves back inside smoltcp |
| `rx_enqueue_bytes/call` ≪ 32 KiB with high `netstack_iters` | many small moves; per-iteration overhead, and batching applies here as on the send side |

The fourth row is the one that would send us back to the drawing board, which
is why it is worth having: this brief's premise is falsifiable.

## Please do not resize the ring first

Raising `TCP_PIPE_BUF` would very likely move the number, and would tell us
nothing about which of the five readings above was true — the same trap the
receive *window* set, where 1 MiB looked like the fix until the counter showed
it 93% full. Measure, then size. If the answer is wakeup latency, a bigger ring
buys throughput at the cost of latency and memory on every connection, against
a 256-connection ceiling that Android already budgets at 1.4375 MiB each.

## What would close this

1. A per-connection download on a real device where the counters name which of
   the five rows holds.
2. If it is the ring or the reader: a fix whose effect is visible in the same
   counters, not only in throughput.
3. `peak_recv_queue` falling well below the window afterwards. If the reader
   keeps up, smoltcp's buffer should not sit at 93%.

## Test conditions that reproduce it

Pixel 10, AmneziaWG 3.1 peer 26 ms away, single-stream plain-HTTP download from
a mirror close to the exit (`mirrors.dotsrc.org`, Denmark). Single stream
matters: at four streams the outbound drops confound the picture, and at one
stream they are exactly zero, so the receive path is isolated.

Expect ~35–58 Mbps and `peak_recv_queue` at 93%+ of 1 MiB. The emulator also
reproduces the shape, but see the stall caveat above — under multi-stream load
there the drain loop dies outright, so keep emulator runs single-stream until
that is fixed.

## Still open elsewhere

- **The emulator stall** — higher priority than this brief.
- **Upload** — unmeasured, blocked on VPS shell access, and its own 32 KiB
  ring (`ctrl.send_buf`, `netstack.rs:471`) is the mirror of this one. Whatever
  is learned here probably applies there, but it is a separate measurement.
