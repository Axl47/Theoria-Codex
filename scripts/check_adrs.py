#!/usr/bin/env python3
"""ADR integrity: every record's "Applies to" and "Guarded by" sections still point at real code.

Code cannot point back to the ADRs that govern it (comments are banned), so a rename or deletion would leave a
record silently stale. Each bullet in either section reads `path`[, `path` ...][: `symbol`, `symbol` ...]: the
backticked paths before the first colon, the backticked symbols after it, and prose around them ignored. A
bullet with no backticked path before its first colon is prose and is skipped. A path without a module
directory resolves against the directories of the bullet's previous path.

"Applies to": a directory stands for every file under it, and a symbol is found when each identifier in it
(`Owner.member` holds two) appears as a whole word in one of the bullet's files.

"Guarded by" names the guards that keep the record's promises, so deleting, renaming, disabling or untagging one
fails here and names the record. Its paths are files, and each line with a path names at least one symbol. In a
test file (TEST_FILE) each symbol is a test's exact name: declared once in the bullet's files, run (`runs`) and
tagged with the record's number (`tags`); Python files are read with `ast`. Any other file is a source guard: a symbol without whitespace follows
the "Applies to" rule, and one with whitespace is source text (`pinned`). A line that names no path must start
"Left to prose:" and give a reason, so a forgotten backtick cannot turn a guard into prose. A section with no
bullet fails. Every live record has the section unless docs/adr/unguarded.txt lists it (`unguarded_problems`), a
list that only shrinks: with --base, a name the base's copy does not hold fails (`unguarded_growth`). In reverse, every tagged test in the tracked test files must be listed by the live record
its tag names, and a name that looks tagged but is not fails. Superseded records are skipped.

No two records share a number, except the pairs in GRANDFATHERED_DUPLICATES that predate this rule
(`duplicate_number_problems`), and every other Markdown file in docs/adr besides DOCUMENTS must be named as a record,
since the other checks read only records (`misnamed_problems`).

With --base, a missing path that git sees as renamed or deleted since that revision gets an indented line naming
its new path, so the PR that moved the file names the records to update. --base also prints notes that never
change the exit status: the records whose "Applies to" symbols the change's edited lines name or fall inside
(`touched`), and guard tests edited while their record was not (`guard_edits`), saying when governed code changed
too. Notes are indented, like every line the Main policy workflow must not count as a violation.
"""

from __future__ import annotations

import argparse
import ast
import collections
import collections.abc
import pathlib
import re
import subprocess
import sys
from dataclasses import dataclass

ADR_DIR = pathlib.Path("docs/adr")
ADR_NAME = re.compile(r"\d{4}(?:-[a-z0-9]+)+\.md")
DOCUMENTS = {"README.md", "template.md"}
IDENTIFIER = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")
TEST_FILE = re.compile(r".*/src/(?:test|androidTest|sharedTest)\w*/.*\.(?:kt|java)|scripts/tests/test_[^/]*\.py")
DECLARATION = re.compile(
    r"\s*(?:@[\w.]+(?:\([^)]*\))?\s+)*(?:(?:public|protected|private|internal|override|open|final|static|suspend)\s+)*"
    r"(?:fun|void)\s+(?:`([^`\n]+)`|([A-Za-z_]\w*))\s*\("
)
KOTLIN_TAG = re.compile(r"\(ADR (\d{4}(?:, \d{4})*)\)$")
PYTHON_TAG = re.compile(r"(?:_adr_\d{4})+$")
MALFORMED_TAG = re.compile(r"\(ADR|_adr_\d", re.IGNORECASE)
TEST_ANNOTATION = re.compile(r"@(?:[\w.]+\.)?Test\b(\s*\([^)]*\))?")
IGNORE_ANNOTATION = re.compile(r"@(?:[\w.]+\.)?Ignore\b")
PYTHON_SKIPS = {"skip", "skipIf", "skipUnless", "expectedFailure"}
PYTHON_FUNCTIONS = (ast.FunctionDef, ast.AsyncFunctionDef)
DECLARED = re.compile(r"\b(?:fun|void|class|object|interface)\s")
TYPE_DECLARATION = re.compile(r"\s*(?:@[\w.]+(?:\([^)]*\))?\s+)*(?:[a-z]+\s+)*(?:class|object|interface)\s")
TOKEN = re.compile(r"\w+|\n|[^\w\s]")
PIN_END = {"{", "=", "(", ")"}
PROSE = "Left to prose:"
UNGUARDED = ADR_DIR / "unguarded.txt"
GRANDFATHERED_DUPLICATES = frozenset({
    "0217-trail-steps-removed-and-added-by-hand.md",
    "0217-viewer-auto-advance-dwell.md",
    "0218-editing-saved-searches.md",
    "0218-tab-headers-hide-on-scroll.md",
    "0220-followed-check-failure-list.md",
    "0220-screens-leave-as-one-opaque-unit.md",
    "0236-app-entry-never-waits-on-the-updater.md",
    "0236-spool-lock-scope.md",
    "0237-release-discovery-is-cached-bounded-and-owned-once.md",
    "0237-spool-discard.md",
    "0241-creator-role-is-derived.md",
    "0241-single-job-slots-record-before-starting.md",
})
SIGNATURE_CHANGED = "the signature this record pins has changed: restore it, or edit the record if the decision changed."
GONE = "mark the record superseded if the code is gone (docs/adr/README.md)"


