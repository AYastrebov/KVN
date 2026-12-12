# Android

The engine runs in-process: `KVNVpnService` drives shoes over JNI
(`com.shoesproxy.ShoesNative`, from the AAR) and hands it the TUN descriptor.

## The service

- `KVNVpnService` is an adapter over `SessionHost` (since 2026-10-30). The
  host decides: whether a session is in progress, when the service may end
  (by start id, so a start already queued keeps it), the rates and when
  ticks count, what `onDestroy` publishes, the system start's bookkeeping,
  the notification's frames and whether each start is sticky. It decides
  from its own record of what it last published, never from
  `VpnStateHolder`, which can carry another instance's Connecting. The
  service turns each intent into a `StartKind` for it and carries out its
  `SessionEffects`: enter the foreground (which Android can refuse), post a
  frame, leave the foreground keeping or removing the notification,
  `stopSelfResult`, publish the state into `VpnStateHolder` for the UI in
  this process, and the log rotation. The service keeps the localized
  strings and the notification channel. The host's decisions and effects
  run on the main thread, with `onStartCommand`, so a post can't race the
  foreground exit; its tests drive it over the real controller and a fake
  `TunnelEngine` (`SessionHostTest`, `SessionHostNotificationTest`). The
  connect pipeline is the shared `TunnelController`: parse, judge the resolver, resolve the
  proxy, generate, order the engine's start and stop — the same state
  machine the desktop runs, with its tests.
- When the user taps Connect, Android may ask for VPN consent. The
  activity's `VpnConsent` view model keeps the link and DNS choice in memory
  across a language change while the dialog is open. Declining the request
  reports `VPN_CONSENT_DENIED` in the app. A system start without consent
  reports `NO_VPN_CONSENT` instead.
- Android starts the service without the app too: the always-on VPN (at
  boot, and whenever the system decides to) arrives with the action
  `android.net.VpnService`, and the restart of the sticky service after its
  process died mid-session arrives with no intent at all. Neither carries a
  mark of its own, so the app marks its own intents with `EXTRA_FROM_APP`
  (`KVNVpnService.startIntent` and `stopIntent`; every sender goes through
  them) and `startKind` takes anything unmarked as the system's (since
  2026-10-27). A system start enters the foreground and hands the
  controller a loader, `TunnelController.start(load)`: the saved snapshot
  is read inside the controller's request (`systemStartTarget`, on the same
  readers as the view model and the desktop tray), so a Connect or a Stop
  from the app while it loads supersedes it by generation like any other
  request. It is ignored while a session is in progress. No server and
  withdrawn VPN consent end the request in an Error carrying a
  `StartFailure`, which the notification and the screen show in the user's
  language. On API 31+ Android may refuse the foreground to a start from
  the background; the start then ends not-sticky, so the refusal cannot
  become a restart loop.
- Android seldom makes the restart after the process died. Checked on
  2026-10-28: 1 restart in 7 kills on an API 35 emulator, none in 5 on a
  Pixel 10 Pro with API 37. The platform's VPN code unbinds from the
  service as soon as the dead process's TUN goes away, before the activity
  manager has handled the death. That unbind fails on the dead process,
  and the failure takes the service off the list `ActiveServices` restarts
  from, so `onStartCommand` never runs, and always-on does not retry on
  its own. After a crash the tunnel stays down until the user connects
  again from the app: with "Block connections without VPN" on, the device
  has no network until then, and without it, traffic goes out directly.
- `AndroidTunnelEngine` is the `TunnelEngine` behind it: it builds the TUN
  from `TunInterface` (both families) and the plan's `dnsServers`
  (`addDnsServer`), marks it unmetered on API 29+ and declares no underlying
  network, so apps behind it see the system default network and its metered
  state (shoes binds no socket to a `Network`, so its traffic follows that
  default too), hands the descriptor to `ShoesSession` — which holds the
  shoes handle and the TUN `ParcelFileDescriptor` — and emits `Running` once
  `ShoesNative.start` has returned a handle, `Traffic` from its callback.
  Engine death is pushed: since shoes 0.9.0 the JNI start takes a stopped
  listener, called with the session id when a session ends without a stop.
  The engine releases that session as a stop would and only then emits
  `Died` with the reason. The controller forgets a dead session without
  stopping it, and a service whose TUN is still established cannot end.
  The listener runs on a shoes thread that must not block, so the engine
  hands the death to a coroutine, and `SessionRegistry` orders it against
  the controller's start and stop: a death that arrives during a start is
  handled once the session is registered, and a stop waits for a death
  being reported, so it is emitted before the controller can start a newer
  session. A death for a session that is no longer the current one is
  dropped. The controller still consumes events asynchronously, so a
  collector lagging behind a whole reconnect could take that death for the
  newer session; that gap is the controller's, the same one every engine
  event has.
  `resolvesProxy` is true: the controller pre-resolves the proxy before the
  TUN is installed (a DNS lookup through a tunnel that does not exist yet
  would loop) and the engine's config carries that literal, hostname kept as
  SNI where TLS or REALITY needs it (`ServerConfig.withResolvedHost`); a
  hostname left in the config made shoes resolve it through the tunnel being
  brought up. `capabilities()` reports `ipv6`, because `TunInterface` routes
  both families, so the plan carries IPv6 rather than dropping it.
