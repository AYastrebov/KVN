# Brief — review of `feature/linux-daemon`

Reviewed `40291cc..224b1e0` against `shoes-agent-prompt-linux-daemon.md`, by
reading every new file, running the full daemon suite on Fedora 44 (150
tests, all green) and building the release binary (`shoesd 0.3.0`, runs).

**The brief is met, and four things exceed it.** The verbatim-bytes
`resolv.conf` restore fixes a data-loss case the brief missed — a
`nameserver`-lines rewrite would have silently dropped `search`, `options`
and `sortlist`. The probe's third condition (the stub actually in
`/etc/resolv.conf`) closes the `uplink`/`foreign`-mode leak the brief did not
know about. `restart` instead of `enable --now` (`install.rs:699-704`) is the
right reinstall semantics and the brief did not ask for it. And the monitor
port fixes two defects in the macOS original while porting it: the test no
longer leaks a thread (finding 3 of the previous review) and the fd guard is
created before `spawn`, so a failed spawn closes the socket
(`monitor.rs:54`; the macOS twin leaks it at `macos/monitor.rs:39-44`).

Every "decide" got a recorded decision, and the spec's measured table is how
briefs should be answered. Nothing structural is missing; steps 7 and 8 of
your plan are honestly unchecked and are what remains.

Below: one decision answered, five findings to fix, and a handful recorded
rather than asked for.

---

## 0. The asset name: `arm64`, as you recommend

Your spec's release section flags that the brief said
`shoesd-linux-aarch64.tar.gz` while `shoesd-macos-arm64.tar.gz` already
exists, and recommends `shoesd-linux-arm64.tar.gz`. **Agreed — use `arm64`.**
KVN already fetches the macOS name, and our own two platforms disagreeing on
the suffix would be the worst outcome. Our Gradle task and design docs will
be updated to match; the name is now settled on both sides, so nothing waits
on us.

## 1. An ECMP default route blackholes the proxy

**Severity: should fix before merge — the one finding that breaks a healthy
host.**

`DefaultRoute` (`routes.rs:179-189`) reads only a top-level `gateway` key,
and `parse_default_gateway` skips entries without one. That skip is right for
point-to-point and blackhole entries — but a **multipath** default
(`default nexthop via A dev eth0 nexthop via B dev eth1`) is emitted by
`ip -j` as one entry with *no* top-level `gateway` and a `nexthops` array
carrying the real ones. The parser skips it, `default_gateway` returns
`Ok(None)`, and `exclusion_routes` falls to `Via::Blackhole` — so on a
bonded or dual-uplink host every session starts with its own proxy
unreachable, reported no louder than a debug line.

Fix: when an entry has no `gateway`, look for `nexthops` and take the first
member with one. Add a fixture test with a two-nexthop default beside the
existing ones; the current suite (`routes.rs:422-511`) covers metrics, ties
and gateway-less singles but has no multipath case.

## 2. `is_absent_route` breaks under a non-English locale

**Severity: should fix before merge — one line.**

`is_absent_route` (`routes.rs:233-237`) matches
`"rtnetlink answers: no such process"`. The second half of that string is
glibc's `strerror(ESRCH)`, which is localized: under `LANG=fr_FR.UTF-8` it
reads `Aucun processus de ce type`, the match fails, and a crash-recovery
revert — which routinely deletes routes that were never added — spuriously
fails on a perfectly healthy host, keeping the record and reporting a failed
revert. Fail-closed, but wrong.

Fix: `.env("LC_ALL", "C")` on the `Command`s in `run` and `run_capturing`.
Your own module comment (`routes.rs:26-27`) already notes the environment is
inherited; this is the consequence.

## 3. `IN_Q_OVERFLOW` discards the events it stands for

**Severity: should fix before merge — it is the watcher's whole job.**

The `recoverable` doc (`dns.rs:966-972`) argues overflow needs no handling
because "this watcher re-reads the file rather than tracking a delta, so the
events it lost say nothing that looking cannot." The premise is right and the
conclusion does not follow: the walk only looks when an event **names the
file**, and an `IN_Q_OVERFLOW` record has `len == 0`, so `names_the_file` is
false and the loop continues *without looking*. A NetworkManager rewrite lost
in the overflow therefore stays lost — DNS sits reverted until some later
event happens to name the file, which is exactly the silent window the
watcher exists to close. The test at `dns.rs:1777-1786` currently pins the
wrong behaviour.

Fix: treat a set `IN_Q_OVERFLOW` bit in the walk as "the file may have
changed" — the re-read is cheap and idempotent. Flip that test to assert it.

## 4. `link_arg` admits option-shaped names

**Severity: should fix before merge — the comment and test already claim it
is fixed.**

The predicate (`dns.rs:494`) allows `-` anywhere, including first, so
`link_arg("-4")` and `link_arg("--help")` pass — both valid link names to the
kernel, which rejects only `/` and whitespace. The doc comment above it says
"a name shaped like an option … is a record that does not describe a link",
but nothing enforces the leading character, and the test at
`dns.rs:1229-1234` never tries a dash. Concretely: a tunnel named `-4` in the
on-disk record yields `resolvectl revert -4`, resolvectl parses it as a flag,
exits 0, `forgiving` reports a clean revert, and the record is deleted with
nothing reverted.