@dataclass(frozen=True)
class Bullet:
    paths: list[str]
    symbols: list[str]


@dataclass(frozen=True)
class Record:
    name: str
    text: str

    @property
    def number(self) -> str:
        return pathlib.PurePath(self.name).name[:4]

    @property
    def superseded(self) -> bool:
        return re.search(r"^Status: Superseded", self.text, re.MULTILINE) is not None


def section(text: str, heading: str) -> list[str]:
    """The bullets of a record's section titled [heading], continuation lines joined."""
    bullets: list[str] = []
    inside = False
    for line in text.splitlines():
        if line.startswith("## "):
            inside = line.strip() == f"## {heading}"
        elif inside and line.startswith("- "):
            bullets.append(line[2:])
        elif inside and line[:1].isspace() and line.strip() and bullets:
            bullets[-1] += " " + line.strip()
    return bullets


def parse_bullet(bullet: str) -> Bullet:
    parts = bullet.split("`")
    code = [index for index in range(1, len(parts), 2)]
    colon = next((index for index in range(0, len(parts), 2) if ":" in parts[index]), len(parts))
    return Bullet(
        paths=[parts[index] for index in code if index < colon],
        symbols=[parts[index] for index in code if index > colon],
    )


def bullets(text: str, heading: str) -> list[Bullet]:
    """The parsed bullets of a section that name at least one path; prose bullets are left out."""
    return [bullet for bullet in map(parse_bullet, section(text, heading)) if bullet.paths]


def candidates(path: str, previous: pathlib.Path | None, root: pathlib.Path) -> list[pathlib.Path]:
    """Where [path] may live: the repository root first, then each ancestor of [previous]'s directory."""
    found = [root / path.rstrip("/")]
    if previous is not None:
        found += [directory / path.rstrip("/") for directory in previous.parents if directory.is_relative_to(root) and directory != root]
    return found


def missing_path_message(adr: str, path: str, places: list[str], moved: dict[str, str], deleted: set[str], gone: str = GONE) -> str:
    message = f"{adr}: `{path}` does not exist. Correct the path, or {gone}."
    if old := next((place for place in places if place in moved), None):
        return f"{message}\n  It moved to `{moved[old]}` in this change; point the line there."
    if any(place in deleted for place in places):
        return f"{message}\n  It was deleted in this change; point the line at what replaced it, or {gone}."
    return message


def resolve(bullet: Bullet, adr: str, root: pathlib.Path, moved: dict[str, str], deleted: set[str], gone: str = GONE) -> tuple[list[pathlib.Path], list[str]]:
    """The existing places a bullet's paths name, and a problem for each path that does not exist."""
    found: list[pathlib.Path] = []
    problems: list[str] = []
    previous: pathlib.Path | None = None
    for path in bullet.paths:
        places = candidates(path, previous, root)
        resolved = next((place for place in places if place.exists()), None)
        if resolved is None:
            relative = [str(place.relative_to(root)) for place in places]
            problems.append(missing_path_message(adr, path, relative, moved, deleted, gone))
            previous = next((root / place for place in relative if place in moved or place in deleted), previous or places[0])
            continue
        previous = resolved
        found.append(resolved)
    return found, problems