- shoes passes every outbound socket to the protect callback, so its
  connection to the proxy stays out of the TUN on every API level; below 33
  that is the only guard. On API 33+ the proxy's literal is also
  `excludeRoute`d from the tunnel, as a second guard. Which address the
  resolver prefers is the shared `resolveProxyHost` (IPv4 first, and for a
  proxy over TCP whose name has several addresses, the first that accepts
  a connection: a pinned literal has no fallback when the first A record
  is dead);
  `ProxyAddress` gives the prefix length by family, `/32` or `/128` — an
  AAAA answer used to be excluded as a `/32` of IPv6 space (see
  `docs/known-issues-ipv6-leak.md`, "What fix 1 broke").
- `ShoesNative.start(yaml, protectCallback, trafficCallback, stoppedListener)`
  takes the `protect`, traffic and stopped lambdas and returns the session id
  that `stop` takes. `ShoesNative.getLastError()` carries the engine's reason
  after a failed start.
- `NetworkObserver` lives in the engine. Every change calls
  `ShoesNative.networkChanged()`, which rebinds a UDP tunnel's endpoint in
  place; a real handover is reported to the controller as
  `EngineEvent.NetworkChanged`, and the controller rebuilds the session — a
  stop and a start on the same plan, minted as a request like any other, so
  a stop or a start the user issues meanwhile supersedes it by generation.
  The engine never restarts a session on its own: every event it emits is
  about the session the controller last started, which is what keeps the
  controller's bookkeeping to one lock and one generation counter.
  WireGuard and AmneziaWG are never rebuilt: the rebind is the whole
  recovery. The UI passes through Connecting during a rebuild.
- The controller stops a live session before it starts another, so a
  terminal state (Disconnected, or an Error) always means the engine is
  down, except for a stop the engine could not confirm, which is its own
  Error ("may still be running"). That is what lets the service end when it
  sees one: a `VpnService` that stops itself with its TUN established keeps
  its system binding and never reaches `onDestroy`. The service demotes from
  foreground (REMOVE, or DETACH on Error so the reason stays in the shade)
  and stops itself. `onRevoke` asks the controller to stop; `onDestroy`
  calls the engine's synchronous `shutdown()` as the safety net, since no
  coroutine can be awaited there, and publishes the unconfirmed-stop Error
  only when the descriptor is known leaked.
- `ShoesSession` keeps what is inherent to Android: `ShoesNative.start` is a
  blocking native call nothing can interrupt, so a stop that lands during it
  is recorded and carried out when the call returns; a stop shoes does not
  confirm within its bound leaks the descriptor rather than closing it, and
  a process-wide latch then refuses every start until the app is restarted.
- The tunnel's addressing (both families captured; v6 carried only through a WireGuard or AmneziaWG peer with a v6 side) lives in `TunInterface.kt`.

## The Quick Settings tile

`VpnTileService` toggles the saved server from the shade. It runs in the
app's process and reads `VpnStateHolder` while the shade is open (a passive
tile, `onStartListening` to `onStopListening`). A process that Android started
only for the tile has no tunnel, so the holder's initial Disconnected is
correct. `tileLook` and `tileTap` are the tested part.

- **Connect** sends `ACTION_START_SAVED` (`StartKind.Saved`). It carries no
  link: the service finds the saved server the way it does for a system start,
  the host ignores the start while a session is in progress, and a start already
  in flight supersedes it by generation. The tile first checks VPN consent and
  that a server exists, and opens the app instead when either is missing: the
  consent dialog needs an activity, and an empty list needs a server. The start
  goes through `startForegroundService`. On the API 36 emulator Android
  allowed it from a cold process (`Background started FGS: Allowed`) on
  2026-12-11. If it is refused, the tile opens the app.
- **Disconnect** is the app's `ACTION_STOP`. Over the lock screen it goes
  through `unlockAndRun`, so that someone holding a locked phone can't put its
  traffic back on the open network. After the unlock the state is checked
  again, because a stop sent to an idle service would only start it.
- Connecting shows the tile as on, so a tap cancels the connect. Disconnecting
  shows it as unavailable, because the service ignores a start until the
  session has ended. The subtitles are the notification's localized strings.
  Without them (on the first frame, or below API 29) Android writes its own
  On or Off.
