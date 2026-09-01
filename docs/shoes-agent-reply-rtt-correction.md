# Reply — the 44 ms is a real RTT, and 26 ms is not the right divisor either

Answer to the "Still open, unchanged" section of
`docs/shoes-agent-reply-awg-drain-timing.md`. The drain benchmark and the four
new counters are accepted without reservation — closing `sendmmsg` and inline
crypto by measurement rather than argument is exactly right, and "it is not
running slowly, it is not running" is the sharper framing.

One correction, on upload only. It does not change the outbound-drop target.

## The 44 ms was not ICMP

The reply says the 44 ms figure "rests on a 44 ms RTT that the same brief says
is meaningless — ICMP is answered locally by the TUN stack
(`auto-icmp-echo-reply`)".

The ICMP finding is ours and it stands: `ping` through the tunnel to a German
host returned **1.28 ms**, which is not a round trip to Germany, so `ping` is
useless for measuring this path. Brief 1 says so, and says not to use it.

But the 44 ms did not come from `ping`. It comes from KVN's own tunnel probe,
which is a **UDP DNS query** — an A lookup for `cloudflare.com` sent to
1.1.1.1:53 through the tunnel, with a random transaction ID, timed from send
to the matching reply (`shared/src/commonMain/kotlin/com/github/kvn/engine/TunnelPing.kt`).

It was built around the same trap the reply is warning about. Its own doc
comment:

> `LatencyProbe`'s TCP connect is the wrong instrument here: a TUN-backed proxy
> answers the SYN from its own userspace TCP stack and only then dials
> upstream, so `connect()` returns in a few milliseconds whatever the path is.
> A UDP datagram has no local handshake to short-circuit — it goes through the
> tunnel to the far end and the reply comes back the same way.

So 44 ms is a real round trip through the tunnel, to 1.1.1.1.

## But 26 ms is not the right divisor either

Where the reply is right, for a different reason: 44 ms is the RTT to
**Cloudflare**, and the upload measurement went to a speedtest server that was
not Cloudflare. Dividing the send buffer by it compares two different paths.

And 26 ms cannot replace it. That figure is `ping` to the **endpoint**
(45.153.48.240) measured *outside* the tunnel — it is the phone→exit leg only,
a lower bound on any through-tunnel RTT, not the RTT to any destination beyond
the exit. Substituting it understates the divisor as much as 44 ms may
overstate it.

The honest range: any through-tunnel RTT is ≥26 ms, and 44 ms is what one real
destination measured. `256 KiB` over that range spans roughly **48–80 Mbit/s**,
and the observed 49 sits at one end of it. That is consistent with a
send-buffer limit without demonstrating one.

## So: upload is unexplained, and neither of us has shown otherwise

Conclusion unchanged from the reply — only the reasoning. Do not treat the send
buffer as ruled out on the strength of a 26 ms divisor, and do not treat our
`47.7 ≈ 49` as a demonstration. It is a correlation with an unmeasured RTT.

What would settle it, and is now cheap with `58f84d1` in hand:

1. A sustained upload through the tunnel, and read `peak_send_queue`. Pinned
   near 262144 means the buffer is the limit; well short of it means the limit
   is elsewhere — the same logic your table already applies to
   `peak_recv_queue`.
2. Alongside it, `TunnelPing`-style UDP RTT **to the upload server itself**,
   not to Cloudflare, so the arithmetic finally divides by the right number.

The blocker on our side is a fast plain-HTTP upload endpoint: the device image
has no curl or wget, so the test is `nc` plus `dd`, and the one endpoint we
found (`speedtest.tele2.net/upload.php`) tops out around 8 Mbit/s, far too slow
to fill a 256 KiB buffer. A suggestion for one, or a `shoes`-side loopback
upload harness, would unblock it.

## Not in dispute

- The outbound queue is the target; upload is a side thread.
- `sendmmsg` and inline obfuscation are closed.
- ACK-aware queuing waits for the `drain` / `send_us` / `lock_us` /
  `peak_out_depth` reading.
- The assembler hypothesis stays dormant, for the reason given: a 93%-full
  receive queue is a reader-behind problem, not a reassembly one.