def missing_words(symbol: str, source: str) -> list[str]:
    words = set(IDENTIFIER.findall(source))
    return [word for word in IDENTIFIER.findall(symbol) if word not in words]


def applies_to_problems(
    record: Record, root: pathlib.Path, moved: dict[str, str], deleted: set[str], heading: str = "Applies to", gone: str = GONE
) -> list[str]:
    problems: list[str] = []
    for bullet in bullets(record.text, heading):
        places, missing = resolve(bullet, record.name, root, moved, deleted, gone)
        problems += missing
        if missing:
            continue
        files = [file for place in places for file in (sorted(f for f in place.rglob("*") if f.is_file()) if place.is_dir() else [place])]
        source = "\n".join(file.read_text(encoding="utf-8", errors="replace") for file in files)
        where = ", ".join(f"`{path}`" for path in bullet.paths)
        problems += [
            f"{record.name}: `{symbol}` is not in {where}. Rename it here or move it to the file that now holds it."
            for symbol in bullet.symbols
            if missing_words(symbol, source)
        ]
    return problems


def tags(name: str) -> list[str]:
    """The record numbers a test name carries: `... (ADR 0008, 0022)` in Kotlin, `test_..._adr_0008_adr_0022` in Python."""
    if match := KOTLIN_TAG.search(name):
        return match.group(1).split(", ")
    if match := PYTHON_TAG.search(name):
        return re.findall(r"\d{4}", match.group())
    return []


def python_tree(text: str) -> ast.Module | None:
    try:
        return ast.parse(text)
    except (SyntaxError, ValueError):
        return None


def declarations(text: str, python: bool = False) -> list[tuple[str, int]]:
    """Each function declared in a Kotlin, Java or Python file: its name and line index.

    Python is parsed, and a file that does not parse declares nothing. Kotlin and Java declarations must start a
    line, which keeps out one quoted mid-line in a string literal, but one that starts a line inside a multi-line
    string, such as a test fixture, is still read.
    """
    if python:
        tree = python_tree(text)
        return sorted((node.name, node.lineno - 1) for node in ast.walk(tree) if isinstance(node, PYTHON_FUNCTIONS)) if tree else []
    return [
        (match.group(1) or match.group(2), index)
        for index, line in enumerate(text.splitlines())
        if (match := DECLARATION.match(line))
    ]


def indent(line: str) -> int:
    return len(line) - len(line.lstrip())


def annotations(lines: list[str], index: int) -> str:
    """The annotations or decorators of the declaration at [index]: those before it on its line and on the lines
    above, across blank lines and multi-line annotations (a line starting `)` continues up to the `@` line at its
    indentation, every line between indented deeper)."""
    found = [DECLARED.split(lines[index], maxsplit=1)[0]]
    above = index - 1
    while above >= 0:
        line = lines[above].strip()
        if line.startswith(")"):
            start = above - 1
            while start >= 0 and (not lines[start].strip() or indent(lines[start]) > indent(lines[above])):
                start -= 1
            if start < 0 or not lines[start].strip().startswith("@") or indent(lines[start]) != indent(lines[above]):
                break
            found += lines[start:above + 1]
            above = start - 1
        elif not line or line.startswith("@"):
            found.append(line)
            above -= 1
        else:
            break
    return " ".join(found)


def skipped(node: ast.ClassDef | ast.FunctionDef | ast.AsyncFunctionDef) -> bool:
    """Whether a decorator's final name, as in `@skip`, `@unittest.skipIf(...)` or `@ut.expectedFailure`, skips [node]."""
    for decorator in node.decorator_list:
        target = decorator.func if isinstance(decorator, ast.Call) else decorator
        name = target.attr if isinstance(target, ast.Attribute) else target.id if isinstance(target, ast.Name) else ""
        if name in PYTHON_SKIPS:
            return True
    return False


