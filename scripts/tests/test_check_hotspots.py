from __future__ import annotations

import json
import pathlib
import sys
import tempfile
import unittest


SCRIPTS_DIR = pathlib.Path(__file__).resolve().parents[1]
REPOSITORY_ROOT = SCRIPTS_DIR.parent
sys.path.insert(0, str(SCRIPTS_DIR))

import check_hotspots as hotspots  # noqa: E402


class HotspotGateTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary_directory = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.temporary_directory.name)
        self.module = self.root / "sample"
        (self.module / "build.gradle.kts").parent.mkdir(parents=True)
        (self.module / "build.gradle.kts").write_text("plugins {}\n", encoding="utf-8")
        (self.module / "src/main/kotlin").mkdir(parents=True)
        (self.module / "src/test/kotlin").mkdir(parents=True)
        self.production = self.module / "src/main/kotlin/Feature.kt"
        self.test = self.module / "src/test/kotlin/FeatureTest.kt"
        self.production.write_text("package sample\n", encoding="utf-8")
        self.test.write_text("package sample\n", encoding="utf-8")
        self.config = {
            "version": 1,
            "sourceModules": ["sample"],
            "lineBudgets": {
                "production": 5,
                "test": 6,
                "productionExceptions": {},
            },
        }

    def tearDown(self) -> None:
        self.temporary_directory.cleanup()

    def write_lines(self, path: pathlib.Path, count: int) -> None:
        path.write_text("\n".join(f"line {index}" for index in range(count)) + "\n", encoding="utf-8")

    def audit(self) -> dict[str, object]:
        return hotspots.audit(self.root, self.config)

    def test_accepts_sources_within_budget(self) -> None:
        self.assertEqual("passed", self.audit()["status"])

    def test_rejects_missing_or_malformed_configuration(self) -> None:
        with self.assertRaises(hotspots.ConfigurationError):
            hotspots.read_json(self.root / "missing.json")
        malformed = self.root / "malformed.json"
        malformed.write_text("{", encoding="utf-8")
        with self.assertRaises(hotspots.ConfigurationError):
            hotspots.read_json(malformed)
        with self.assertRaises(hotspots.ConfigurationError):
            hotspots.validate_config({})

    def test_rejects_new_production_hotspot(self) -> None:
        self.write_lines(self.production, 6)
        report = self.audit()
        self.assertIn("unbudgeted production hotspot", "\n".join(report["errors"]))

    def test_rejects_growth_move_and_stale_exception(self) -> None:
        path = self.production.relative_to(self.root).as_posix()
        self.config["lineBudgets"]["productionExceptions"] = {path: 7}
        self.write_lines(self.production, 8)
        self.assertIn("production hotspot grew", "\n".join(self.audit()["errors"]))
        self.production.unlink()
        self.assertIn("missing or moved", "\n".join(self.audit()["errors"]))
        self.production.write_text("package sample\n", encoding="utf-8")
        self.assertIn("stale production hotspot", "\n".join(self.audit()["errors"]))

    def test_rejects_oversized_test_without_exceptions(self) -> None:
        self.write_lines(self.test, 7)
        self.assertIn("oversized test file", "\n".join(self.audit()["errors"]))

    def test_shared_test_sources_are_tests(self) -> None:
        shared = self.module / "src/sharedTest/kotlin/Fixture.kt"
        shared.parent.mkdir(parents=True)
        self.write_lines(shared, 7)
        self.assertIn("oversized test file", "\n".join(self.audit()["errors"]))

    def test_variant_test_sources_are_tests(self) -> None:
        for source_set in ("testDebug", "testFixtures", "androidTestDebug"):
            with self.subTest(source_set=source_set):
                variant = self.module / f"src/{source_set}/kotlin/VariantTest.kt"
                variant.parent.mkdir(parents=True)
                self.write_lines(variant, 6)
                self.assertEqual("passed", self.audit()["status"])
                self.write_lines(variant, 7)
                self.assertIn("oversized test file", "\n".join(self.audit()["errors"]))
                variant.unlink()

    def test_non_test_source_sets_are_production(self) -> None:
        benchmark_source = self.module / "src/benchmarkRelease/kotlin/Fixture.kt"
        benchmark_source.parent.mkdir(parents=True)
        self.write_lines(benchmark_source, 6)
        self.assertIn("unbudgeted production hotspot", "\n".join(self.audit()["errors"]))

    def test_rejects_undeclared_kotlin_module(self) -> None:
        omitted = self.root / "omitted"
        (omitted / "build.gradle.kts").parent.mkdir(parents=True)
        (omitted / "build.gradle.kts").write_text("plugins {}\n", encoding="utf-8")
        source = omitted / "src/main/kotlin/Omitted.kt"
        source.parent.mkdir(parents=True)
        source.write_text("package omitted\n", encoding="utf-8")
        with self.assertRaisesRegex(hotspots.ConfigurationError, "undeclared Kotlin modules"):
            self.audit()

    def test_repository_quality_lane_and_workflow_own_the_gate(self) -> None:
        package = json.loads((REPOSITORY_ROOT / "package.json").read_text(encoding="utf-8"))
        check = (REPOSITORY_ROOT / "scripts/check.sh").read_text(encoding="utf-8")
        policy = (REPOSITORY_ROOT / "scripts/policy_checks.sh").read_text(encoding="utf-8")
        hook = (REPOSITORY_ROOT / "scripts/hooks/pre-push").read_text(encoding="utf-8")
        workflow = (REPOSITORY_ROOT / ".github/workflows/verify.yml").read_text(encoding="utf-8")
        duplication = json.loads((REPOSITORY_ROOT / ".jscpd.json").read_text(encoding="utf-8"))
        self.assertIn("check_hotspots.py", package["scripts"]["audit:hotspots"])
        self.assertIn("audit:hotspots", package["scripts"]["audit:quality"])
        self.assertIn("scripts/check_hotspots.py", policy)
        self.assertIn("line_budgets", check)
        self.assertIn("line_budgets", hook)
        self.assertIn("build/reports/quality/", workflow)
        self.assertLessEqual(duplication["threshold"], 0.6)
        self.assertIn("**/src/test/**", duplication["ignore"])


if __name__ == "__main__":
    unittest.main()
