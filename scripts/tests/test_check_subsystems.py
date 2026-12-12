from __future__ import annotations

import pathlib
import subprocess
import sys
import tempfile
import unittest


SCRIPTS_DIR = pathlib.Path(__file__).resolve().parents[1]
REPOSITORY_ROOT = SCRIPTS_DIR.parent
sys.path.insert(0, str(SCRIPTS_DIR))

import check_subsystems  # noqa: E402


LINK = "[0001](../adr/0001-a.md)"
DOC = "docs/subsystems/a.md"


def doc(invariants: str = f"- `SearchModel` runs once. {LINK}", code_map: str = "- `core/src/a/`: `SearchModel.run`", headings: list[str] | None = None) -> str:
    bodies = {"Invariants": invariants, "Code map": code_map}
    sections = "".join(f"## {heading}\n\n{bodies.get(heading, '- Text.')}\n\n" for heading in headings or check_subsystems.HEADINGS)
    return f"# A\n\nWhat it does.\n\n{sections}"


class RepositoryTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = pathlib.Path(directory.name)
        self.write("settings.gradle.kts", 'include(":core")\n')
        self.write("core/src/a/Search.kt", "class SearchModel {\n    fun run() = Unit\n}\n")
        self.write("core/src/b/Other.kt", "val otherValue = 1\n")
        self.record("0001-a.md")
        self.write("docs/subsystems/README.md", "| [a.md](a.md) | A |\n")
        self.write(DOC, doc())

    def write(self, path: str, text: str) -> None:
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")

    def record(self, name: str, status: str = "Accepted") -> None:
        self.write(f"docs/adr/{name}", f"# Title\n\nStatus: {status}\n")

    def problems(self, moved: dict[str, str] | None = None, deleted: set[str] | None = None) -> list[str]:
        return check_subsystems.check(self.root, moved, deleted)