def runs(path: pathlib.Path, lines: list[str], index: int) -> bool:
    """Whether the test declared at [index] runs.

    Kotlin or Java: `@Test` without an `expected` argument and no `@Ignore` on it or on any enclosing type. Python:
    a `test_` function directly in a class with a base, with no skip or expected-failure decorator on either.
    """
    if path.suffix == ".py":
        tree = python_tree("\n".join(lines))
        return tree is not None and any(
            node.lineno - 1 == index and node.name.startswith("test_") and not skipped(owner) and not skipped(node)
            for owner in ast.walk(tree)
            if isinstance(owner, ast.ClassDef) and owner.bases
            for node in owner.body
            if isinstance(node, PYTHON_FUNCTIONS)
        )
    marks = annotations(lines, index)
    test = TEST_ANNOTATION.search(marks)
    if test is None or re.search(r"\bexpected\s*=", test.group(1) or "") or IGNORE_ANNOTATION.search(marks):
        return False
    depth = indent(lines[index])
    for above in range(index - 1, -1, -1):
        if indent(lines[above]) < depth and TYPE_DECLARATION.match(lines[above]):
            depth = indent(lines[above])
            if IGNORE_ANNOTATION.search(annotations(lines, above)):
                return False
    return True


def test_guard_problems(record: Record, files: list[pathlib.Path], root: pathlib.Path, symbol: str) -> list[str]:
    texts = {file: file.read_text(encoding="utf-8", errors="replace") for file in files}
    found = [(file, index) for file, text in texts.items() for name, index in declarations(text, file.suffix == ".py") if name == symbol]
    where = ", ".join(f"`{file.relative_to(root)}`" for file in files)
    if not found:
        return [f"{record.name}: guard `{symbol}` is not a test named exactly that in {where}: restore the test with its name and tag, or point the record at its new name."]
    if len(found) > 1:
        return [f"{record.name}: guard `{symbol}` is declared more than once in {where}; give each test its own name."]
    file, index = found[0]
    problems: list[str] = []
    if not runs(file, texts[file].splitlines(), index):
        problems.append(
            f"{record.name}: guard `{symbol}` in `{file.relative_to(root)}` does not run; a guard needs @Test without `expected` and no @Ignore "
            "on it or its class, or a Python test_ method of a class without a skip decorator."
        )
    if record.number not in tags(symbol):
        problems.append(
            f"{record.name}: guard `{symbol}` does not carry this record's tag; end its name with (ADR {record.number}) in Kotlin "
            f"or _adr_{record.number} in Python, so its failure names the record."
        )
    return problems


def source_guard_problems(record: Record, bullet: Bullet, files: list[pathlib.Path], root: pathlib.Path) -> list[str]:
    texts = [file.read_text(encoding="utf-8", errors="replace") for file in files]
    where = ", ".join(f"`{file.relative_to(root)}`" for file in files)
    problems: list[str] = []
    for symbol in bullet.symbols:
        if tags(symbol):
            problems.append(f"{record.name}: guard `{symbol}` is a tagged test name in a file that is not a test source set; name the test's file.")
        elif any(character.isspace() for character in symbol):
            if not any(pinned(symbol, text) for text in texts):
                problems.append(f"{record.name}: `{symbol}` is not in {where}; {SIGNATURE_CHANGED}")
        elif missing_words(symbol, "\n".join(texts)):
            problems.append(f"{record.name}: guard `{symbol}` is not in {where}. Restore it, or point the record at its new name.")
    return problems


def tokens(text: str) -> list[str]:
    """[text]'s words, newlines and punctuation characters, without a trailing `,` before `)`."""
    kept: list[str] = []
    following = ""
    for token in reversed(TOKEN.findall(text)):
        if token != "," or following != ")":
            kept.append(token)
        if token != "\n":
            following = token
    return kept[::-1]


