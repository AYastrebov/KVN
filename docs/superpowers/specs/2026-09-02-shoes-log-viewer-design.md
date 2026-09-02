# Shoes log viewer and export

**Date:** 2026-09-02
**Status:** design, approved in chat; not yet implemented

## Goal

A screen that shows the shoes engine's log and hands it to the system share
sheet. Shipped to real users, not a debug-build tool: capture is always on,
retention is bounded, and the export carries a caution about what the file
reveals.

## Why this exists

Android never calls `shoes_set_log_file`. The engine logs only to logcat,
which rotates under load and is gone by the time anyone asks a question about
it. This was not theoretical: during the 0.2.20 throughput work on 2026-09-02
the log had already rolled past the engine's own startup lines within five
minutes, so the one signal that mattered — whether the AmneziaWG send path was
hitting `ENOBUFS` — could not be answered from the device at all, and had to
be re-measured with a live capture attached.

iOS has had the file since the extension was written
(`PacketTunnelProvider.swift:41`, into the App Group). Nothing surfaces it.

## Constraints that come from shoes, not from this change

1. **shoes never rotates or caps the log.** `setup_log_file` opens with
   `OpenOptions::new().create(true).append(true)` (`src/ffi/common.rs:103`)
   and holds the handle in a `OnceLock<Mutex<Option<File>>>`. An always-on log
   therefore grows without bound unless the host bounds it. Rotation is ours.
2. **Keys and passwords are already safe.** shoes wraps secret-bearing config
   fields in `Redacted<T>` (`src/config/types/redacted.rs`), whose `Debug`
   prints a placeholder, so a config dump into the log does not carry private
   keys. MOBILE.md qualifies this as "handled, mostly" — the type only helps
   where it is applied — so this is a reason not to add our own redaction pass,
   not a guarantee to repeat to users.
3. **What is left is identifying, not secret:** server address and port,
   tunnel addresses, endpoint rebinds. The export ships these verbatim.

## Decisions

| Question | Decision |
|---|---|
| Audience | Shipped feature, release builds, Android + iOS (desktop parked) |
| Capture | Always on at info level, into a bounded rolling file |
| Retention | 1 MiB per segment, 2 segments — between 1 and 2 MiB of history |
| Export | Verbatim, with a one-line caution that the file identifies the server |
| Contents | shoes engine log only; KVN's own Kermit log is out of scope (below) |
| Entry point | Icon top-right on `MainScreen` |

The last two rows were the author's recommendation, approved without
amendment rather than chosen from options.

## Design

### Log source

**Android.** `ShoesSession.start()` calls
`ShoesNative.setLogFile("$filesDir/logs/shoes.log")` before
`ShoesNative.start(...)`. Engine and app share a process, so there is no IPC.

**iOS.** Already writes `shoes-tunnel.log` into the App Group container. No
change beyond rotation.

Two alternatives were considered and rejected. Reading our own logcat needs a
permission the app cannot hold in a release build. An in-memory ring buffer
loses precisely the crash it would be opened to explain.

### Rotation

Rename-then-reopen, because shoes holds an appending handle it will not
release:

1. When `shoes.log` exceeds 1 MiB, rename it to `shoes.log.1`, replacing any
   previous segment.
2. Call `setLogFile` on the original path. shoes opens a fresh file.

POSIX rename keeps the open handle valid, so lines written in the window
between the two steps land in `.1` and are not lost. Ordering matters: reopen
before delete, never truncate a file the engine holds open.

The size check rides on work that already runs — the traffic callback on
Android, stats reporting in `PacketTunnelProvider` on iOS — throttled to once
per 30 s, so the steady-state cost is one `stat`.

**Rotation has to happen in whichever process owns the engine.**
`shoes_set_log_file` rebinds a `OnceLock` inside the calling process, so the
reopen half only works there. On Android that is the app process and the
rotation is Kotlin. On iOS it is the network extension, so the rotation is
Swift in `PacketTunnelProvider` — the app can read and clear, but it cannot
rotate on the extension's behalf.