- The icon is Material Symbols' rounded `shield_lock` (Apache 2.0), the style of
  Android's own tiles: filled when on (`ic_tile_on`), outlined otherwise
  (`ic_tile_off`, also the manifest's icon for the tile picker). The KVN mark
  was tried first. At tile size it read as a logo, not a state, and the label
  already says KVN.
- A long press opens the app (`QS_TILE_PREFERENCES` on `AppActivity`) rather
  than App info.

Nothing else tells the user the tile exists, so on API 33+ the app offers it
once, through Android's own dialog (`TileOffer`, `requestAddTileService`), at
the first Connected it sees while resumed. That is when the tile would have
been useful, and Android asks only while the app is in the foreground. An
answer, a dismissal or a tile that is already added settles the offer (a flag
in the `tile_offer` preferences). An error, such as the app leaving the
foreground, leaves the offer for the next connect.

`VpnService.Builder.setSession` and `setConfigureIntent` are left unset on
purpose. On API 36 they appear only in `com.android.vpndialogs/.ManageDialog`,
which the platform opens for legacy VPNs alone (`VpnConfig.getIntentForStatusPanel`).
Opened from adb, its Configure button was refused as a background activity
launch unless the PendingIntent's creator opts in. Checked on 2026-12-11.

## App languages

`locales_config.xml` (the manifest's `localeConfig`) lists the four languages
KVN ships, so Android 13+ offers them under Settings → Apps → KVN → Language.
The choice becomes the process's default locale, which is what Compose
resources read (`Locale.getDefault()` in 1.13), so the screens, the
notification and the tile follow it, and no AppCompat is needed. Below API 33
the app follows the system language as before. `LocaleConfigTest` keeps the
list equal to `sharedUI`'s `composeResources/values*` directories.

## Descriptor ownership

The host keeps the TUN fd. shoes runs under `DevicePolicy::BorrowedFd` and
never closes it. Close it only after `ShoesNative.stop` returns `true`; `false`
(since shoes 0.2.18) means the engine may still be reading the descriptor, and
the fd is deliberately leaked rather than closed.

## Backups

KVN's data stays out of cloud backup and device-to-device transfer
(`allowBackup="false"` plus `data_extraction_rules.xml` and
`full_backup_content.xml`, which exclude every domain), because the saved
servers are encrypted under a Keystore key that is never backed up: a restored
store can't be decrypted, so it came back as an empty server list while the
credentials and the engine log had already left the device. On Android 12+
device transfer can ignore `allowBackup="false"` (Android's Auto Backup page),
and on an API 35 emulator it still called KVN's backup agent, so the
`<device-transfer>` rules are what keep it empty.

## Building and shipping

The AAR ships `arm64-v8a`, `armeabi-v7a` and `x86_64` (since shoes 0.2.10), so
the stock x86_64 emulator image works; there is no 32-bit x86 slice. Other
dependencies do ship one, so `androidApp` pins `ndk.abiFilters` to exactly the
three the engine has — without it the APK grows a `lib/x86/` directory holding
every native library *except* `libshoes.so`, installs happily on a 32-bit x86
image, and dies in `System.loadLibrary("shoes")` at startup. Refusing to
install is the honest failure. The XCFramework ships the iOS device and Apple
Silicon simulator slices.

`minSdk` is 26, not the 21 the AAR declares, because on Android 7 the same
`loadLibrary` fails (`docs/shoes-upstream-issues.md`, §10). API 26, 30 and 32
were run on emulators on 2026-10-28, over VLESS REALITY and AmneziaWG.

Release builds are signed from a keystore that is deliberately not in the
repository: `*.jks` is gitignored and the password lives in
`local.properties`, so a checkout alone cannot sign anything claiming to be
KVN. A machine without the keystore still builds — `release` comes out
unsigned rather than failing configuration, which keeps `assembleDebug`, the
tests and the gate working on CI and fresh clones.

Signing needs the keystore and its three secrets, from either of two places,
neither of which involves 1Password unless you choose it:

- **`local.properties`** — `kvn.release.storeFile` (a path to the `.jks`),
  `kvn.release.storePassword`, `kvn.release.keyAlias`,
  `kvn.release.keyPassword`. The original arrangement, and it wins whenever
  the keystore file it names exists.
- **Environment variables** — `KVN_RELEASE_KEYSTORE_BASE64` (the `.jks`,
  base64-encoded), `KVN_RELEASE_STORE_PASSWORD`, `KVN_RELEASE_KEY_ALIAS`,
  `KVN_RELEASE_KEY_PASSWORD`, set by whatever you like: a CI secret store, a
  shell `export`, a password manager. The build decodes the keystore to
  `.gradle/kvn-signing/release.jks`, owner-only (gitignored, kept by
  `clean`), and signs with it.

With neither, `release` is unsigned, as above. Whatever the source, check the
result with `apksigner verify --print-certs`: the certificate's SHA-256 is
`47f8e30f1521c12f7d88273b964f3c314436ec7dbfbb6d2371c96a22c82379c7` on every
build testers can upgrade.

**One convenient source: 1Password.** The maintainer keeps the four variables
in a 1Password Environment, which is also the keystore's backup — lose every
copy and no later build can update an installed KVN. With the 1Password CLI
2.41 or later, signed in to the account:

```bash
op run --environment=<environment-id> -- ./gradlew :androidApp:assembleRelease
```

The ID is under Developer → View Environments → Manage environment → Copy
environment ID. Without the CLI,
mount the Environment as a local `.env` at the repository root from the
desktop app (macOS or Linux) and load it into the shell:

```bash
(set -a; . ./.env; set +a; ./gradlew :androidApp:assembleRelease)
```

`.env` is gitignored; it is a pipe the desktop app serves, not a file with
the secrets in it. Gradle reads neither — the variables arrive in its
environment, exactly as from any other source. `versionCode` is the
commit count (docs/build.md, "Versions"), so every later build from master
upgrades the one before it; a lower one would be a downgrade, and recovering
means an uninstall, which costs the tester their saved servers.

### R8

The release build is shrunk by R8 with obfuscation and optimization off
(`androidApp/proguard-rules.pro`). R8 removes the code nothing reaches, which
took the DEX from 36.9 MB in three files to 9.3 MB in two, and every class,
method, file and line keeps its source name, so a stack trace from a tester,
or a crash entry in the shared engine log, reads without a mapping file. With
either optimization or obfuscation on, R8 replaces line numbers with positions
that only its mapping file can read back, and nothing here archives one. The
debug build is not shrunk.

KVN writes two rules of its own; the other libraries that need rules carry
them in their artifacts (kotlinx.serialization, coroutines, OkHttp).

The first is `-keep class com.shoesproxy.** { *; }`. AGP's default rules keep
`ShoesNative`'s `native` methods by name, but shoes calls the three callback
interfaces (`SocketProtector.protect`, `TrafficListener.onTrafficUpdate`,
`StoppedListener.onStopped`) from Rust by name, and no Kotlin code calls them,
so without the rule R8 strips the methods from the interfaces and from the
app's lambdas, and no session can connect. The AAR carries the
rule itself since shoes 0.10.2 (`docs/shoes-upstream-issues.md`, §14); KVN keeps
its copy, which `ReleaseKeepRulesTest` pins.

The second is `-keep class * implements
com.google.firebase.components.ComponentRegistrar { void <init>(); }`, for the
QR scanner. ML Kit registers its components through Firebase's
`ComponentDiscovery`, which reads registrar class names from the manifest and
instantiates them by reflection. The rule inside firebase-components 16.1.0,
the version ML Kit pulls in, keeps those classes but not their constructors:
it predates R8's full mode, where a kept class keeps no members. Newer
firebase-components releases ship the line above, so KVN carries it until ML
Kit moves to one. Without it the first device run of a shrunk build crashed
on "Scan QR Code" with a `NullPointerException` inside
`GmsBarcodeScanning.getClient`, and the real cause was one warning at app
start, `ComponentDiscovery: Could not instantiate
com.google.mlkit.common.internal.CommonComponentRegistrar`.

`ReleaseKeepRulesTest` pins both lines, and the shoes one against every class
the AAR ships. R8 runs in no unit test and in no debug build, so a changed
rule is proven by `assembleRelease`, by reading what it removed
(`androidApp/build/outputs/mapping/release/usage.txt` lists every class and
member R8 dropped; a class listed with only its `<init>()` under it, next to
code that loads it by name, is the registrar pattern), by reading the APK
(`apkanalyzer dex packages --defined-only` must list `protect`,
`onTrafficUpdate` and `onStopped` on the interfaces and on their
`ShoesSession$sam$…` wrappers), and by a device run: connect, traffic, a
network switch, disconnect, on each transport, and every screen that reaches
a library through reflection, the QR scanner first.

## Crashes

There is no crash reporting, by choice. An uncaught exception is appended to
the engine log before Android ends the process: `KvnApplication` installs
`CrashLog`'s handler as the first thing it does, and the handler hands the
crash on to the handler that was there before, so the process still dies and
the system dialog still shows. The entry (the time, the app and Android
versions, the thread, the stack trace with its causes) sits at the end of the
log the Logs screen shows and shares, so a tester's "it closed" comes with the
trace. A native crash inside `libshoes.so` never reaches a Java handler, and
the shoes release ships no symbols for its tombstone.