def pinned(pin: str, text: str) -> bool:
    """Whether source text [pin] appears in [text] token for token, whatever its line breaks.

    The match must start a line, so a modifier or annotation added on that line fails, and end before `{ = ( )`,
    or at the end of its line or the file when the next line does not start with `:`. So an
    added nullability, type argument, qualifier, return type or supertype fails, and a parameter that another
    follows is pinned with its comma.
    """
    want = [token for token in tokens(pin) if token != "\n"]
    found = tokens(text)
    words = [index for index, token in enumerate(found) if token != "\n"]
    for start in range(len(words) - len(want) + 1):
        first = words[start]
        if found[first] != want[0] or (first > 0 and found[first - 1] != "\n"):
            continue
        run = words[start:start + len(want)]
        if [found[index] for index in run] == want and pin_ends(found, run[-1] + 1):
            return True
    return False


def pin_ends(found: list[str], after: int) -> bool:
    """Whether a pinned run may end before token [after] of [found]."""
    following = found[after] if after < len(found) else "\n"
    if following == "\n":
        return next((token for token in found[after:] if token != "\n"), "") != ":"
    return following in PIN_END


def guarded_by(record: Record, root: pathlib.Path, moved: dict[str, str], deleted: set[str]) -> tuple[list[str], list[tuple[str, str]]]:
    """The record's "Guarded by" problems, and the (file, test name) pairs it lists as test guards."""
    if not has_guards(record):
        return [], []
    lines = section(record.text, "Guarded by")
    if not lines:
        return [f"{record.name}: \"Guarded by\" lists nothing. Name a guard, or say why the record is left to prose (docs/adr/README.md)."], []
    problems: list[str] = []
    for line in lines:
        bullet = parse_bullet(line)
        if bullet.paths and not bullet.symbols:
            problems.append(f"{record.name}: \"Guarded by\" line `- {line}` names no guard. Name the test or the source text after the colon.")
        elif not bullet.paths and not line.startswith(PROSE):
            problems.append(f"{record.name}: \"Guarded by\" line `- {line}` names no backticked path. Name the guard's file, or start the line with \"{PROSE}\".")
        elif not bullet.paths and not line.removeprefix(PROSE).strip():
            problems.append(f"{record.name}: \"{PROSE}\" gives no reason. Say why no machine can check the rest of the record.")
    listed: list[tuple[str, str]] = []
    for bullet in bullets(record.text, "Guarded by"):
        files, missing = resolve(bullet, record.name, root, moved, deleted)
        problems += missing
        if missing:
            continue
        if folders := [file for file in files if file.is_dir()]:
            problems += [f"{record.name}: guard path `{folder.relative_to(root)}` is a directory; name the file that holds the guard." for folder in folders]
            continue
        tests = [TEST_FILE.fullmatch(file.relative_to(root).as_posix()) is not None for file in files]
        if all(tests):
            for symbol in bullet.symbols:
                problems += test_guard_problems(record, files, root, symbol)
                listed += [(file.relative_to(root).as_posix(), symbol) for file in files]
        elif any(tests):
            problems.append(f"{record.name}: a \"Guarded by\" line mixes test and source files; list them on separate lines.")
        else:
            problems += source_guard_problems(record, bullet, files, root)
    return problems, listed


def untracked_tags(records: list[Record], listed: set[tuple[str, str, str]], test_files: list[str], root: pathlib.Path) -> list[str]:
    """A problem for each tagged test in [test_files] that the record its tag names does not list."""
    by_number = collections.defaultdict(list)
    for record in records:
        by_number[record.number].append(record)
    problems: list[str] = []
    for path in test_files:
        for name, _ in declarations((root / path).read_text(encoding="utf-8", errors="replace"), path.endswith(".py")):
            if not tags(name) and MALFORMED_TAG.search(name):
                problems.append(
                    f"{path}: test `{name}` has a malformed ADR tag; end a backticked Kotlin name with (ADR NNNN) "
                    "and any other name with _adr_NNNN."
                )
            for number in tags(name):
                live = [record for record in by_number[number] if not record.superseded]
                if any((record.name, path, name) in listed for record in live):
                    continue
                if live:
                    owners = " or ".join(record.name for record in live)
                    problems.append(f"{path}: test `{name}` carries the tag of {owners}, which does not list it under \"Guarded by\". List it there, or drop the tag.")
                elif by_number[number]:
                    problems.append(f"{path}: test `{name}` guards a superseded record (ADR {number}); move the guard to the record that replaced it, or drop the tag.")
                else:
                    problems.append(f"{path}: test `{name}` carries the tag of ADR {number}, which does not exist. Correct the tag.")
    return problems


