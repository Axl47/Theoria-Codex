#!/usr/bin/env python3
"""Subsystem docs: each docs/subsystems/*.md stays a complete, true and short map of one subsystem.

A subsystem doc says how one subsystem works today and links the records (docs/adr/) behind each rule. Code cannot
point back at a doc (comments are banned), so a rename, a new record or a superseded one would leave the map
silently wrong. This fails when:

- a doc's `## ` headings are not HEADINGS in order, or it is longer than MAX_LINES;
- a record link `[NNNN](../adr/NNNN-name.md)` names no record or a superseded one, or its text is not the number;
- a live record is linked by no doc, or an "Invariants" bullet links no record;
- a "Code map" bullet breaks the "Applies to" rules of check_adrs.py, which checks it with the same code;
- a backticked name outside the code map and outside fenced blocks is neither an existing path nor made of
  identifiers the code map pins, so backticks always mean "this exists";
- a module in settings.gradle.kts has no path in any code map, or README.md does not link a doc.

With --base, a missing path that git sees as renamed or deleted names its new place, and two notes are printed
that never change the exit status: the docs whose mapped code the change edits (`check_adrs.touched`), and
the docs linking a record the change edits. Notes are indented, as the Main policy workflow expects.
"""

from __future__ import annotations

import argparse
import pathlib
import re
import sys

import check_adrs
from check_adrs import Record

DOCS = pathlib.Path("docs/subsystems")
INDEX = "README.md"
HEADINGS = ["Owns", "Flow", "Invariants", "Threading and lifetime", "Saved data", "More decisions", "Code map"]
CODE_MAP = "Code map"
MAX_LINES = 250
GONE = "drop the line if the code is gone"
RECORD_LINK = re.compile(r"\[([^\]]*)\]\(\.\./adr/([^)\s]+)\)")
FENCED = re.compile(r"^```.*?^```[^\n]*$", re.MULTILINE | re.DOTALL)
BACKTICKED = re.compile(r"`([^`\n]+)`")
MODULE = re.compile(r'^\s*include\(":([^"]+)"\)', re.MULTILINE)
HOW = "see docs/subsystems/README.md"


def docs(root: pathlib.Path) -> list[Record]:
    paths = sorted(path for path in (root / DOCS).glob("*.md") if path.name != INDEX)
    return [Record(str(path.relative_to(root)), path.read_text(encoding="utf-8")) for path in paths]


def linked(doc: Record) -> set[str]:
    """The record file names a doc links."""
    return {target for _, target in RECORD_LINK.findall(doc.text)}


def shape_problems(doc: Record) -> list[str]:
    headings = [line[3:].strip() for line in doc.text.splitlines() if line.startswith("## ")]
    problems = [] if headings == HEADINGS else [f"{doc.name}: its sections must be {', '.join(HEADINGS)}, in that order; {HOW}."]
    if (count := len(doc.text.splitlines())) > MAX_LINES:
        problems.append(f"{doc.name} has {count} lines; the limit is {MAX_LINES}. Move detail into the records it links, or split the subsystem.")
    problems += [
        f"{doc.name}: invariant `- {bullet[:60]}...` links no record. Link the record that guards it, or move the line to another section."
        for bullet in check_adrs.section(doc.text, "Invariants")
        if not RECORD_LINK.search(bullet)
    ]
    return problems


def link_problems(doc: Record, by_name: dict[str, Record]) -> list[str]:
    problems: list[str] = []
    for text, target in RECORD_LINK.findall(doc.text):
        record = by_name.get(target)
        if record is None:
            problems.append(f"{doc.name}: links `../adr/{target}`, which is not a record. Correct the link.")
        elif record.superseded:
            problems.append(f"{doc.name}: links {record.name}, which is superseded. Link the record that replaced it, or drop the link.")
        elif text != record.number:
            problems.append(f"{doc.name}: the link to {record.name} must read [{record.number}], not [{text}].")
    return problems


def code_map_problems(doc: Record, root: pathlib.Path, moved: dict[str, str], deleted: set[str]) -> list[str]:
    if not check_adrs.bullets(doc.text, CODE_MAP):
        return [f"{doc.name}: \"{CODE_MAP}\" names no path; {HOW}."]
    return check_adrs.applies_to_problems(doc, root, moved, deleted, CODE_MAP, GONE)


