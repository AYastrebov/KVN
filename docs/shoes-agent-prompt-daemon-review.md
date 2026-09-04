# Brief — findings against PR #20 (`feature/macos-daemon`)

Reviewed at `7404581` against `origin/mobile`, by the consumer this daemon
was written for. The verdict first, because the list below is short and the
work is not: **the contract is right and KVN will build against it as it
stands.** The protocol matches
`docs/shoes-agent-prompt-desktop-daemon.md` essentially verbatim, the three
library gaps are closed in code rather than in prose, `active_connections`
on the stats stream is a good addition nobody asked for, and the peer-credential
and no-shell rules are honoured more carefully than in any client the survey
in `docs/macos-vpn-privilege-survey.md` looked at. The staged-rename install,
the record-before-apply state file and the revert-that-never-stops-early are
all better than the cohort.

Four findings. One is a documentation/code divergence that matters, two are
hardening, and the last is the live run — which is not a finding so much as
the thing that decides whether any of this works.

---

## 1. A promise with no implementation: the gateway never changes

**Severity: must fix before merge — as code or as text, your call.**

Three places say the daemon re-reads the gateway when routing changes:

- `docs/specs/2026-09-04-macos-privileged-daemon.md:648` — the decision table
  row "How to notice it changing? `PF_ROUTE` only as a signal; re-read and
  re-apply".
- `docs/specs/2026-09-04-macos-privileged-daemon.md:397-399` — "A `PF_ROUTE`
  socket, used purely as a signal... it re-reads the table and re-applies the
  exclusion routes if the gateway differs."
- `src/bin/shoesd/host/plan.rs:116-118` — "The gateway is read once here and
  again on every routing change while the session is up; the caller re-applies
  exclusions rather than this function caching an answer that expires."

None of it exists. Grep the tree: no `PF_ROUTE`, no `AF_ROUTE`, no route
monitor, no CFRunLoop thread. `HostNetwork`
(`src/bin/shoesd/host/mod.rs:119-143`) has no change-notification method, and
`Command` (`src/bin/shoesd/supervisor.rs:80-96`) has only
`Start`/`Stop`/`Status`/`EngineExited`/`Shutdown`. The plan's step 4
(`docs/plans/2026-09-04-macos-privileged-daemon.md:65-66`) describes the
signal threads; the step is checked off and they are not there.

The behaviour gap is the ordinary case, not an edge one: a laptop moving from
Wi-Fi to Ethernet, or changing networks, leaves the exclusion host route
pointed at a gateway that no longer exists, and the proxy connection dies with
the tunnel still nominally up. Note the iOS provider already treats this as a
first-class event — `NWPathMonitor` → `shoes_network_changed()` → debounced
rebind. The daemon has no equivalent.

Either implement it or delete the claims. If you implement it: the shape the
spec already chose is right (signal only, never parse the delta, re-read and
re-apply idempotently), and it wants a `Command::NetworkChanged` posted to the
supervisor so the re-apply is serialised with `Start`/`Stop` rather than racing
them. If you defer it: say so in the spec's decision table with the reason,
fix the comment at `plan.rs:116-118`, and add it to `ROADMAP.md` — a comment
that describes behaviour the code does not have is worse than a known gap,
because the next reader budgets for it.

**Related, and cheaper:** `apply_steps` installs the split-default routes
before the exclusion routes (`plan.rs:110-127`, the order pinned by the test at
`:254-284`). Between those two loops, packets to the proxy route into the utun
that is not carrying anything yet. Nothing is connected during that window so
the practical cost is likely zero, but the safe order is exclusions first, and
the test then pins that instead. Say which you chose and why.

## 2. The staged binary inherits the source's mode

**Severity: hardening, narrow. One line.**

`src/bin/shoesd/install.rs:127` copies with `std::fs::copy`, which on Unix
copies the source's permission bits, and only then does
`set_root_owned(&staged, BINARY_MODE)` at `:137` fix the mode. If the source
binary is group- or world-writable, `/Library/PrivilegedHelperTools/shoesd.new`
exists root-owned and writable-by-others for that window, and `:138` renames it
into place as the binary launchd runs as root.

