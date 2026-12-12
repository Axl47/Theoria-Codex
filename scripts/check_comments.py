#!/usr/bin/env python3
"""Comment ban: tracked Kotlin and Java sources carry no comments; decisions live in docs/adr/.

Any comment fails, KDoc and TODOs included, except the notices a licence requires (ALLOWED_DIRECTIVE).
"""

from __future__ import annotations

import pathlib
import re
import subprocess
import sys
from dataclasses import dataclass

# App and test sources. Gradle build scripts (.kts) are configuration, not app code, and stay out of scope.
SOURCE_SUFFIXES = (".kt", ".java")

# TODO and FIXME comments are banned like any other: open an issue instead.
# The only comment allowed anywhere: `// Derived from Mihon|Aniyomi (<url>), Apache License 2.0; ...`, the
# notice Apache 2.0 requires on extension-host files adapted from those projects, matched in full.
# Lint and Detekt suppressions are `@Suppress`/`@SuppressLint` annotations, not comments. Generated code lives
# under build/, which git does not track, so it needs no exception.
ALLOWED_DIRECTIVE = re.compile(
    r"// Derived from (Mihon|Aniyomi) \(https://github\.com/\w+/\w+\), Apache License 2\.0;"
    r" see LICENSE-APACHE-2\.0\.txt in this module\."
)

# Every character that can start a comment, literal or brace in _Lexer.code(); code between them is skipped whole.
INTERESTING = re.compile(r"[/\"'`{}]")


@dataclass(frozen=True)
class Comment:
    line: int
    text: str


class _Lexer:
    """Finds comments in Kotlin or Java source, skipping string, template and character literals."""

    def __init__(self, source: str, kotlin: bool) -> None:
        self.source = source
        self.kotlin = kotlin
        self.index = 0
        self.comments: list[Comment] = []
        self.spans: list[tuple[int, int]] = []
        self.literal_spans: list[tuple[int, int]] = []

    def line(self, index: int) -> int:
        return self.source.count("\n", 0, index) + 1

    def peek(self, text: str) -> bool:
        return self.source.startswith(text, self.index)

    def code(self, until_brace: bool = False) -> None:
        depth = 0
        source = self.source
        while self.index < len(source):
            char = source[self.index]
            if self.peek("//"):
                start = self.index
                end = source.find("\n", start)
                end = len(source) if end == -1 else end
                self.comments.append(Comment(self.line(start), source[start:end]))
                self.spans.append((start, end))
                self.index = end
            elif self.peek("/*"):
                self.block_comment()
            elif self.peek('"""'):
                start = self.index
                self.index += 3
                self.string(raw=True, start=start)
            elif char == '"':
                start = self.index
                self.index += 1
                self.string(raw=False, start=start)
            elif char == "'":
                start = self.index
                self.char_literal()
                self.literal_spans.append((start, self.index))
            elif self.kotlin and char == "`":
                end = source.find("`", self.index + 1)
                self.index = len(source) if end == -1 else end + 1
            elif until_brace and char == "{":
                depth += 1
                self.index += 1
            elif until_brace and char == "}":
                self.index += 1
                if depth == 0:
                    return
                depth -= 1
            else:
                interesting = INTERESTING.search(source, self.index + 1)
                self.index = interesting.start() if interesting else len(source)

    def block_comment(self) -> None:
        start = self.index
        self.index += 2
        depth = 1
        while self.index < len(self.source) and depth:
            if self.kotlin and self.peek("/*"):
                depth += 1
                self.index += 2
            elif self.peek("*/"):
                depth -= 1
                self.index += 2
            else:
                self.index += 1
        self.comments.append(Comment(self.line(start), self.source[start:self.index]))
        self.spans.append((start, self.index))

    def string(self, raw: bool, start: int) -> None:
        source = self.source
        escapes = not raw or not self.kotlin
        piece_start = start
        while self.index < len(source):
            if escapes and source[self.index] == "\\":
                self.index += 2
                continue
            if raw and self.peek('"""'):
                self.index += 3
                while self.peek('"'):
                    self.index += 1
                self.literal_spans.append((piece_start, self.index))
                return
            char = source[self.index]
            if not raw and char == '"':
                self.index += 1
                self.literal_spans.append((piece_start, self.index))
                return
            if self.kotlin and self.peek("${"):
                self.literal_spans.append((piece_start, self.index))
                self.index += 2
                self.code(until_brace=True)
                piece_start = self.index
            else:
                self.index += 1
        self.literal_spans.append((piece_start, self.index))

    def char_literal(self) -> None:
        self.index += 1
        if self.peek("\\"):
            self.index += 2
        end = self.source.find("'", self.index)
        self.index = len(self.source) if end == -1 else end + 1


def find_comments(source: str, kotlin: bool = True) -> list[Comment]:
    """Every comment in the source, in order; each `//` line and each block comment counts once."""
    lexer = _Lexer(source, kotlin)
    lexer.code()
    return lexer.comments


def mask_source(source: str, kotlin: bool = True, mask_literals: bool = False) -> str:
    """Replace comments (and optionally literals) while keeping line breaks and columns."""
    lexer = _Lexer(source, kotlin)
    lexer.code()
    edits: list[tuple[int, int, bool]] = [(start, end, False) for start, end in lexer.spans]
    if mask_literals:
        edits.extend((start, end, True) for start, end in lexer.literal_spans)
    if not edits:
        return source
    edits.sort()
    parts: list[str] = []
    cursor = 0
    for start, end, is_literal in edits:
        if start < cursor:
            continue
        parts.append(source[cursor:start])
        chunk = source[start:end]
        if is_literal:
            lines = chunk.split("\n")
            if len(lines) == 1:
                parts.append('""')
            else:
                parts.append("\n".join('""' if index == 0 else " " * len(line) for index, line in enumerate(lines)))
        else:
            parts.append("".join("\n" if ch == "\n" else " " for ch in chunk))
        cursor = end
    parts.append(source[cursor:])
    return "".join(parts)


def strip_comments(source: str, kotlin: bool = True) -> str:
    """Replace comments with spaces while keeping line breaks, columns, and string contents."""
    return mask_source(source, kotlin=kotlin, mask_literals=False)


def banned_comments(path: pathlib.Path) -> list[Comment]:
    comments = find_comments(path.read_text(encoding="utf-8"), kotlin=path.suffix == ".kt")
    return [comment for comment in comments if not ALLOWED_DIRECTIVE.fullmatch(comment.text.strip())]


def source_files() -> list[pathlib.Path]:
    listed = subprocess.run(
        ["git", "ls-files", "-z", "--", *(f"*{suffix}" for suffix in SOURCE_SUFFIXES)],
        check=True,
        capture_output=True,
        text=True,
    ).stdout
    return [pathlib.Path(name) for name in listed.split("\0") if name and pathlib.Path(name).is_file()]


def check(paths: list[pathlib.Path]) -> list[str]:
    """One problem per file in [paths] that holds a banned comment: a summary line, then each comment indented.

    The Main policy workflow compares only the unindented lines, since line numbers move with unrelated edits.
    """
    problems = []
    for path in paths:
        comments = banned_comments(path)
        if comments:
            listed = "".join(f"\n  {path.as_posix()}:{comment.line}: {comment.text.splitlines()[0]}" for comment in comments)
            problems.append(
                f"{path.as_posix()}: {len(comments)} comments. Code comments are banned: delete them, and "
                f"record any decision they explain in docs/adr/.{listed}"
            )
    return problems


def main() -> int:
    problems = check(source_files())
    for problem in problems:
        print(problem, file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
