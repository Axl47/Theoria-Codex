"""Whether check.sh's release part builds the benchmark apps, decided by its own functions in a scratch repository."""
from __future__ import annotations

import pathlib
import re
import subprocess
import tempfile
import unittest

CHECK = (pathlib.Path(__file__).resolve().parents[2] / "scripts/check.sh").read_text(encoding="utf-8")
FUNCTIONS = "\n".join(
    re.search(rf"^{name}\(\) \{{\n.*?^\}}", CHECK, re.MULTILINE | re.DOTALL).group(0)
    for name in ("last_release_pass", "benchmark_relevant")
)


class BenchmarkRelevanceTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = pathlib.Path(temporary.name)
        self.repo = root / "repo"
        subprocess.run(["git", "init", "-q", "--bare", root / "origin.git"], check=True)
        subprocess.run(["git", "init", "-q", "-b", "main", self.repo], check=True)
        self.git("config", "user.name", "t")
        self.git("config", "user.email", "t@t")
        self.git("remote", "add", "origin", str(root / "origin.git"))
        self.land("README.md")

    def git(self, *arguments: str) -> str:
        return subprocess.run(["git", *arguments], cwd=self.repo, check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, path: str) -> None:
        file = self.repo / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(f"{file.read_text() if file.exists() else ''}x")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", path)

    def land(self, path: str) -> None:
        self.commit(path)
        self.git("push", "-q", "origin", "HEAD:refs/heads/main")
        self.git("fetch", "-q", "origin")

    def record(self) -> None:
        self.git("push", "-q", "origin", f"HEAD:refs/verified-release/{self.git('rev-parse', 'HEAD')}")

    def relevant(self) -> bool:
        script = f'set -euo pipefail\ncommit="$(git rev-parse HEAD)"\nbase="$(git rev-parse HEAD^)"\n{FUNCTIONS}\n'
        script += "if benchmark_relevant; then echo yes; else echo no; fi"
        completed = subprocess.run(["bash", "-c", script], cwd=self.repo, check=True, capture_output=True, text=True)
        return completed.stdout.strip() == "yes"

    def test_main_builds_them_until_a_release_part_has_passed(self) -> None:
        self.land("app/src/main/A.kt")
        self.assertTrue(self.relevant())

    def test_main_skips_them_when_nothing_they_read_changed_since_the_last_pass(self) -> None:
        self.record()
        self.land("app/src/main/A.kt")
        self.assertFalse(self.relevant())

    def test_a_benchmark_change_in_an_unproven_commit_still_counts_on_main(self) -> None:
        self.record()
        self.land("macrobenchmark/B.kt")
        self.land("app/src/main/A.kt")
        self.assertTrue(self.relevant())

    def test_a_branch_compares_with_where_it_left_main(self) -> None:
        self.commit("app/src/main/A.kt")
        self.assertFalse(self.relevant())
        self.commit("benchmark-journeys/C.kt")
        self.assertTrue(self.relevant())


if __name__ == "__main__":
    unittest.main()