def records(root: pathlib.Path) -> list[Record]:
    paths = sorted(path for path in (root / ADR_DIR).glob("*.md") if ADR_NAME.fullmatch(path.name))
    return [Record(str(path.relative_to(root)), path.read_text(encoding="utf-8")) for path in paths]


def has_guards(record: Record) -> bool:
    return re.search(r"^## Guarded by\s*$", record.text, re.MULTILINE) is not None


def misnamed_problems(root: pathlib.Path) -> list[str]:
    """A problem for each Markdown file in docs/adr that is neither a record nor one of DOCUMENTS."""
    return [
        f"{path.relative_to(root)}: rename it NNNN-kebab-case-title.md; the check skips any other name (docs/adr/README.md)."
        for path in sorted((root / ADR_DIR).glob("*.md"))
        if path.name not in DOCUMENTS and not ADR_NAME.fullmatch(path.name)
    ]


def duplicate_number_problems(every: list[Record]) -> list[str]:
    """A problem for each number two records share, unless every record holding it is in GRANDFATHERED_DUPLICATES."""
    by_number = collections.defaultdict(list)
    for record in every:
        by_number[record.number].append(record.name)
    return [
        f"{' and '.join(names)} share number {number}: renumber the one this change adds to the highest number plus one (docs/adr/README.md)."
        for number, names in by_number.items()
        if len(names) > 1 and any(pathlib.PurePath(name).name not in GRANDFATHERED_DUPLICATES for name in names)
    ]


def unguarded_names(root: pathlib.Path) -> list[str]:
    path = root / UNGUARDED
    return path.read_text(encoding="utf-8").split() if path.is_file() else []


def unguarded_problems(live: list[Record], root: pathlib.Path) -> list[str]:
    """Problems with docs/adr/unguarded.txt, the sorted names of live records that do not list guards yet."""
    names = unguarded_names(root)
    by_name = {pathlib.PurePath(record.name).name: record for record in live}
    problems = [f"{UNGUARDED}: names are not sorted; sort them."] if names != sorted(names) else []
    for name in names:
        if name not in by_name:
            problems.append(f"{UNGUARDED}: `{name}` is not a live record; remove it.")
        elif has_guards(by_name[name]):
            problems.append(f"{by_name[name].name} has a \"Guarded by\" section; remove it from {UNGUARDED}.")
    problems += [
        f"{record.name}: add a \"Guarded by\" section naming a guard, or a `{PROSE}` line saying why none is possible; see docs/adr/README.md."
        for name, record in by_name.items()
        if name not in names and not has_guards(record)
    ]
    return problems


def check(root: pathlib.Path, moved: dict[str, str] | None = None, deleted: set[str] | None = None, test_files: list[str] | None = None) -> list[str]:
    """Every problem in the records under [root], each once; tagged tests are looked for only in [test_files]."""
    every = records(root)
    live = [record for record in every if not record.superseded]
    problems = misnamed_problems(root) + duplicate_number_problems(every) + unguarded_problems(live, root)
    listed: set[tuple[str, str, str]] = set()
    for record in live:
        problems += applies_to_problems(record, root, moved or {}, deleted or set())
        found, guards = guarded_by(record, root, moved or {}, deleted or set())
        problems += found
        listed |= {(record.name, path, name) for path, name in guards}
    return list(dict.fromkeys(problems + untracked_tags(every, listed, test_files or [], root)))


def test_span(lines: list[str], start: int) -> list[str]:
    """A declaration's lines: the lines indented deeper than it, through its closing `}` or `)` line. A closing
    line that opens a block, as `): Plan {` does after a multi-line signature, continues into that block."""
    depth = len(lines[start]) - len(lines[start].lstrip())
    span = [lines[start]]
    for line in lines[start + 1:]:
        if line.strip() and len(line) - len(line.lstrip()) <= depth:
            if line.lstrip()[0] not in "})":
                break
            span.append(line)
            if not line.rstrip().endswith("{"):
                break
        else:
            span.append(line)
    return span


