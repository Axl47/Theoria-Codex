from __future__ import annotations

import importlib.util
import pathlib
import re
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("device_test_shards", ROOT / "scripts/device_test_shards.py")
shards = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(shards)


class DeviceTestShardsTest(unittest.TestCase):
    def test_every_class_runs_on_exactly_one_part_adr_0286(self) -> None:
        classes = shards.test_classes(ROOT)
        for count in (1, 2, 3, 4):
            ran = [
                name
                for part in range(1, count + 1)
                for name in set(classes) - set(shards.excluded(classes, {}, f"{part}/{count}"))
            ]
            self.assertEqual(classes, sorted(ran))

    def test_every_device_test_file_is_split(self) -> None:
        # A class the script misses would run on every part.
        missed = []
        for module in shards.MODULES:
            for folder in shards.SOURCE_SETS:
                for path in (ROOT / module / "src" / folder).rglob("*.*"):
                    text = path.read_text(encoding="utf-8") if path.suffix in (".kt", ".java") else ""
                    if re.search(r"^\s*@Test\b", text, re.MULTILINE) and not shards.TEST_CLASS.search(text):
                        missed.append(str(path.relative_to(ROOT)))
        self.assertEqual([], missed)

    def test_parts_are_balanced_by_recorded_time(self) -> None:
        seconds = {"a": 60.0, "b": 50.0, "c": 40.0, "d": 30.0, "e": 20.0, "f": 10.0}
        loads = [sum(seconds[name] for name in part) for part in shards.split(list(seconds), seconds, 3)]
        self.assertEqual([70.0, 70.0, 70.0], loads)

    def test_a_new_class_is_split_without_a_recorded_time(self) -> None:
        self.assertEqual([["slow"], ["new"]], shards.split(["new", "slow"], {"slow": 90.0}, 2))

    def test_recorded_times_add_up_one_level_and_take_the_median_of_runs(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            for run, part, time in (("1", 1, 4), ("1", 2, 6), ("2", 1, 20), ("3", 1, 90)):
                results = root / run / f"connected-tests-api-36-part-{part}/app/build/outputs/androidTest-results/connected/debug"
                results.mkdir(parents=True)
                (results / "TEST.xml").write_text(f'<testsuite><testcase classname="a.B" name="c" time="{time}"/></testsuite>')
            self.assertEqual({"a.B": 20}, shards.recorded_seconds(root))


if __name__ == "__main__":
    unittest.main()