**Clear truncates; it does not delete.** Unlinking the log while the engine
holds it open would leave shoes appending to a dead inode — the file would read
as empty, the writes would vanish, and nothing would report an error. Truncating
to zero length avoids that without touching the handle at all: `O_APPEND` seeks
to end-of-file on every write, and after a truncate that end is offset zero, so
logging simply resumes at the start of the same inode. So `clear()` truncates
the current segment and deletes `.1`, needs no `setLogFile` call, and works
identically whether the engine is running or stopped — which matters because the
screen is reachable while disconnected, and on iOS because the writer is in
another process entirely.

### Reading from Compose

The file work itself lives in `shared` on kotlinx-io (`0.9.1`, already in the
catalog and already used by `TunnelPing`), so rotation, tail and clear are one
implementation compiled for both platforms and unit-tested against a real
temporary directory rather than a mock:

```kotlin
class LogFileStore(private val dir: Path, private val segmentBytes: Long = 1L shl 20) {
    fun tail(maxBytes: Int = 256 * 1024): String
    fun rotateIfNeeded(): Boolean   // true when a rotation happened
    fun clear()
    fun segments(): List<Path>      // newest first, existing only
}
```

`sharedUI` gets a thin interface for what remains platform-bound:

```kotlin
interface DiagnosticsLog {
    suspend fun tail(maxBytes: Int = 256 * 1024): String
    suspend fun clear()
    suspend fun share()
}
```

**No `IosVpnBridge` change is required**, contrary to the first draft of this
spec. The App Group container is reachable from Kotlin/Native directly —
`NSFileManager.containerURLForSecurityApplicationGroupIdentifier("group.com.github.kvn")`,
the same identifier `VPNManagerBridge.swift:23` and `PacketTunnelProvider.swift:25`
use — and `UIActivityViewController` is equally reachable from `iosMain`. The
Swift Export surface is untouched.

`tail` reads the end of the newest segment only. The viewer never loads 2 MiB
into a composable; export sends whole segments.

### Screen

`Screen.Logs` joins the sealed class and `ScreenSaver` in `App.kt`, following
the existing token pattern (`"logs"`). `BackTopBar`, monospace scrolling text
pinned to the bottom, re-reading the tail every 2 s so a live session follows.
Two actions: Share and Clear.

### Export

Android has **no `FileProvider`** today: this adds the provider entry, an
`xml/file_paths.xml` scoped to the logs directory, and an `ACTION_SEND`
chooser. iOS presents `UIActivityViewController`. Both share the newest
segment plus `.1` when it exists.

New user-visible strings get `de` / `nl` / `ru` entries alongside the existing
106, per project convention.

## Testing

Rotation policy and tail extraction live in `shared` as pure functions over an
injected file abstraction, unit-tested in `commonTest`:

- a log below the cap does not rotate
- a log above the cap rotates, and an existing `.1` is replaced
- a tail request larger than the file returns the whole file
- a tail request smaller than the file returns the end, not the start
- a missing log file reads as empty rather than throwing

Platform I/O, the share sheet and the live-follow behaviour are verified on
the Pixel. They are not unit-testable and the spec does not pretend otherwise.

## Out of scope

Level filtering, search, and a verbose toggle.

**KVN's own Kermit log** is the significant omission. Config-parse failures,
controller state transitions and store writes never reach shoes, so a
support-grade diagnostic eventually wants them. It is excluded here because it
means a second file and a timestamp merge — and on iOS the app and the network
extension are separate processes, so the two logs cannot share one file
without write contention. Adding it later is additive: a second
`DiagnosticsLog` source and a merge at read time.

A verbose toggle via `shoes_set_log_level` is a natural follow-up and
deliberately not bundled: trace-level AmneziaWG logging is heavy enough on a
phone to need its own measurement.
