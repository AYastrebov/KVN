# KVN — Claude Code

@AGENTS.md

The project instructions live in `AGENTS.md`, the open format every agent
reads (https://agents.md), so that Claude, Gemini in Android Studio and the
rest all work from one copy. This file only imports it.

An import rather than the symlink agents.md suggests: the MSI is packaged on
Windows, and git on Windows without `core.symlinks` checks a symlink out as a
text file holding the word `AGENTS.md`, which would then be the whole of
Claude's instructions.

Add a line here only if it applies to Claude Code and to no other agent.