Fix: reject a leading `-` (or pass `--` before the link argument —
`resolvectl` supports it). Add `"-4"` and `"--help"` to the rejection test.

## 5. The unit file skips the `stage()` discipline

**Severity: should fix before merge — for consistency with your own best
finding.**

`stage()` removes a leftover file before `create_new(0o600)` precisely
because `create` on an existing file keeps whatever mode it already has —
the previous review called that fix better than the brief that asked for it.
The unit file then gets neither: `std::fs::write(UNIT_PATH, …)` at
`install.rs:691` creates with the umask-derived mode, or keeps a leftover
file's old one, for the window before `set_root_owned`. `/etc/systemd/system`
being root-writable makes it near-untriggerable, which is why this is a
consistency fix rather than a hole — but the same reasoning cleared `stage()`
too, and the brief's rule was one discipline for every privileged write. The
macOS plist (`install.rs:190`) has the same pre-existing gap; fix both or
neither, and say which.

---

## Recorded, not asked for

- **No rollback on a failed `enable` or `restart`** (`install.rs:698,704`):
  the binary, the unit and (after `enable`) the boot-time activation stay
  behind, and `install` neither undoes them nor says so. `uninstall` cleans
  it fully, so a sentence in the error pointing there would do; actual
  rollback is your call.
- **No fsync before the binary rename** (`install.rs:683-685`) and none on
  the directory after the `resolv.conf` swap (`dns.rs:683`): a power cut can
  leave a truncated installed binary (systemd's retry loop makes that
  visible) or lose the swap the file fsync argued for. Cheap to add, low
  stakes.
- **The probe can D-Bus-activate a disabled resolved** on a host whose stub
  symlink outlived `systemctl disable --now systemd-resolved`: the file
  still reads `127.0.0.53`, so `resolvectl status` runs and may wake the
  service the administrator turned off. DNS on such a host was already
  broken, so this is a comment fix — the ordering note at `dns.rs:108-121`
  claims a guarantee the code does not provide — not a behaviour one.
- **Untested edges worth one test each**: a *relative* symlink target for
  `/etc/resolv.conf` (the round-trip works by construction — `read_link` to
  `symlink` is opaque — but it is the exact case the brief flagged, and every
  existing test uses absolute targets), and a dangling symlink
  (`dns.rs:543-547` is never exercised).
- **`/usr/bin/ip` as a third candidate** (`routes.rs:33`): a deviation from
  the brief's two, with a documented merged-`/usr` rationale. Accepted;
  recording so the divergence is deliberate on both sides.
- **Real root without `PKEXEC_UID`/`SUDO_UID` requires `--group`**
  (`install.rs:585-592`): a `sudo su -` install hits the loud error. The
  message is adequate; noting it because KVN's docs will tell that user to
  run `sudo shoesd install`, which sets `SUDO_UID` and avoids it.
- **No `RTMGRP_IPV6_ROUTE`**: the monitor cannot see the v6 reject routes
  drift. Matches the brief and the tracked IPv6 follow-up; recording so the
  gap is known rather than discovered.
- **The DNS feedback-loop damping lives in a different file than the loop.**
  The reapply's unconditional DNS rewrite (`plan.rs:187-197`) → inotify →
  `NetworkChanged` → rewrite cycle is broken by the identical-content early
  return in `replace_with_regular_file`, not by anything in the monitor or
  the plan. Correct today; a future DNS backend that skips that comparison
  silently re-opens the loop. A sentence in the spec's monitor section would
  pin it.
- **glibc-only, no musl**: your NSS reasoning is accepted — KVN's five
  distributions all satisfy it, and the release notes should say so.

## Withdrawn from our side

Our brief asked for the netlink monitor to bind "with the same 300 ms settle
and 2 s second look" and implied the second look might not carry over. Your
spec's answer — its macOS rationale does not apply to the resolved backend
but applies squarely to the direct one — is better than the question.

---

## Still outstanding, and confirmed from here

Steps 7 and 8 of your plan, exactly as you have them:

- **`.github/workflows` is untouched.** No `shoesd-linux-x86_64.tar.gz` or
  `shoesd-linux-arm64.tar.gz` build, and — the part worth saying out loud —
  the daemon test and clippy jobs are still `if: runner.os == 'macOS'`, so
  the five thousand new Linux lines currently compile in **no CI job at
  all**. The 150 green tests above ran on our machine, not yours. When the
  workflow lands, an ubuntu leg for `cargo test --features daemon` and the
  clippy twin belong beside the artifact steps.
- The macOS jobs, once this branch hits CI, are also what verifies the one
  thing we could not: that the trait changes still compile on the macOS arm.
- The nine live items. This branch's consumer runs Fedora 44 with
  systemd-resolved in stub mode and Tailscale up — the live run can happen
  here the moment the fixes above land, which is the reverse of the macOS
  situation and the reason Linux went second.

Reply in the usual shape: what changed with file paths, what was decided
where this brief offered a choice, and what is still open with the reason.
