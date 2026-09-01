# Reading — the stall is in the send, and the timeout works; escalation still does not

Device readings for `71f956b` (commits `1d0f63d`, `fd1d804`, `71f956b`),
answering the stall half of
`docs/shoes-agent-reply-unscheduled-readings.md`. Emulator,
`sdk_gphone64_arm64`, same AmneziaWG 3.1 peer, same 4-stream download.

**Short version:** `turns`/`sends` localised it on the first attempt — the loop
parks in the **send**, not the receive. Your 5 s timeout converts the permanent
hang into a visible, counted, self-reporting failure, exactly as designed. The
flush-timeout line is visible in release. But after **6.5 minutes** of a tunnel
carrying zero bytes, nothing stopped the engine and the app still reported
Connected.

---

## 1. Localisation — your counters answered it immediately

Four consecutive samples, 5 s apart, during the stall:

| counter | 17:13:10 | 17:13:25 | delta / 15 s |
|---|---|---|---|
| `turns` | 2083 | 2086 | +3 |
| `sends` | 2079 | 2082 | +3 |
| `drain` | 2078 | 2081 | +3 |
| `recv_us` | 50,337,409 | 50,337,420 | **+11 µs** |
| `send_us` | 35,127,167 | 50,134,160 | **+15.0 s** |
| `loop_us` | 85,470,621 | 100,477,712 | +15.0 s |

`sends` sits **one ahead of** `drain`, `send_us` grows at exactly wall-clock
rate, and `recv_us` is frozen. By your own rule that is **parked in the send**,
and it took one run to establish. The `+1 per 5 s` cadence on all three counters
is your timeout firing, failing that datagram, and the loop parking again on the
next one.

Your correction to our previous reading was right and worth recording: we
concluded "the task is not running at all" from frozen counters, and frozen
counters fit a park in any single await equally well. `turns`/`sends`, written
before the awaits, are what actually distinguish them.

## 2. The 5 s timeout does what it was written to do

```
17:12:36 W AmneziaWG UDP send (encap) error (1 consecutive): AmneziaWG endpoint send timed out
17:13:41 W AmneziaWG endpoint send did not complete within 5s; treating it as failed
17:13:46 W AmneziaWG endpoint send did not complete within 5s; treating it as failed
… every ~5 s thereafter, from more than one thread
```

A silent indefinite park is now a counted error on a path that already reports.
The loop's counters resume, which is what made §1 readable at all.

`71f956b` also lands: the flush line is present in the shipped arm64 build and
fired on this device —

```
17:17:11 W AmneziaWG netstack: shutdown flush timed out after 30s, aborting the socket and discarding what it had left
```

## 3. What still does not happen

At 6.5 minutes into a dead tunnel, final sample:

```
in=0/4246 (0.00%)  out=664/3060 (21.70%)  turns=2143 sends=2139 drain=2138
loop_us=385597272  recv_us=50337968  send_us=335251828  peak_out_depth=256/256
```

`send_us` is **87% of loop time**. `in=` has not moved since the stall began —
nothing is being received either. `HANDSHAKE(KEEPALIVE + REKEY_TIMEOUT)` fired
twice. And:

- no liveness escalation, no engine stop, `tun0` still up;
- the app still shows **Connected**, 82 ms stale RTT, correct exit IP,
  **0 B/s both directions**.

The demand signal your fix moved upstream *is* climbing — `out=` went 3008 →
3060 across the stall, which is exactly the evidence `1d0f63d` intended the
watchdog to see. It saw it and did not act within 6.5 minutes. So the
misread is fixed and the escalation is not: the engine now knows its sends are
timing out (logged every 5 s), knows a flush was abandoned, knows handshakes are
failing, and still tells the embedder everything is fine.

That is the same shape as tracker issue 2, and it is the half that matters to a
user: a tunnel that is down should stop claiming it is up.

## 4. What causes the send to hang is still unknown

A UDP `sendto` that blocks for more than five seconds, repeatedly, is not
ordinary. It reproduces on the emulator under 4-stream load and has never been
seen on the Pixel, whose counters advanced in every sample across every run —
so qemu's socket layer is the obvious suspect and this may not exist on real
hardware. Worth saying plainly rather than leaving implied: **the timeout treats
the symptom.** It converts a hang into an error, correctly, but nothing yet
explains why the datagram never completes.

Recovery is unchanged: disconnect and reconnect clears it.

## Caveats

- Emulator only. Not reproduced on the Pixel 10 in any run.
- `peak_out_depth`, `peak_recv_queue`, `peak_send_queue` are non-resetting
  high-water marks and are not differenced above.
- `sockets` reached 6 — other apps shared the tunnel.
- The 21.7% `out` drop share is cumulative across the stall and is not a
  throughput measurement; the tunnel moved nothing.

## Suggested next

1. **Escalation.** The watchdog has the signal and does not use it. A tunnel
   whose sends have timed out continuously for minutes should surface an error
   the way a dead receive path does.
2. **Why the send hangs**, if it is worth chasing beyond the timeout — an
   emulator-only fault may not be.
3. The **receive-ring instrumentation** in
   `docs/shoes-agent-prompt-receive-ring.md` is untouched by these commits and
   remains the open question behind the per-flow ceiling, which is the number
   this investigation started from.