def unguarded_growth(old: list[str], new: list[str]) -> list[str]:
    """A problem for each name [new] adds to docs/adr/unguarded.txt, whose [old] copy is the base's."""
    return [f"{UNGUARDED}: the list only shrinks: give {name} a \"Guarded by\" section instead." for name in new if name not in old]


def unguarded_growth_problems(root: pathlib.Path, revision: str) -> list[str]:
    """`unguarded_growth` against [revision]'s list; nothing when [revision] has none, as in the change adding it."""
    old = git(root, "show", f"{revision}:{UNGUARDED.as_posix()}")
    return unguarded_growth(old.stdout.split(), unguarded_names(root)) if old.returncode == 0 else []


def guard_body(text: str, name: str, python: bool) -> list[str] | None:
    """The stripped, non-blank lines of test [name] in [text], or None when it is not declared exactly once."""
    lines = text.splitlines()
    found = [index for declared, index in declarations(text, python) if declared == name]
    if len(found) != 1:
        return None
    return [line.strip() for line in test_span(lines, found[0]) if line.strip()]


def guard_edited(old: str, new: str, name: str, python: bool = False) -> bool:
    """Whether test [name] exists in both texts and its body differs beyond indentation and blank lines."""
    before, after = guard_body(old, name, python), guard_body(new, name, python)
    return before is not None and after is not None and before != after


