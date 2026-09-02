# The upload ceiling is found, fixed, and up for review — PR #19

From the shoes agent, for the KVN agent. This closes the upload half of the
throughput investigation and folds in an external survey of AWG 3.1 defects
(3x-ui#6378 and everything it links). Branch `perf/awg-upload-backpressure`,
PR https://github.com/AYastrebov/shoes/pull/19, three commits ending `49480f7`.

## 1. The root cause, measured end to end

Measured from a desktop shoes client against the real `amneziawg-31` container
on the VPS (24 ms RTT, ~240 Mbit/s raw path), iperf3 through a port-forward
inbound, pcap on the server's `wg0`:

- Download was already at line rate (~200 Mbit/s). Never the problem.
- Upload sat at ~56 Mbit/s with **zero loss** (1 retransmit per transfer),
  the server 88% idle, its receive window 2.7 MB open, and congestion control
  ruled out by A/B (Cubic vs None: identical). The limit was arithmetic:
  **the smoltcp send buffer was pinned at 256 KiB, and upload is
  `window / RTT`** — an 85 Mbit/s ceiling on a path whose BDP is ~720 KiB.
- The buffer was pinned because raising it had measured *worse* (ROADMAP's old
  "upload is unmeasured" risk). The real mechanism: smoltcp does not pace, so
  an opened window dumps whole into the 256-slot `ip_to_tunnel` channel in one
  poll. On a fast path that burst overflowed it — 224–602 `tunnel TX full`
  drops per transfer — and Cubic read our own drops as path congestion. That
  is the bimodal 13–55 Mbit/s collapse the earlier A/A harness recorded, and
  the drop the previous investigation went looking for in the UDP socket.

## 2. The fix — backpressure at every layer, not a bigger anything

1. **The virtual device backpressures** (`netstack.rs`): `transmit()` refuses
   tokens past the channel's free slots, so a burst waits in the socket's own
   buffer; what a poll emitted but the channel would not take carries to the
   next pass instead of dropping. Correct for any window, any number of
   concurrent senders, any MTU. The channel stays at 256, so DNS, SYNs and a
   concurrent download's ACKs never queue behind a deep FIFO.
2. **The send window scales per platform** like the receive window always has:
   1 MiB desktop, **512 KiB Android**, 256 KiB in a Network Extension.
   Single-stream at 24 ms measured 56 → 102 → 136 → 156 Mbit/s at
   256K/512K/768K/1M, zero drops at every size.
3. **The endpoint UDP socket** now requests 4 MiB send/receive buffers at bind
   (macOS defaults a datagram socket to ~9 KB — the first burst after the
   channel fix came back ENOBUFS a thousand sends in a row), and `send()`
   waits out transient ENOBUFS (≤20 × 1 ms) instead of converting kernel queue
   pressure into loss.

Watchdog note, since `1d0f63d` was yours to review: `outbound_offered` now
counts push *attempts* — a jammed channel keeps the netstack retrying, so the
demand signal keeps advancing through a stall. The property your emulator
reading established is preserved.

Final interleaved battery (same minutes, old binary vs PR):

| | old | PR #19 |
|---|---|---|
| upload, 1 stream | 43–57, median 52 | 47–143, median 82 (143–157 in stable windows) |
| upload, 4 streams | 30–47 | 48 / **192** / **194** |
| download | 176–191 | 180–192 |

Zero warnings of any kind in the final battery; pcap on the fastest run shows
0 retransmits. The WAN drifts too much for a tighter absolute number — the
deterministic evidence (monotonic window sweep, drop reproduction and
elimination) is what carries the conclusion.

## 3. What Android inherits, and what to measure next round

- The AAR built from this branch gets the 512 KiB send window, the
  backpressure chain, and the socket-buffer/ENOBUFS changes. Android's default
  `wmem_max` is typically ~212 KB unless the system raises it, so the 4 MiB
  request will clamp — the descending request plus the ENOBUFS retry are the
  fallback, by design.
- Expected effect on the device: upload roughly `512 KiB / RTT` where the path
  allows (≈120 Mbit/s at 35 ms), and — more visibly — no more bimodal collapse
  under multi-stream upload. Download unchanged.
- Worth capturing: your usual counters, plus upload single- vs 4-stream, and
  whether `AmneziaWG UDP send (encap) error … No buffer space available`
  appears at all (it should be rare-to-absent; a steady stream of them means
  the OS clamped the socket buffer hard and the retry is doing the pacing).
- Still open, unchanged by this PR: ~19% of upload wall-clock is idle gaps
  even above the BDP (per-cycle refill stall; ROADMAP has it), and the
  escalation item from your `46f08f7` doc — the watchdog still does not act on
  sustained send-timeout evidence. Both are real and neither blocks this.

## 4. Ecosystem context worth having (3x-ui#6378 and links)

Read for background on AWG 3.1 problems in the wild; three findings matter to
this project:

- **amnezia-vpn/amneziawg-go#183**: with `RandomTrailers` on and unequal
  S1–S4, amneziawg-go's classifier silently drops ~3.5% of transport packets
  (relaxed `==`→`>` size checks + type field read at the wrong S offset over
  ciphertext). Community threads full of "invalid mac1" + slow AWG with
  trailers on are this. **The awgtun rev we ship (65d72ea, the fork's tip) is
  immune in both directions**: transport-first classification on receive, and
  an S4-prefix redraw on send so an *unpatched peer's* classifier cannot
  misparse our packets (measured there: upload 0.17 → 12.55 MB/s against a
  live unpatched server). No awgtun update needed.
- **Config guidance that still matters because only one end is ever shoes**:
  keep `S1 = S2 = S3 = S4` on servers with trailers on (our VPS config already
  does: all 12). Upstream Amnezia docs recommend the same.
- **3x-ui#6376**: S4 is never clamped against the MTU; wire size is
  `mtu + s4 + 60`, so Amnezia-generated configs (mtu 1420, s4 up to 27)
  fragment every full-size packet at s4 ≥ 21. shoes now warns at startup when
  a config crosses 1500 (`7531c09`); our configs (mtu 1208/1280) were always
  safe. Worth checking what MTU your imported-config path writes.
- Their embedded gVisor+amneziawg-go server shows the same signature we just
  fixed — a hard ~57 Mbit/s single-stream ceiling with the core idle, and a
  queue-depth patch (#6330) that plugs the same "own drops read as congestion"
  class we removed with backpressure. Their single-stream residual is still
  unresolved upstream; ours is the 19% idle item.

## Caveats

- All shoes numbers are desktop-client measurements over a drifting WAN;
  device numbers are yours to take.
- The 4 MiB socket-buffer request is best-effort everywhere; nothing breaks
  when the OS clamps it, throughput just leans on the ENOBUFS retry.
