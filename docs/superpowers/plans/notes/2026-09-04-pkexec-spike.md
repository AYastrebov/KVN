# What `pkexec` does with a bundled binary

**Date:** 2026-09-06
**Host:** Fedora 44 Workstation, GNOME/Wayland, SELinux enforcing, user in `wheel`
**Why:** Task 0 of `2026-09-04-linux-daemon-engine.md`. The install design rests
on a claim about polkit's behaviour rather than about our code, and discovering
it late would invalidate Task 4.

## The load-bearing question: answered, yes

`pkexec` **will** run an ELF binary that lives in a user-writable directory,
owned by the invoking user, mode 0755, and run it as root. Copied `/usr/bin/id`
to `$HOME`-equivalent scratch space at `0755 ayastrebov:ayastrebov`, then:

```
$ pkexec /tmp/kvn-spike-fake-shoesd
uid=0(root) gid=0(root) groups=0(root) context=unconfined_u:unconfined_r:unconfined_t:s0-s0:c0.c1023
exit=0
```

No refusal on ownership or path grounds. polkit's generic
`org.freedesktop.policykit.exec` action has no root-ownership requirement on
the target, unlike `SMJobBless` — which is the whole reason the macOS design
needed a different mechanism. **`DaemonInstaller`'s design is sound**: bundling
`shoesd` inside the app and handing its path to `pkexec` works, and the
never-run-from-the-bundle rule is satisfied by `shoesd install` copying itself
to a root-owned path, not by polkit refusing.

SELinux being enforcing did not interfere with executing from a user-writable
path. It remains untested whether `/usr/local/libexec/shoesd` gets a label
systemd will exec — that is `shoesd install`'s side, covered by Task 9.

## `PKEXEC_UID` reaches the program: yes

`shoesd install` uses it to pick the socket group, so its absence would be a
real failure:

```
$ pkexec /tmp/kvn-spike-env install
PKEXEC_UID=1000 SUDO_UID=1000 args=install euid=0
exit=0
```

Both the uid and the `install` argument arrive intact. Group detection has what
it needs.

## Not measured, and why

**The dismissed-dialog exit code (documented 126) and the no-agent case
(documented 127).** No authentication dialog appeared at all in this
environment — every `pkexec` call returned 0 immediately, including one with
`DBUS_SESSION_BUS_ADDRESS` unset, which was supposed to simulate a session with
no polkit agent. So there was nothing to dismiss and nothing to starve.

That is a property of this session, not of the design. It means:

- `PkexecElevation`'s `NOT_AUTHORIZED = 126` and `AUTHORIZATION_FAILED = 127`
  remain **`pkexec(1)`'s documented values, unverified against a real prompt.**
  They are only used to choose the wording of a failure message, and every
  failure path — including the `else` branch and `TimedOut` — carries the
  manual `sudo … install` command, so a wrong constant costs a less precise
  sentence, not a broken install.
- The invisible-hang case the spec worries about (an app launched from a
  `.desktop` file under a WM with no agent, `pkexec` prompting on a terminal
  nobody can see) was **not reproduced**, so `DaemonInstaller`'s two-minute
  timeout is still the untested belt to that braces.

Both should be checked during Task 9's live run on a machine that actually
prompts, and on a KDE session, which was also not available here.