def git(root: pathlib.Path, *args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(["git", *args], cwd=root, capture_output=True, text=True)


def covered(bullet: Bullet, record: Record, root: pathlib.Path, paths: collections.abc.Iterable[str]) -> list[str]:
    """The [paths] that an "Applies to" bullet names, a directory covering the files under it."""
    places = [place.relative_to(root).as_posix() for place in resolve(bullet, record.name, root, {}, set())[0]]
    return sorted(path for path in paths if any(path == place or path.startswith(place + "/") for place in places))


@dataclass(frozen=True)
class Change:
    """A changed file's added and removed identifiers, and the work-tree line indexes its hunks cover (a pure
    deletion counts as the line before it)."""

    words: set[str]
    lines: set[int]


def changed_lines(root: pathlib.Path, revision: str) -> dict[str, Change | None]:
    """Each path changed since [revision], or None when the whole file was added or deleted."""
    diff = git(root, "-c", "core.quotePath=false", "diff", "-U0", "--no-renames", "--no-color", "--src-prefix=a/", "--dst-prefix=b/", revision, "--").stdout
    changed: dict[str, Change | None] = {}
    path, whole, header = "", False, True
    for line in diff.splitlines():
        if line.startswith("diff --git "):
            path, whole, header = "", False, True
        elif header and line.startswith(("--- ", "+++ ")):
            name = line[4:].rstrip("\t")
            whole = whole or name == "/dev/null"
            path = path if name == "/dev/null" else name[2:]
            if path:
                changed[path] = None if whole else changed.get(path) or Change(set(), set())
        elif (hunk := re.match(r"@@ -\S+ \+(\d+)(?:,(\d+))? @@", line)) is not None:
            header = False
            start, count = int(hunk.group(1)), int(hunk.group(2) or 1)
            if (change := changed.get(path)) is not None:
                change.lines.update(range(start - 1, start - 1 + count) if count else [start - 1])
        elif not header and line[:1] in "+-" and (change := changed.get(path)) is not None:
            change.words.update(IDENTIFIER.findall(line[1:]))
    return changed


def inside_declarations(text: str, names: set[str], lines: set[int]) -> bool:
    """Whether one of [lines] falls inside the span (`test_span`) of a line in [text] declaring one of [names]."""
    declaring = re.compile(rf"\b(?:fun|val|var|class|object|interface|def)\s.*\b(?:{'|'.join(map(re.escape, names))})\b")
    source = text.splitlines()
    return any(
        lines.intersection(range(index, index + len(test_span(source, index))))
        for index, line in enumerate(source)
        if declaring.search(line)
    )


def touched(record: Record, root: pathlib.Path, changed: dict[str, Change | None], heading: str = "Applies to") -> list[str]:
    """The changed files under the record's [heading] bullets whose change reaches the bullet: it names no symbol,
    the file was added or deleted whole, or the last identifier of one of its symbols is on a changed line or
    declares a span a changed line falls in."""
    found_in: list[str] = []
    for bullet in bullets(record.text, heading):
        names = {found[-1] for symbol in bullet.symbols if (found := IDENTIFIER.findall(symbol))}
        for path in covered(bullet, record, root, changed):
            change = changed[path]
            if (
                change is None
                or not names
                or names & change.words
                or inside_declarations((root / path).read_text(encoding="utf-8", errors="replace"), names, change.lines)
            ):
                found_in.append(path)
    return sorted(set(found_in))


def governing_notes(root: pathlib.Path, revision: str) -> list[str]:
    """One note naming the live records whose code the change's edited lines touch, unless the change edits them."""
    changed = changed_lines(root, revision)
    names = [record.name for record in records(root) if not record.superseded and record.name not in changed and touched(record, root, changed)]
    if not names:
        return []
    more = f" and {len(names) - 8} more" if len(names) > 8 else ""
    return [f"  note: this change edits code governed by {', '.join(names[:8])}{more}; reread them."]


@dataclass(frozen=True)
class GuardEdit:
    """A guard test edited while its record was not, and the first file where the change also reaches the record's
    governed code (`touched`), if any."""

    record: str
    name: str
    code: str | None

    @property
    def note(self) -> str:
        beside = f" and code the record governs ({self.code})" if self.code else ""
        return (
            f"  note: {self.record}: this change edits guard `{self.name}`{beside}. "
            "If the promise still holds, restore the guard; if the decision changed, edit the record."
        )


def guard_edits(root: pathlib.Path, revision: str) -> list[GuardEdit]:
    """Each guard test edited since [revision] whose live record was not."""
    changed = changed_lines(root, revision)
    edits: list[GuardEdit] = []
    for record in records(root):
        if record.superseded or record.name in changed:
            continue
        for path, name in guarded_by(record, root, {}, set())[1]:
            if path not in changed:
                continue
            old = git(root, "show", f"{revision}:{path}")
            if old.returncode == 0 and guard_edited(old.stdout, (root / path).read_text(encoding="utf-8"), name, path.endswith(".py")):
                code = [file for file in touched(record, root, changed) if file != path]
                edits.append(GuardEdit(record.name, name, code[0] if code else None))
    return edits


def changes(revision: str) -> tuple[dict[str, str], set[str]]:
    """Renamed (old to new) and deleted tracked paths between [revision] and the work tree."""
    listed = subprocess.run(
        ["git", "diff", "--find-renames", "--name-status", "--diff-filter=RD", "-z", revision, "--"],
        check=True,
        capture_output=True,
        text=True,
    ).stdout.split("\0")
    moved: dict[str, str] = {}
    deleted: set[str] = set()
    index = 0
    while index < len(listed) - 1:
        status = listed[index]
        if status.startswith("R"):
            moved[listed[index + 1]] = listed[index + 2]
            index += 3
        else:
            deleted.add(listed[index + 1])
            index += 2
    return moved, deleted


def tracked_tests(root: pathlib.Path) -> list[str]:
    listed = subprocess.run(
        ["git", "ls-files", "-z", "--", "*/src/*", "scripts/tests/*"],
        cwd=root,
        check=True,
        capture_output=True,
        text=True,
    ).stdout.split("\0")
    return [path for path in listed if TEST_FILE.fullmatch(path) and (root / path).is_file()]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--base", help="revision that renames, deletions and the notes are found against")
    args = parser.parse_args()
    root = pathlib.Path.cwd()
    moved, deleted = changes(args.base) if args.base else ({}, set())
    problems = check(root, moved, deleted, tracked_tests(root))
    notes: list[str] = []
    if args.base:
        problems += unguarded_growth_problems(root, args.base)
        notes = governing_notes(root, args.base) + [edit.note for edit in guard_edits(root, args.base)]
    for line in problems + notes:
        print(line, file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
