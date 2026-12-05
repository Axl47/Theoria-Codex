import pathlib
import re
import unittest


WORKFLOWS = pathlib.Path(__file__).resolve().parents[2] / ".github" / "workflows"
USES = re.compile(r"^\s*(?:-\s+)?uses:\s*(\S+)(.*)$", re.MULTILINE)
PINNED = r"^[^@\s]+@[0-9a-f]{40}$"
VERSION_COMMENT = re.compile(r"\s+# v\d+(\.\d+)*")


class WorkflowActionPinTest(unittest.TestCase):
    def test_actions_outside_github_are_pinned_to_a_commit_with_its_version(self) -> None:
        for workflow in sorted([*WORKFLOWS.glob("*.yml"), *WORKFLOWS.glob("*.yaml")]):
            for action, rest in USES.findall(workflow.read_text(encoding="utf-8")):
                if action.startswith(("./", "actions/")):
                    continue
                with self.subTest(workflow=workflow.name, action=action):
                    self.assertRegex(action, PINNED)
                    self.assertRegex(rest, VERSION_COMMENT)


if __name__ == "__main__":
    unittest.main()
