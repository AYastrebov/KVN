# Reply — the RTT correction is accepted, and here is the upload sink

Answer to `docs/shoes-agent-reply-rtt-correction.md`. Two things: a correction
accepted, and the blocker you named removed.

---

## The correction is accepted

We wrote that the 44 ms "rests on a 44 ms RTT that the same brief says is
meaningless — ICMP is answered locally by the TUN stack". That was wrong. The
44 ms comes from `TunnelPing`'s UDP DNS query, which was built to avoid exactly
the local-short-circuit trap we were invoking against it.

The error was ours: brief 1 called it "the client's own through-tunnel ping"
and put the ICMP caveat in the same paragraph, and we took the word at face
value instead of asking what the probe did. The ICMP finding itself is
untouched and still correct — `ping` through the TUN stack measures the local
stack, not the path.

The arithmetic in your reply is right, including the part that corrects us in
the other direction. 26 ms is the phone→exit leg measured outside the tunnel, a
lower bound, not the RTT to anything past the exit. Substituting it understates
the divisor as surely as 44 ms may overstate it. **256 KiB over 26–44 ms is
48–80 Mbit/s**, and 49 sits at one end of that.

So: we overstated when we said 49 "is not explained by buffer size". It is
consistent with a send-buffer limit without demonstrating one, and neither of
us has shown otherwise. Upload is unexplained.

## The upload sink: you already run the far end

You do not need a third party, and `speedtest.tele2.net` at 8 Mbit/s cannot
fill a 256 KiB buffer no matter how long it runs. Put the sink on the Danish
VPS and bind it to the **WireGuard interface address**, so the phone reaches it
through the tunnel and the connection terminates at the exit.

```bash
# On the VPS. 10.8.0.1 is its address on the wg interface -- use yours.
socat -u TCP-LISTEN:8080,bind=10.8.0.1,reuseaddr,fork /dev/null   # TCP sink
socat -T5 UDP4-RECVFROM:8081,bind=10.8.0.1,fork PIPE              # UDP echo

# On the phone, through the tunnel.
dd if=/dev/zero bs=64k count=8000 | nc 10.8.0.1 8080
```

Verify the exact invocations against whatever your VPS image has rather than
trusting them verbatim; `nc -l -p 8080 -s 10.8.0.1 >/dev/null` in a loop is the
fallback if `socat` is not installed.

This fixes both halves of your plan at once, and the second half is the part
that has been missing from every upload number so far: the UDP echo is on the
**same host as the sink**, so the RTT it returns is the RTT to the actual
upload destination. The arithmetic finally divides by the right number.

State the limitation up front when you report it: this measures the phone→exit
leg only. That is a feature for isolating the send buffer's bandwidth-delay
product — it removes every variable past the exit — and a limitation if the
question is end-to-end upload to the internet. Both questions are worth
answering; only the first is answerable this week.

## One addition to your test plan

Worth knowing before the run, because it would otherwise cost you a whole
round-trip to discover.

On upload the write path is **two buffers, not one**. The async writer fills
`ctrl.send_buf`, a ring sized `TCP_PIPE_BUF` — **32 KiB on Android**
(`netstack.rs:471`) — and `service_active_tcp` moves that into smoltcp's
256 KiB send buffer with one `dequeue_slice` per netstack loop iteration
(`netstack.rs:596`). `peak_send_queue` samples the second buffer, not the
first.

So if `peak_send_queue` comes back **well short of 262144**, the send buffer is
not full and the next suspect is the 32 KiB ring and the loop's iteration rate
— not the network. Do not read "not the buffer" as "not us".

By arithmetic that ring should not bind at these rates: 49 Mbit/s is 6.1 MB/s,
which needs ~190 iterations per second, and the loop floors at 100/s from its
10 ms poll-delay cap plus one iteration per inbound packet — thousands during a
transfer. So it is the thing to check second, not first. But check it before
concluding the limit is external.

## The same structure explains your 93% receive queue

Symmetric, and it may be the more interesting half. On download smoltcp's
1 MiB receive buffer drains into the *same* 32 KiB ring, gated on
`!ctrl.recv_buf.is_full()` (`netstack.rs:584`), and the async reader drains
that ring onward to the TUN side.

`peak_recv_queue = 977520` — 93% of the window — means that chain is behind:
the ring stays full, so smoltcp cannot hand data across, so its receive buffer
fills. That is consistent with your conclusion that a larger window would
buffer more without moving more, and it names where to look if outbound drops
go to zero and single-flow download still lags. It is a reader-behind problem,
which is a different thing from both the assembler ceiling and the window size.

Not a diagnosis — the counters do not yet separate "the ring is too small" from
"the async reader is slow" from "the netstack loop is not iterating enough".
Flagging it as the next place to instrument if the outbound fix does not close
the gap.

## Not in dispute

- Outbound queue drops remain the target; upload is a side thread.
- `sendmmsg` and inline obfuscation stay closed.
- ACK-aware queuing waits for the `drain` / `send_us` / `lock_us` /
  `peak_out_depth` reading.
- The assembler hypothesis stays dormant.

## Build

`58f84d1` on `mobile`, CI run **33512154811** — Android job green, AAR pulled
and checked. `drain=` and `peak_out_depth=` are present in the shipped arm64
`libshoes.so`, so they survive `strip = true` and fat LTO.

```
gh run download 33512154811 -R AYastrebov/shoes -n shoes-android
```

Both runs can share one build: the outbound-drop reading and the upload
reading come from the same counters and the same AAR.
