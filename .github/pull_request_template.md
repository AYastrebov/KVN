## What changed and why

<!-- Link the issue if there is one. Leave out real server addresses, share links and keys. -->

## What you tested

<!-- What you ran or tried, and on which device and system. "It compiles" and "it connects" are different claims: say which one you mean, and what you could not check. -->

## Checklist

- [ ] The tests of every module I touched pass
- [ ] Both gates pass: `./gradlew ktlintCheck detekt` and `./gradlew -p build-logic ktlintCheck detekt`
- [ ] Shared code compiles for iOS too, or I said above that I couldn't check
- [ ] New text the user sees is in all four languages

<!-- The details are in CONTRIBUTING.md. Security problems go through SECURITY.md, not a pull request. -->
