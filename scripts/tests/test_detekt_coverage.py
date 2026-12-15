from __future__ import annotations

import pathlib
import re
import subprocess
import unittest


REPOSITORY_ROOT = pathlib.Path(__file__).resolve().parents[2]


def shell_function_body(script: str, name: str) -> str:
    match = re.search(rf"^{name}\(\) \{{\n(.*?)^\}}", script, re.MULTILINE | re.DOTALL)
    assert match, f"scripts/check.sh defines no {name}"
    return match.group(1)


class DetektCoverageTest(unittest.TestCase):
    def test_verify_analyses_every_source_set_the_pre_push_hook_does(self) -> None:
        folders = sorted(
            folder.relative_to(REPOSITORY_ROOT).as_posix()
            for folder in REPOSITORY_ROOT.glob("*/src/*")
            if folder.is_dir() and any(folder.rglob("*.kt"))
        )
        accepted = set(
            subprocess.run(
                [
                    "bash",
                    "-c",
                    "source scripts/detekt_cli.sh; while IFS= read -r folder; do "
                    'if detekt_production_source "$folder/Source.kt"; then echo "$folder"; fi; done',
                ],
                cwd=REPOSITORY_ROOT,
                input="\n".join(folders) + "\n",
                capture_output=True,
                text=True,
                check=True,
            ).stdout.split()
        )
        self.assertIn("app/src/main", accepted)

        check = (REPOSITORY_ROOT / "scripts/check.sh").read_text(encoding="utf-8")
        tasks = re.search(r"^detekt_tasks=\(\n(.*?)^\)", check, re.MULTILINE | re.DOTALL)
        assert tasks
        covered: set[str] = set()
        for module, variant in re.findall(r"^\s*:([\w-]+):detekt(Main|Debug)$", tasks.group(1), re.MULTILINE):
            covered.add(f"{module}/src/main")
            if variant == "Debug":
                covered.add(f"{module}/src/debug")
                build = (REPOSITORY_ROOT / module / "build.gradle.kts").read_text(encoding="utf-8")
                covered.update(
                    f"{module}/src/{folder}"
                    for folder in re.findall(r'getByName\("debug"\)\.kotlin\.directories\.add\("src/([^/"]+)/', build)
                )
        light = re.search(r"^light_detekt_sources=\(([^)]*)\)", check, re.MULTILINE)
        assert light
        covered.update(light.group(1).split())

        self.assertEqual(set(), accepted - covered, "folders the pre-push hook's Detekt checks and Verify skips")
        self.assertIn("light_detekt", shell_function_body(check, "run_static"))
        self.assertIn("light_detekt", shell_function_body(check, "tests_coverage_and_detekt"))


if __name__ == "__main__":
    unittest.main()
