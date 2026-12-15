# Subsystem docs

One short doc per subsystem, saying how it works today: what it owns, the path a request takes through it, the
rules a change must keep, and the records behind those rules. Read the doc for the area you are about to change.
When your change makes a line untrue, fix the line in the same change.

| Doc | Covers |
| --- | --- |
| [sources.md](sources.md) | Shared contracts in `core-domain`, provider adapters, request and credential rules, custom sites, browser checks |
| [persistence.md](persistence.md) | The Room database, state files, profiles, backup and restore, statistics storage |
| [series.md](series.md) | The extension host, Series, chapters and episodes, the series download queue, background checks |
| [media.md](media.md) | HTTP clients, the media spool, caches, player pools, GIF and Ugoira decoding, media diagnostics |
| [feed.md](feed.md) | Feeds and grids, cards and when they play, Search and its composer, filters, triage |
| [viewer.md](viewer.md) | The Viewer: paging, gestures, chrome, prefetch, episode playback, the reader, trails, queue, Channel |
| [library.md](library.md) | Codices, likes, follows, saved searches, saving, History, downloads and offline copies |
| [discovery.md](discovery.md) | For You, tag affinity, creators, the picture tagger and its models |
| [shell.md](shell.md) | Startup, the shell and navigation, Settings, Undo, the updater, app lock, the benchmark and Detekt modules |

To find the doc for a file, search for its folder: `grep -l 'feature-library/' docs/subsystems/*.md`.

## What goes where

A doc states a rule in one or two lines. Why the rule exists, what was measured and what was rejected belong in a
record (`docs/adr/`), which the line links. A doc carries no history: when a rule changes, rewrite the line. A
line that needs more than three lines is a record.

## Format

A title, a summary of two to four lines, then these sections in this order:

- `Owns`: the state, resources and behaviour this subsystem is the only owner of, and what it leaves to others.
- `Flow`: the main paths through it, as numbered steps.
- `Invariants`: the rules a change must keep, grouped under `###` topics. Every line links the record that explains
  and guards it. A rule with no record goes in another section, or gets a record.
- `Threading and lifetime`: which scope or thread owns the work, and who cancels it.
- `Saved data`: what it persists and under which rule, or `None.`
- `More decisions`: the subsystem's other records, grouped by topic, one line per topic.
- `Code map`: where the code is, in the grammar of a record's `Applies to`:
  `` `path`[, `path`]: `Symbol`, `Owner.member` ``. Prefer a package folder to a file, so that splitting a file
  does not break the line.

Link a record by its file, with its number as the text: `[0119](../adr/0119-video-player-tuning.md)`.

Backticks mean "this exists". Outside the code map, a backticked name must be an existing path or be made of
symbols the code map lists. Write platform names, values and commands without backticks, or in a fenced block.

A doc stays under 250 lines. When it would grow past that, move detail into a record.

## Check

`scripts/check_subsystems.py` runs with the other policy checks (`scripts/policy_checks.sh`, the pre-push hook
and CI). It fails when:

- a doc's sections differ from the list above, or it is over 250 lines;
- a record link names no record or a superseded one, or its text is not the record's number;
- a live record is linked by no doc, or an `Invariants` line links none;
- a code map path does not exist, or a symbol is not in the files on its line;
- a backticked name outside the code map is neither an existing path nor made of code map symbols;
- a module in `settings.gradle.kts` appears in no code map, or this file does not link a doc.

On push it also prints notes that never fail: the docs whose mapped code the change edits, and the docs that link
a record the change edits. Reread those docs before pushing.
