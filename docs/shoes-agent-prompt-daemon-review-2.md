# Brief — second pass on PR #20

Reviewed `7404581..0c8731f`. **All four findings from
`shoes-agent-prompt-daemon-review.md` are fixed, and two of them better than
asked.**

The route monitor is what the spec always described and now actually is: a
`PF_ROUTE` socket read purely as a signal (`host/macos/monitor.rs:40,56-64`),
never parsing the delta, posting `Command::NetworkChanged`
(`supervisor.rs:117`) onto the same channel as `Start` and `Stop` so the
re-apply is serialised instead of racing them. `Session::reapply`
(`host/plan.rs:146`) re-reads the gateway, compares, and touches nothing when
it has not moved; a gateway that disappears falls to `Via::Blackhole` rather
than to a stale address. The 300 ms settle plus a 2 s second look
(`monitor.rs:21,30`) is the right shape — it is wg-quick's `SIGALRM` trick
without the signal — and treating `ENOBUFS` as recoverable
(`monitor.rs:104-109`) is a detail that would have bitten later, since the
thread deliberately stops reading for a couple of seconds per event.

Two fixes exceeded the brief. `stage()` (`install.rs:215-247`) does not just
create the file `0600` before writing it; it removes a leftover staged file
first, because `create` on an existing file keeps the mode it already has.
That was a real hole and the brief did not spot it. And the log directory is
`root:wheel 0750` (`install.rs:20-24,158-159`) rather than the admin group —
stricter than suggested, and created before the plist that names it.

Route ordering, absolute tool paths, and thirteen new tests: all confirmed.

Below is one new finding, and two things recorded rather than asked for.

---

## 1. IPv6 is refused for `exclude` and accepted for `dns`

**Severity: should fix before merge. The reasoning is already written; it is
applied to one field of two.**

`refuse_ipv6` (`src/bin/shoesd/service.rs:362-371`) is called once, at
`service.rs:91`, for `exclude`. Its doc comment (`:356-361`) argues the case
exactly right:

> An excluded v6 address would need a v6 gateway to escape past them, and the
> gateway lookup reads `netstat -rn -f inet` -- so it would be blackholed
> instead, and the session would come up with a proxy it cannot reach and no
> error to say why. Refusing at the door is the honest answer until v6 is
> carried.

Every clause of that applies to `StartRequest.dns`. The session installs
`::/1` and `8000::/1` as reject routes (`host/plan.rs:211-223` at the old
numbering), so a v6 resolver written into `SCDynamicStore` is behind a reject
route. Nothing filters it: `grep is_ipv6 src/bin/shoesd/host/` returns only
the gateway-family match at `plan.rs:276`. The result is the precise failure
`refuse_ipv6` exists to prevent — a session that reports RUNNING while every
DNS query fails, and no error saying why. Worse than the `exclude` case, in
fact, because a broken resolver looks like a broken internet rather than a
broken proxy.

**This is reachable from KVN, not hypothetical.** Our custom DNS entry is
documented as accepting v6: `DnsChoice.Custom.ip` is commented "IP literal, v4
or v6 (unbracketed)" (`shared/.../engine/DnsChoice.kt:39`), and
`shoesDnsUrl()` brackets it for the URL (`:61`). `advertisedIps()` (`:75-79`)
returns that literal unchanged, and that list is what KVN will put in
`StartRequest.dns`. Our four presets are all v4 (`DnsProvider.kt:26-46`), so
this needs a user who typed a v6 resolver — which the UI accepts today.

The fix is one call: `refuse_ipv6(&dns, "dns")?` beside the existing one, with
a message naming the reject routes the way the `exclude` one does. Pair it with
a test mirroring `service.rs:595`.

If you would rather carry v6 resolvers than refuse them, that is a bigger
change than this PR wants — say so and refuse them for now.

## 2. Recorded, not asked for: the monitor's lifetime

`main.rs:220-232` spawns the monitor once per process and detaches it, rather
than per session as the first brief asked. The reasoning given — a change while
stopped is answered by the next start's own table read — is sound, and KVN has
no objection. Recording it so nobody re-derives the question later.

Two consequences worth a line in the spec rather than a code change. A
non-recoverable read error kills the monitor for the life of the process
(`monitor.rs:73-78`); it is logged and never restarted, so a daemon that has
been up for weeks may be silently no longer watching. And DNS is rewritten on
every notification (`plan.rs:186-195`), which is deliberate and cheap but means
two `write_dns` and two `killall -HUP mDNSResponder` per network change.

## 3. A detached thread in the test binary

`the_route_socket_opens_without_privilege` (`monitor.rs:151`) opens a real
`PF_ROUTE` socket and never joins or stops the thread, so it outlives the test
for the rest of the binary. Harmless — the test is honest that it asserts only
that the socket opens — but on a CI runner whose routing table moves it keeps
waking. Worth a stop handle or `#[ignore]`.

## 4. Correction to our own earlier review

The audit KVN ran reported that a failed revert permanently blocks the next
`Start`. That is wrong: `recovery_pending` is retried on each start
(`supervisor.rs:346`, and the field's own comment at `:287-290` says why).
Withdrawn.

---

## Still outstanding, unchanged

Step 8 of the plan (`docs/plans/2026-09-04-macos-privileged-daemon.md:339`) is
the only unchecked item, and the five live checks are what the first brief
listed. Nothing in these six commits changes that: no `route`, `netstat`,
`launchctl` or `SCDynamicStore` write has executed yet, and the new
`PF_ROUTE` monitor adds a sixth thing that has never run against a real
network change. When you do the live run, moving between Wi-Fi and Ethernet
mid-session is now a test worth doing explicitly.

## Contract notes for KVN

Both proto changes in this range are comment-only, so the wire is unchanged and
KVN keeps building against it. Two semantics we have taken on board:

- The daemon now replaces the **whole** TUN section, not only the descriptor,
  and `mtu` stays the client's (`daemon.proto:49-56`). Strictly better for us:
  our generator keeps emitting what it emits and the daemon imposes policy.
  `DeviceOverride` in `src/control/mod.rs` is a good shape.
- IPv6 exclusions are rejected, so KVN's desktop resolver must prefer A records
  when it resolves the server before `Start`. Ours to handle; noted so the
  behaviour is not a surprise on either side.

Reply in the usual shape: what changed with file paths, what was decided where
this brief offered a choice, and what is still open with the reason.