In practice the source comes out of `cargo build` or a tarball at 0755, so this
is defence in depth rather than a live hole. It is also one line: create the
staged file explicitly with mode 0600 (`OpenOptions::new().mode(0o600)`) and
copy into it, or `set_permissions` before writing the contents. The comment at
`:124-125` about not overwriting a running binary stays true either way.

## 3. The daemon's log file is world-readable

**Severity: hardening.**

`src/bin/shoesd/install.rs:65-68` points `StandardOutPath` and
`StandardErrorPath` at `/var/log/shoesd.log`, which launchd creates 0644. The
`WatchLogs` path is careful — per-subscriber filtering, and it explicitly does
not raise the global level — and your own control-API spec's security note says
log lines crossing to a user session are an exposure path. That care is undone
by a file every local user can read.

Consider `/var/log/shoesd/` created 0750 root:wheel with the log inside, or
dropping the plist's stdout/stderr redirection entirely and logging through the
same sink the stream uses. Whichever you pick, the reasoning belongs beside the
`WatchLogs` filtering, since the two are the same decision.

## 4. Absolute paths for the tools

**Severity: minor.**

`run`/`run_capturing` (`src/bin/shoesd/host/macos/mod.rs:194,210`) take a bare
program name, and the call sites pass `"netstat"` (`:43`), `"route"`
(`:48,63`), `"dscacheutil"` (`:89`), and `install.rs:147,170` pass
`"launchctl"`. A root process resolving a program through `PATH` is a
long-standing hardening no-no. launchd gives the daemon a sane `PATH`, but
`shoesd install` and `shoesd run` under `sudo` inherit the invoker's
environment. `/sbin/route`, `/usr/sbin/netstat`, `/usr/bin/dscacheutil`,
`/bin/launchctl` cost nothing and remove the question. The
no-shell-metacharacters test at `:428-433` is good; this is the other half of
the same rule.

---

## 5. The live run

Not a finding — the plan is honest about it in three places
(`docs/plans/2026-09-04-macos-privileged-daemon.md:253`, `docs/MACOS.md:47-49`,
`CHANGELOG.md:45-46`). Recording it here so the two repos agree on what is and
is not known.

Everything in this PR is unit-tested or exercised over a real Unix socket
against `host/double.rs`. No `route`, no `netstat`, no `launchctl`, no
`SCDynamicStore` write has ever executed. Five things are therefore open, and
the first two are the ones that decide whether KVN's desktop client works at
all:

1. **Does the device path produce a usable utun?** `enable_routing(false)`
   (`src/tun/tun_server.rs:365`) also skips the crate's `set_alias`
   point-to-point step, and the plan concedes at `:113-117` that whether the
   individual ioctls in `configure()` are enough "cannot be settled by
   reading". If they are not, the named fallback is the one to take.
2. **Round trip:** start with a real config, pass traffic, stop, and show
   `netstat -rn` and `scutil --dns` identical before and after. Paste both
   diffs.
3. **`kill -9` mid-session**, restart, and show routes and DNS restored from
   the state file.
4. **A real refusal:** the in-tree test binds with the caller's group and
   authorizes against another (`src/bin/shoesd/service.rs:663-667`), which is
   a test artefact. Connect as a uid genuinely outside the group and show
   `PERMISSION_DENIED` on the wire.
5. **RSS** idle and under a sustained download. This is the first
   desktop-sized buffer configuration to run on macOS, and `docs/MACOS.md`
   says the figure is unknown. The daemon lands in the desktop arm of
   `src/buffer_sizing.rs` — 4 MiB receive window, 1 MiB send — which is the
   right choice for a Mac and worth a number.

KVN will build its client against the current `.proto` and asset name on the
assumption that neither moves. If the live run forces a change to either, say
so before it lands and we will follow.

---

Reply in the shape of the earlier briefs: what changed with file paths, what
was decided where this brief offered a choice, what was measured with numbers,
and what is still open with the reason.