class CheckTest(RepositoryTest):
    def test_a_complete_doc_passes_adr_0268(self) -> None:
        self.record("0002-gone.md", status="Superseded by [0001](0001-a.md)")
        self.assertEqual([], self.problems())

    def test_live_record_linked_by_no_doc_fails_adr_0268(self) -> None:
        self.record("0002-b.md")
        self.assertEqual(
            ["docs/adr/0002-b.md: no subsystem doc links this record. Link it as [0002] from the doc whose rule it supports; "
             "see docs/subsystems/README.md."],
            self.problems(),
        )

    def test_superseded_record_link_fails_adr_0268(self) -> None:
        self.record("0001-a.md", status="Superseded by [0002](0002-b.md)")
        self.record("0002-b.md")
        self.write(DOC, doc(invariants=f"- Runs. {LINK} [0002](../adr/0002-b.md)"))
        self.assertEqual(
            [f"{DOC}: links docs/adr/0001-a.md, which is superseded. Link the record that replaced it, or drop the link."],
            self.problems(),
        )

    def test_link_to_a_non_record_fails_adr_0268(self) -> None:
        self.write(DOC, doc(invariants=f"- Runs. {LINK} [0009](../adr/0009-missing.md)"))
        self.assertEqual([f"{DOC}: links `../adr/0009-missing.md`, which is not a record. Correct the link."], self.problems())

    def test_link_text_must_be_the_number_adr_0268(self) -> None:
        self.write(DOC, doc(invariants="- Runs. [ADR 1](../adr/0001-a.md)"))
        self.assertEqual([f"{DOC}: the link to docs/adr/0001-a.md must read [0001], not [ADR 1]."], self.problems())

    def test_invariant_without_a_record_fails_adr_0268(self) -> None:
        self.write(DOC, doc(invariants=f"### Topic\n\n- Runs. {LINK}\n- Never stops,\n  even on Sundays."))
        self.assertEqual(
            [f"{DOC}: invariant `- Never stops, even on Sundays....` links no record. Link the record that guards it, "
             "or move the line to another section."],
            self.problems(),
        )

    def test_missing_code_map_path_and_symbol_fail_adr_0268(self) -> None:
        self.write(DOC, doc(code_map="- `core/src/gone/`: `SearchModel`\n- `core/src/a/Search.kt`: `SearchModel.stop`, `SearchModel.run`"))
        self.assertEqual(
            [f"{DOC}: `core/src/gone/` does not exist. Correct the path, or drop the line if the code is gone.",
             f"{DOC}: `SearchModel.stop` is not in `core/src/a/Search.kt`. Rename it here or move it to the file that now holds it."],
            self.problems(),
        )

    def test_moved_code_map_path_names_its_new_place_adr_0268(self) -> None:
        self.write(DOC, doc(code_map="- `core/src/a/Search.kt`: `SearchModel.run`\n- `core/src/a/Old.kt`\n- `core/src/c/Gone.kt`"))
        problems = self.problems({"core/src/a/Old.kt": "core/src/a/Find.kt"}, {"core/src/c/Gone.kt"})
        self.assertEqual(
            [f"{DOC}: `core/src/a/Old.kt` does not exist. Correct the path, or drop the line if the code is gone.\n"
             "  It moved to `core/src/a/Find.kt` in this change; point the line there.",
             f"{DOC}: `core/src/c/Gone.kt` does not exist. Correct the path, or drop the line if the code is gone.\n"
             "  It was deleted in this change; point the line at what replaced it, or drop the line if the code is gone."],
            problems,
        )

    def test_code_map_without_paths_fails_adr_0268(self) -> None:
        self.write(DOC, doc(code_map="- The search code."))
        self.assertIn(f"{DOC}: \"Code map\" names no path; see docs/subsystems/README.md.", self.problems())

    def test_unverifiable_backtick_fails_adr_0268(self) -> None:
        self.write(".github/workflows/verify.yml", "")
        prose = (
            "- `SearchModel.run` and `core/src/b/` and `.github/workflows/verify.yml` exist, so does `settings.gradle.kts`.\n"
            "- `Unknown.run` and `core/src/gone/` and `../outside/` do not.\n\n"
            "```\n`Fenced` text is free.\n```"
        )
        self.write(DOC, doc(invariants=f"- Runs. {LINK}\n{prose}"))
        self.assertEqual(
            [f"{DOC}: `Unknown.run` is backticked, but \"Code map\" pins no `Unknown`. Add it to a code map line, "
             "or write it without backticks: backticks are for paths and symbols this check can find.",
             f"{DOC}: `core/src/gone/` does not exist. Correct the path, or drop the line if the code is gone.",
             f"{DOC}: `../outside/` does not exist. Correct the path, or drop the line if the code is gone."],
            [problem for problem in self.problems() if "invariant" not in problem],
        )

    def test_unmapped_module_fails_adr_0268(self) -> None:
        self.write("settings.gradle.kts", 'include(":core")\ninclude(":other-kit")\n')
        self.assertEqual(
            ["settings.gradle.kts includes :other-kit, but no subsystem doc's \"Code map\" names a path under `other-kit/`. "
             "Add it to the doc that owns it; see docs/subsystems/README.md."],
            self.problems(),
        )

    def test_sections_must_be_complete_and_in_order_adr_0268(self) -> None:
        expected = [
            f"{DOC}: its sections must be {', '.join(check_subsystems.HEADINGS)}, in that order; see docs/subsystems/README.md."
        ]
        swapped = list(check_subsystems.HEADINGS)
        swapped[0], swapped[1] = swapped[1], swapped[0]
        for headings in (swapped, check_subsystems.HEADINGS[1:], [*check_subsystems.HEADINGS, "Notes"]):
            with self.subTest(headings=headings):
                self.write(DOC, doc(headings=headings))
                self.assertEqual(expected, self.problems())

    def test_doc_over_the_line_cap_fails_adr_0268(self) -> None:
        text = doc()
        padded = text + "\n" * (check_subsystems.MAX_LINES - len(text.splitlines()))
        self.write(DOC, padded)
        self.assertEqual([], self.problems())
        self.write(DOC, padded + "\n")
        self.assertEqual(
            [f"{DOC} has {check_subsystems.MAX_LINES + 1} lines; the limit is {check_subsystems.MAX_LINES}. "
             "Move detail into the records it links, or split the subsystem."],
            self.problems(),
        )

    def test_readme_must_link_every_doc_adr_0268(self) -> None:
        self.write("docs/subsystems/README.md", "A mentions a.md without linking it.\n")
        self.assertEqual([f"docs/subsystems/README.md does not link {DOC}; list it there."], self.problems())


