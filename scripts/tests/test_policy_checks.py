from __future__ import annotations

import pathlib
import subprocess
import tempfile
import unittest

REPOSITORY_ROOT = pathlib.Path(__file__).resolve().parents[2]


def project_dependencies(build: str) -> list[str]:
    with tempfile.TemporaryDirectory() as directory:
        path = pathlib.Path(directory) / "build.gradle.kts"
        path.write_text(build, encoding="utf-8")
        result = subprocess.run(
            ["bash", "-c", 'source scripts/policy_checks.sh && project_dependencies "$1"', "bash", str(path)],
            cwd=REPOSITORY_ROOT, capture_output=True, text=True, check=True,
        )
    return result.stdout.split()


class ProjectDependenciesTest(unittest.TestCase):
    def test_reads_every_spelling_of_a_project_dependency_even_across_lines(self) -> None:
        build = (
            'dependencies {\n'
            '    implementation(project(":core-domain"))\n'
            '    implementation(project(path = ":core-data"))\n'
            '    implementation(\n'
            '        project(\n'
            '            path = ":feature-viewer",\n'
            '        ),\n'
            '    )\n'
            '    testImplementation(project(\n'
            '        ":ui-kit"\n'
            '    ))\n'
            '}\n'
        )
        self.assertEqual(["core-domain", "core-data", "feature-viewer", "ui-kit"], project_dependencies(build))


if __name__ == "__main__":
    unittest.main()
