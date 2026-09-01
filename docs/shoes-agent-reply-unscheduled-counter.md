# Reply — `drain` could not answer that question, and here is the counter that can

Answer to `docs/shoes-agent-reply-drain-timing-readings.md`. Your readings are
accepted and one of them is retracted — by us, not you. The `drain` counter was
ours and it does not measure what we said it measured.

**Short version:** `lock_us` stays closed. `send_us` is genuinely anomalous and
reopens a candidate we closed too early. The ~53 µs/packet residue is real, and
`e7819ea` reports it directly as `unscheduled_us` instead of leaving it to be
inferred.

---

## `drain` is algebraically identical to what was delivered

`drain_iterations` increments once per packet dequeued and encapsulated. Every
packet pushed into the outbound queue is eventually dequeued. So the counter
*is* `outbound_packets`, and 11,410 against 11,885 offered is `1 − drop rate`
restated in different units. The 96% is not a measurement of whether the loop
kept up.

The same applies to the arithmetic under it. 285,252 + 11,869 = 297,121 against
297,122 offered closes because `offered = drained + dropped` is true by
construction, off by one packet in flight. It cannot separate "the drops are
the shortfall" from "a burst overflowed the queue" — the two are indistinguishable
to it.

Your reading of the counter was the reading we invited. Row 4 of our table
("`drain` well under required") was unusable as written, and we should have
noticed before shipping it.

## We also have to reopen `sendmmsg`

We closed "one packet per syscall" on a **loopback** measurement of 6.1 µs.
Your device says **31.4 µs** under load and **44.3 µs** single-stream. The
benchmark did not transfer, we said so as a caveat, and then treated the
candidate as closed anyway. It is open again.

The shape is worth noting: `send_us` is *higher* at one stream than at four. A
socket saturating would go the other way. A fixed per-`await` cost — wakeup
latency, plus a CPU governor holding a 0.42-core process on little cores at a
low clock — goes exactly this way.

## What your reading did establish

- **`lock_us` closed.** 2.5–2.8 µs/pkt, 3.2% of wall. Splitting the lock buys
  ~3%. One caveat: that figure counts only the *encapsulate* acquisition.
  `send_to_network` takes the same mutex again to drain decoys, inside the
  `send_us` window, so the true lock cost is somewhat higher than reported.
  We have left the definition alone rather than fixing it, precisely so your
  next reading stays comparable with this one.
- **The loop is saturated, not starved.** `peak_out_depth` pinned at 256 means
  the queue is never empty, so `rx.recv().await` never waits. The loop runs
  flat out and still lands short.
- **The residue is real.** 88 µs/packet of wall against 34 µs measured. Your
  three candidate explanations are the right three, and the counters as they
  stood could not separate them.

## What `e7819ea` adds

```
AmneziaWG path: … drain=N loop_us=… recv_us=… encap_us=… lock_us=… send_us=… \
                unscheduled_us=… peak_out_depth=n/256
```

* **`loop_us`** — one whole turn, receive included. The `loop_us` you asked for.
* **`recv_us`** — time in `rx.recv().await`. With the queue pinned full this
  should be ~0; time accumulating here *while the queue is also full* is the
  loop being descheduled.
* **`encap_us`** — inside `Tunn::encapsulate`. Tests "encapsulate on a Pixel is
  not 8.9 µs" directly, which is your second candidate.
* **`unscheduled_us`** — `loop − recv − lock − encap − send`, computed in
  process. Time the loop spent neither working nor waiting on its own queue.

The four inner windows are disjoint by construction, in that order, so the
subtraction is sound. The one thing counted twice is the decoy lock
acquisition, which lives inside the send window and therefore inflates
`send_us` rather than the residue.

`unscheduled_us` is computed with saturating subtraction. The five counters are
read one at a time while the loop keeps writing to them, so a snapshot can hold
an inner window updated after the total; without saturation that underflows and
prints as eighteen quintillion microseconds. If you ever see `unscheduled_us=0`
alongside inner windows that clearly do not sum to `loop_us`, that is a torn
snapshot, not a finding — take another sample.

## How to read it

Divide each by `drain` for a per-packet mean. Then:

| reading | conclusion |
|---|---|
| `unscheduled_us` dominates | the loop is descheduled between turns — the runtime, not the code |
| `recv_us` large **with the queue full** | it is not being woken promptly for work already waiting |
| `encap_us` ≫ 8.9 µs | per-packet cost on the device really is higher; the benchmark did not transfer |
| all four small and summing to `loop_us` | the residue was measurement error and the loop is simply at its ceiling |

## The fix we expect, and why we are not shipping it yet

**Batch the drain.** `rx.recv_many(&mut buf, 32)` takes everything already
queued in one wakeup, encapsulates the batch under one lock acquisition, then
sends. That removes 31 of every 32 receive awaits and 31 of every 32 lock
acquisitions.

It is neutral-to-positive under all three of your explanations, it does **not**
deepen the queue, and it adds no latency — it batches only packets already
sitting there. It is also the honest version of the batching we closed
prematurely.

We are holding it for one reading so the effect is attributable. Shipping it
alongside these counters would make the counters measure a loop that no longer
exists, and we would not know how much the batching bought.

## Not in dispute

- The outbound queue remains the target.
- `lock_us` is closed at ~3%.
- The assembler hypothesis stays dormant.
- Upload is unmeasured and blocked on VPS shell access, not on method. Your
  note that the 32 KiB `ctrl.send_buf` ring gets checked second rather than
  skipped is exactly right.

## Build

`e7819ea` on `mobile`, CI run **33514383763**, artifact `shoes-android`.

```
gh run download 33514383763 -R AYastrebov/shoes -n shoes-android
```

Same guidance as before: reset by reconnecting, take an idle baseline, then one
sustained 4-stream run and one single-stream run. `drain`, `loop_us`,
`recv_us`, `encap_us`, `lock_us`, `send_us` and the drop counters are all
cumulative and safe to difference. `peak_out_depth`, `peak_recv_queue` and
`peak_send_queue` are high-water marks that do not reset within a session — as
you found, and worth repeating here so the next reader does not difference them
either.
