#!/usr/bin/env python3
"""Fail-closed line-budget ratchet."""

from __future__ import annotations

import argparse
import json
import pathlib
import sys
from typing import Any

from check_architecture import TEST_SOURCE_SETS


EXPECTED_ROOT_KEYS = {"version", "sourceModules", "lineBudgets"}
EXPECTED_LINE_KEYS = {"production", "test", "productionExceptions"}


class ConfigurationError(ValueError):
    """The quality budget is absent, malformed, or internally inconsistent."""


def read_json(path: pathlib.Path) -> dict[str, Any]:
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError) as error:
        raise ConfigurationError(f"cannot read valid JSON config {path}: {error}") from error
    if not isinstance(value, dict):
        raise ConfigurationError("quality config root must be an object")
    return value


def require_exact_keys(value: dict[str, Any], expected: set[str], label: str) -> None:
    if set(value) != expected:
        raise ConfigurationError(
            f"{label} keys must be exactly {sorted(expected)}; found {sorted(value)}"
        )


def positive_int(value: Any, label: str, *, allow_zero: bool = False) -> int:
    minimum = 0 if allow_zero else 1
    if isinstance(value, bool) or not isinstance(value, int) or value < minimum:
        raise ConfigurationError(f"{label} must be an integer >= {minimum}")
    return value


def validate_config(config: dict[str, Any]) -> None:
    require_exact_keys(config, EXPECTED_ROOT_KEYS, "root")
    if config["version"] != 1:
        raise ConfigurationError("unsupported quality config version")
    modules = config["sourceModules"]
    if (
        not isinstance(modules, list)
        or not modules
        or any(not isinstance(module, str) or not module for module in modules)
        or len(modules) != len(set(modules))
    ):
        raise ConfigurationError("sourceModules must be a non-empty unique string list")
    line_budgets = config["lineBudgets"]
    if not isinstance(line_budgets, dict):
        raise ConfigurationError("lineBudgets must be an object")
    require_exact_keys(line_budgets, EXPECTED_LINE_KEYS, "lineBudgets")
    positive_int(line_budgets["production"], "production line budget")
    positive_int(line_budgets["test"], "test line budget")
    exceptions = line_budgets["productionExceptions"]
    if not isinstance(exceptions, dict):
        raise ConfigurationError("productionExceptions must be an object")
    for path, budget in exceptions.items():
        if not isinstance(path, str) or not path.endswith(".kt"):
            raise ConfigurationError("production exception paths must identify Kotlin files")
        positive_int(budget, f"production exception {path}")


def physical_line_count(path: pathlib.Path) -> int:
    try:
        return len(path.read_text(encoding="utf-8").splitlines())
    except (OSError, UnicodeError) as error:
        raise ConfigurationError(f"cannot read Kotlin source {path}: {error}") from error


def discover_kotlin_modules(root: pathlib.Path) -> set[str]:
    modules: set[str] = set()
    for child in root.iterdir():
        if not child.is_dir() or child.name.startswith("."):
            continue
        if not ((child / "build.gradle.kts").is_file() or (child / "build.gradle").is_file()):
            continue
        if any((child / "src").glob("**/*.kt")):
            modules.add(child.name)
    return modules


def source_files(root: pathlib.Path, modules: list[str]) -> tuple[dict[str, int], dict[str, int]]:
    production: dict[str, int] = {}
    tests: dict[str, int] = {}
    for module in modules:
        module_root = root / module
        if not module_root.is_dir():
            raise ConfigurationError(f"configured source module is missing: {module}")
        for path in sorted(module_root.glob("src/**/*.kt")):
            relative = path.relative_to(root).as_posix()
            parts = path.relative_to(module_root).parts
            if len(parts) < 3 or parts[0] != "src":
                continue
            owner = tests if parts[1].startswith(TEST_SOURCE_SETS) else production
            owner[relative] = physical_line_count(path)
    return production, tests


def audit(root: pathlib.Path, config: dict[str, Any]) -> dict[str, Any]:
    validate_config(config)
    configured_modules = set(config["sourceModules"])
    discovered_modules = discover_kotlin_modules(root)
    if configured_modules != discovered_modules:
        missing = sorted(discovered_modules - configured_modules)
        stale = sorted(configured_modules - discovered_modules)
        details = []
        if missing:
            details.append(f"undeclared Kotlin modules {missing}")
        if stale:
            details.append(f"configured modules without Kotlin sources {stale}")
        raise ConfigurationError("sourceModules mismatch: " + "; ".join(details))
    production, tests = source_files(root, config["sourceModules"])
    line_budgets = config["lineBudgets"]
    production_limit = line_budgets["production"]
    test_limit = line_budgets["test"]
    exceptions: dict[str, int] = line_budgets["productionExceptions"]
    errors: list[str] = []

    for path, budget in exceptions.items():
        lines = production.get(path)
        if lines is None:
            errors.append(f"configured production hotspot is missing or moved: {path}")
        elif lines <= production_limit:
            errors.append(f"stale production hotspot exception {path}: {lines} <= {production_limit}")
        elif lines > budget:
            errors.append(f"production hotspot grew: {path} has {lines} lines, budget {budget}")
    for path, lines in production.items():
        if lines > production_limit and path not in exceptions:
            errors.append(f"unbudgeted production hotspot: {path} has {lines} lines, limit {production_limit}")
    for path, lines in tests.items():
        if lines > test_limit:
            errors.append(f"oversized test file: {path} has {lines} lines, limit {test_limit}")

    return {
        "status": "failed" if errors else "passed",
        "lineBudgets": {
            "production": production_limit,
            "test": test_limit,
            "productionExceptions": {
                path: {"lines": production.get(path), "budget": budget}
                for path, budget in sorted(exceptions.items())
            },
            "largestProduction": sorted(production.items(), key=lambda item: (-item[1], item[0]))[:20],
            "largestTests": sorted(tests.items(), key=lambda item: (-item[1], item[0]))[:20],
        },
        "errors": errors,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=pathlib.Path, default=pathlib.Path(__file__).resolve().parents[1])
    parser.add_argument("--config", type=pathlib.Path, default=pathlib.Path("config/quality/hotspot-budgets.json"))
    parser.add_argument("--report", type=pathlib.Path, default=pathlib.Path("build/reports/quality/hotspots.json"))
    arguments = parser.parse_args(argv)
    root = arguments.root.resolve()
    config_path = arguments.config if arguments.config.is_absolute() else root / arguments.config
    report_path = arguments.report if arguments.report.is_absolute() else root / arguments.report
    try:
        report = audit(root, read_json(config_path))
    except ConfigurationError as error:
        report = {"status": "configuration-error", "errors": [str(error)]}
    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    for error in report["errors"]:
        print(f"ERROR: {error}", file=sys.stderr)
    if report["status"] != "passed":
        return 1
    print(
        "Hotspot gate passed: "
        f"production <= {report['lineBudgets']['production']} lines unless explicitly frozen; "
        f"tests <= {report['lineBudgets']['test']} lines."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
