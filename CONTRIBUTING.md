# Contributing to KVN

Thanks for helping. For anything bigger than a fix, open an issue first, so we
can agree on the approach before you spend time on it.

## Reporting a bug

Use the bug report form, and attach the problem report: **Settings → Logs →
Problem report → Copy**. It replaces your servers, addresses and keys with
placeholders. Read it once before posting;
[docs/problem-report.md](docs/problem-report.md) says what it can miss.

Never post a share link, a `.conf` file or the raw log: they contain your
credentials or your server's address. Security problems go through
[SECURITY.md](SECURITY.md) instead.

## Setting up

JDK 17, plus the Android SDK for Android and Xcode for iOS. The engine is
downloaded by the build. [docs/build.md](docs/build.md) has every command.

## Before you open a pull request

```bash
# The tests
./gradlew :shared:allTests :sharedUI:desktopTest :androidApp:testDebugUnitTest :desktopApp:test

# The gate: two commands, because build-logic is a build of its own
./gradlew ktlintCheck detekt && ./gradlew -p build-logic ktlintCheck detekt
```

- A pre-commit hook runs the gate. If it fails, fix the cause; don't
  regenerate a baseline and don't skip the hook
  ([docs/static-analysis.md](docs/static-analysis.md)).
- Changes to shared code must compile for iOS too, which needs a Mac. Say so
  in the pull request if you couldn't run that.
- Say what you tested, and on what device. "It compiles" and "it connects" are
  different claims.
- Text the user sees goes into `sharedUI/src/commonMain/composeResources`, in
  all four languages. A machine translation is fine if you say it is one.

[AGENTS.md](AGENTS.md) has the full conventions, for people and for AI agents.
Its security rules are not negotiable, above all this one: KVN never opens a
local proxy listener.

## Where things are

| Path | What |
|---|---|
| `shared/` | Server models, link parsers, engine config, connection logic |
| `sharedUI/` | The Compose UI for every platform |
| `androidApp/`, `iosApp/`, `desktopApp/` | What is specific to each platform |
| `build-logic/` | Gradle plugins: fetching the engine, packaging |

Changes to the engine itself belong in
[AYastrebov/shoes](https://github.com/AYastrebov/shoes) or, better,
[upstream](https://github.com/cfal/shoes).

By contributing you agree that your work is under the [MIT license](LICENSE).
