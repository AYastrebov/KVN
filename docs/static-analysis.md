# Static analysis

A pre-commit hook runs the gate on every commit. Run `./gradlew build`,
`./gradlew check`, `./gradlew assemble` or `./gradlew test` in the main Git
checkout to install it automatically. Linked worktrees share that hook.

It is **two** invocations, not one:

```bash
./gradlew ktlintCheck detekt && ./gradlew -p build-logic ktlintCheck detekt
```

`build-logic` is an *included build*, so a root `ktlintCheck detekt` does not
reach it. Running only the root command and concluding the gate is green is a
reliable way to be surprised at commit time — and `build-logic` is where the
build's logic lives, so it is exactly the code that needs checking.

**On hook failure:**

1. **Auto-fixable issues (whitespace, indentation, import order, trailing
   commas):** run `./gradlew :<module>:ktlintFormat` for the module that
   failed, then `git add -u` to re-stage the auto-fixed files, then re-commit.
   **Never a bare `./gradlew ktlintFormat`** — it reformats every Kotlin file
   in the repo (34 files from a 4-file change, once), shifts lines in
   baselined files and reddens the gate on debt nothing touched. To recover
   from one: `git stash push -- <the files you meant to change>`,
   `git checkout -- .`, `git stash pop`, and check `git diff` shows only the
   intended hunks.
2. **Rule violations that ktlintFormat does NOT auto-fix** — including
   `no-wildcard-imports`, `no-unused-imports`, `package-name`, and most
   detekt code smells (`MagicNumber`, `LongMethod`, `TooGenericExceptionCaught`,
   etc.): no auto-fix available. Read the failure output (file:line:rule)
   printed by the hook, or open the detekt report at
   `<module>/build/reports/detekt/detekt.html`, fix by hand, re-stage, commit.
3. **Never bypass with `--no-verify`.** If the gate is wrong, fix the gate;
   if you can't figure out the right fix, stop and ask.

**Baseline policy:** existing violations are absorbed into per-module
baseline files at `<module>/config/baselines/`. Only
`./gradlew regenerateAnalysisBaselines` should regenerate baselines, in a
deliberate "paying down debt" commit — never silently drift them.

That task regenerates *every* module, including ones whose gate was already
green, so read its output before staging. It currently produces a
`desktopApp/config/baselines/` that did not previously exist and contains
nothing but generated protobuf and gRPC DSL code (`DaemonOuterClass`, the
`*Kt.kt` builders) that the check task does not scan. Committing it would
absorb findings nothing was reporting and mask later ones in hand-written
`desktopApp` source, so delete it rather than stage it. Baselines that shrink
are fine: that is debt paid down.

The ktlint baseline keys each suppression by file + line + column, so inserting
or deleting lines in a baselined file un-anchors every entry below the edit and
reddens the gate on violations that were already absorbed. That is not new debt.
Before assuming it is, compare finding counts per rule against the baseline: if
current ≤ baseline for every rule, regenerate and prove it by diffing the
baselines with `line=`/`column=` stripped. If a count went up, that is real new
debt in the new code — fix it rather than letting regeneration absorb it.
detekt's baseline is ID-based and does not have this failure mode.

## When the gate's output looks wrong

Gradle's local build cache is keyed by input *content*, not by project
directory. If a file is byte-identical to one already checked somewhere else —
a git worktree that was built and then removed — ktlint or detekt can replay
that run's cached output, absolute paths from the deleted location included,
with `UP-TO-DATE` as the only clue. Baselined debt can then resurface wholesale
as if it were new. It survives `--stop`, `--no-daemon`, `--no-build-cache` and
killing every daemon; it does not survive `--rerun-tasks`. If a report cites a
path that does not exist on disk, rerun with `--rerun-tasks` before concluding
anything. Avoiding worktrees in this repo avoids the whole class.
