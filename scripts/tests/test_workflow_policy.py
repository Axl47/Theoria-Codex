import pathlib
import re
import unittest


WORKFLOWS = pathlib.Path(__file__).resolve().parents[2] / ".github" / "workflows"
USES = re.compile(
    r"""^(?:[ \t]*(?:-[ \t]+)?|[^#\n]*[{,][ \t]*)["']?uses["']?[ \t]*:[ \t]*["']?([^\s"',}]+)["']?(.*)$""", re.MULTILINE
)
PINNED = r"^[^@\s]+@[0-9a-f]{40}$"
VERSION_COMMENT = r"\s# v\d+(\.\d+)*"
MAIN_PUSH_ONLY = "cache-read-only: ${{ github.event_name != 'push' || github.ref != 'refs/heads/main' }}"
ONE_MAIN_PUSH_JOB = MAIN_PUSH_ONLY.replace(" }}", " || strategy.job-index != 0 }}")


def workflows() -> list[tuple[str, str]]:
    paths = sorted([*WORKFLOWS.glob("*.yml"), *WORKFLOWS.glob("*.yaml")])
    return [(path.name, path.read_text(encoding="utf-8")) for path in paths]


def gradle_steps(text: str) -> list[list[str]]:
    """The active lines of each gradle/actions step, from its `uses` line to the blank line that ends it."""
    blocks = (text[match.start():].split("\n\n", 1)[0] for match in re.finditer(r"""uses["']?\s*:\s*["']?gradle/actions/""", text))
    return [[line.strip() for line in block.splitlines() if not line.strip().startswith("#")] for block in blocks]


def job_keys(text: str) -> dict[str, set[str]]:
    """Each job's own keys: the two-space-indented names under the top-level `jobs:` and the keys four spaces in."""
    jobs: dict[str, set[str]] = {}
    keys: set[str] | None = None
    in_jobs = False
    for line in text.splitlines():
        if re.match(r"[^\s#]", line):
            in_jobs, keys = line.startswith("jobs:"), None
        elif in_jobs and (job := re.match(r"  ([\w-]+):\s*$", line)):
            keys = jobs.setdefault(job.group(1), set())
        elif keys is not None and (key := re.match(r"    ([\w-]+):", line)):
            keys.add(key.group(1))
    return jobs


class WorkflowPolicyTest(unittest.TestCase):
    def test_actions_outside_github_are_pinned_to_a_commit_with_its_version(self) -> None:
        checked = 0
        for name, text in workflows():
            for action, rest in USES.findall(text):
                if action.startswith(("./", "actions/")):
                    continue
                checked += 1
                with self.subTest(workflow=name, action=action):
                    self.assertRegex(action, PINNED)
                    self.assertRegex(rest, VERSION_COMMENT)
        self.assertGreater(checked, 0)

    def test_every_job_that_runs_steps_sets_a_timeout(self) -> None:
        for name, text in workflows():
            jobs = job_keys(text)
            self.assertTrue(jobs, name)
            for job, keys in jobs.items():
                if "uses" not in keys:
                    with self.subTest(workflow=name, job=job):
                        self.assertIn("timeout-minutes", keys)

    def test_only_pushes_to_main_write_the_gradle_cache(self) -> None:
        for name, text in workflows():
            for step in gradle_steps(text):
                with self.subTest(workflow=name):
                    self.assertTrue(
                        any(rule in step for rule in ("cache-read-only: true", "cache-disabled: true", MAIN_PUSH_ONLY, ONE_MAIN_PUSH_JOB))
                    )

    def test_production_signed_builds_use_no_shared_gradle_cache(self) -> None:
        signing = [(name, text) for name, text in workflows() if "THEORIA_UPLOAD_KEYSTORE_BASE64" in text]
        self.assertGreater(len(signing), 0)
        for name, text in signing:
            with self.subTest(workflow=name):
                steps = gradle_steps(text)
                self.assertGreater(len(steps), 0)
                self.assertTrue(all("cache-disabled: true" in step for step in steps))


if __name__ == "__main__":
    unittest.main()