class NotesTest(RepositoryTest):
    def commit(self) -> None:
        for args in (["init", "-q"], ["add", "."], ["-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "base"]):
            subprocess.run(["git", *args], cwd=self.root, check=True, capture_output=True)

    def run_check(self) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [sys.executable, str(SCRIPTS_DIR / "check_subsystems.py"), "--base", "HEAD"], cwd=self.root, capture_output=True, text=True
        )

    def test_notes_name_docs_mapping_edited_code_adr_0268(self) -> None:
        self.write("docs/subsystems/README.md", "[a.md](a.md) [b.md](b.md) [c.md](c.md)\n")
        self.write("docs/subsystems/b.md", doc(code_map="- `core/src/a/Search.kt`: `SearchModel`"))
        self.write("docs/subsystems/c.md", doc(invariants=f"- `otherValue` is one. {LINK}", code_map="- `core/src/b/`: `otherValue`"))
        self.commit()
        self.write("core/src/a/Search.kt", "class SearchModel {\n    fun run() = 2\n}\n")
        self.assertEqual(
            ["  note: this change edits code that docs/subsystems/a.md, docs/subsystems/b.md map; "
             "reread them and fix any line the change made untrue."],
            check_subsystems.notes(self.root, "HEAD"),
        )
        self.write("docs/subsystems/b.md", doc(code_map="- `core/src/a/Search.kt`: `SearchModel`, `run`"))
        result = self.run_check()
        self.assertEqual(
            (0, "  note: this change edits code that docs/subsystems/a.md map; reread them and fix any line the change made untrue.\n"),
            (result.returncode, result.stderr),
        )

    def test_notes_name_docs_linking_an_edited_record_adr_0268(self) -> None:
        self.commit()
        self.record("0001-a.md", status="Accepted, edited")
        self.record("0002-new.md")
        self.assertEqual(
            ["  note: this change edits docs/adr/0001-a.md; check the lines linking it in docs/subsystems/a.md still say what it says."],
            check_subsystems.notes(self.root, "HEAD"),
        )
        result = self.run_check()
        self.assertEqual(1, result.returncode)
        self.assertEqual(
            ["docs/adr/0002-new.md: no subsystem doc links this record. Link it as [0002] from the doc whose rule it supports; "
             "see docs/subsystems/README.md.",
             "  note: this change edits docs/adr/0001-a.md; check the lines linking it in docs/subsystems/a.md still say what it says."],
            result.stderr.splitlines(),
        )


class WiringTest(unittest.TestCase):
    def test_policy_checks_run_the_subsystem_check_adr_0268(self) -> None:
        policy = (REPOSITORY_ROOT / "scripts/policy_checks.sh").read_text(encoding="utf-8")
        hook = (REPOSITORY_ROOT / "scripts/hooks/pre-push").read_text(encoding="utf-8")
        check = (REPOSITORY_ROOT / "scripts/check.sh").read_text(encoding="utf-8")
        self.assertIn('subsystem_docs() {\n  python3 scripts/check_subsystems.py ${1:+--base "$1"}\n}', policy)
        self.assertIn('"subsystem_docs $1"', policy.split("policy_violations() {", 1)[1].split("\n}\n", 1)[0])
        self.assertIn("subsystem_docs \"$(diff_base 2>/dev/null || true)\" || fail 'Subsystem docs'", hook)
        self.assertIn("phase 'Subsystem docs' subsystem_docs \"$base\"", check)


if __name__ == "__main__":
    unittest.main()