def backtick_problems(doc: Record, root: pathlib.Path) -> list[str]:
    """A problem for each backticked name outside the code map that is not an existing path or pinned symbols."""
    pinned = {word for bullet in check_adrs.bullets(doc.text, CODE_MAP) for symbol in bullet.symbols for word in check_adrs.IDENTIFIER.findall(symbol)}
    prose = FENCED.sub("", doc.text.split(f"\n## {CODE_MAP}\n")[0])
    problems: list[str] = []
    for name in dict.fromkeys(BACKTICKED.findall(prose)):
        inside = not name.startswith("/") and ".." not in pathlib.PurePath(name).parts
        if inside and (root / name.rstrip("/")).exists():
            continue
        if "/" in name:
            problems.append(f"{doc.name}: `{name}` does not exist. Correct the path, or {GONE}.")
        elif unknown := [word for word in check_adrs.IDENTIFIER.findall(name) if word not in pinned]:
            problems.append(
                f"{doc.name}: `{name}` is backticked, but \"{CODE_MAP}\" pins no `{unknown[0]}`. Add it to a code map line, "
                "or write it without backticks: backticks are for paths and symbols this check can find."
            )
    return problems


def module_problems(found: list[Record], root: pathlib.Path) -> list[str]:
    mapped = {path.split("/")[0] for doc in found for bullet in check_adrs.bullets(doc.text, CODE_MAP) for path in bullet.paths}
    modules = MODULE.findall((root / "settings.gradle.kts").read_text(encoding="utf-8"))
    return [
        f"settings.gradle.kts includes :{module}, but no subsystem doc's \"{CODE_MAP}\" names a path under `{module}/`. Add it to the doc that owns it; {HOW}."
        for module in modules
        if module not in mapped
    ]


def index_problems(found: list[Record], root: pathlib.Path) -> list[str]:
    index = root / DOCS / INDEX
    text = index.read_text(encoding="utf-8") if index.is_file() else ""
    return [
        f"{DOCS / INDEX} does not link {doc.name}; list it there."
        for doc in found
        if f"]({pathlib.PurePath(doc.name).name})" not in text
    ]


def check(root: pathlib.Path, moved: dict[str, str] | None = None, deleted: set[str] | None = None) -> list[str]:
    """Every problem in the subsystem docs under [root], each once."""
    found = docs(root)
    every = check_adrs.records(root)
    by_name = {pathlib.PurePath(record.name).name: record for record in every}
    problems = index_problems(found, root) + module_problems(found, root)
    for doc in found:
        problems += shape_problems(doc) + link_problems(doc, by_name) + code_map_problems(doc, root, moved or {}, deleted or set()) + backtick_problems(doc, root)
    indexed = set().union(*map(linked, found))
    problems += [
        f"{record.name}: no subsystem doc links this record. Link it as [{record.number}] from the doc whose rule it supports; {HOW}."
        for name, record in by_name.items()
        if not record.superseded and name not in indexed
    ]
    return list(dict.fromkeys(problems))


def notes(root: pathlib.Path, revision: str) -> list[str]:
    """The docs to reread: those mapping code this change edits, and those linking a record it edits."""
    changed = check_adrs.changed_lines(root, revision)
    untouched = [doc for doc in docs(root) if doc.name not in changed]
    found: list[str] = []
    if mapping := [doc.name for doc in untouched if check_adrs.touched(doc, root, changed, CODE_MAP)]:
        found.append(f"  note: this change edits code that {', '.join(mapping)} map; reread them and fix any line the change made untrue.")
    for path, change in changed.items():
        name = pathlib.PurePath(path).name
        if change is not None and path.startswith(f"{check_adrs.ADR_DIR}/") and (linking := [doc.name for doc in untouched if name in linked(doc)]):
            found.append(f"  note: this change edits {path}; check the lines linking it in {', '.join(linking)} still say what it says.")
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--base", help="revision that renames, deletions and the notes are found against")
    args = parser.parse_args()
    root = pathlib.Path.cwd()
    moved, deleted = check_adrs.changes(args.base) if args.base else ({}, set())
    problems = check(root, moved, deleted)
    for line in problems + (notes(root, args.base) if args.base else []):
        print(line, file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
