from __future__ import annotations

import os
import pathlib
import subprocess
import sys
import tempfile
import unittest


SCRIPTS_DIR = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS_DIR))

import check_adrs  # noqa: E402
import release_gate as gate  # noqa: E402


def build_text(name: str = "1.4.0", code: str = "1_500_010_400") -> str:
    return f'''
    defaultConfig {{
        versionCode = {code}
        versionName = "{name}"
        if (versionCodeOverride != null) {{
            versionCode = versionCodeOverride
        }}
    }}
    '''


class ParseReleaseTest(unittest.TestCase):
    def test_reads_the_release_identifiers(self) -> None:
        release = gate.parse_release(build_text())
        self.assertEqual("1.4.0", release.name)
        self.assertEqual("v1.4.0", release.tag)
        self.assertEqual("release-notes/v1.4.0.md", release.notes_file)

    def test_rejects_a_code_the_updater_would_misorder(self) -> None:
        with self.assertRaisesRegex(gate.ReleaseError, "1500010400"):
            gate.parse_release(build_text(code="140"))

    def test_rejects_a_component_that_would_collide_in_the_code(self) -> None:
        with self.assertRaisesRegex(gate.ReleaseError, "below 100"):
            gate.parse_release(build_text(name="1.100.0", code="1_500_020_000"))


class PrepareTest(unittest.TestCase):
    def test_declares_the_version_and_its_code_and_keeps_the_overrides(self) -> None:
        bumped = gate.bump_build(build_text(), gate.Release((1, 10, 0)))
        self.assertEqual("1.10.0", gate.parse_release(bumped).name)
        self.assertIn("versionCode = 1_500_011_000", bumped)
        self.assertIn("versionCode = versionCodeOverride", bumped)

    def test_dates_the_unreleased_entries_and_leaves_it_empty(self) -> None:
        changelog = "# Changelog\n\n## [Unreleased]\n\n### Fixed\n\n- A fix.\n"
        dated = gate.date_changelog(changelog, gate.Release((1, 4, 1)), gate.datetime.date(2026, 11, 23))
        self.assertEqual(
            "# Changelog\n\n## [Unreleased]\n\n## [1.4.1] - 2026-11-23\n\n### Fixed\n\n- A fix.\n", dated
        )


class PublishedVersionTest(unittest.TestCase):
    def test_compares_numerically_and_ignores_other_tags(self) -> None:
        release = gate.Release((1, 10, 0))
        gate.require_newer_than_published(release, ["v1.9.9", "nightly", "v1.2.0"])

    def test_rejects_a_republished_or_older_version(self) -> None:
        for version in [(1, 4, 0), (1, 3, 9)]:
            with self.assertRaises(gate.ReleaseError):
                gate.require_newer_than_published(gate.Release(version), ["v1.4.0"])


class ReleaseOnlyCommitTest(unittest.TestCase):
    version_bump = (
        "--- a/app/build.gradle.kts\n+++ b/app/build.gradle.kts\n@@ -150,2 +150,2 @@\n"
        "-        versionCode = 1_500_010_400\n+        versionCode = 1_500_010_401\n"
        '-        versionName = "1.4.0"\n+        versionName = "1.4.1"\n'
    )

    def test_version_notes_and_changelog_keep_the_earlier_result(self) -> None:
        paths = [gate.APP_BUILD, "CHANGELOG.md", "release-notes/v1.4.1.md"]
        self.assertTrue(gate.is_release_only(paths, self.version_bump))

    def test_a_baseline_profile_needs_a_new_check(self) -> None:
        profile = "app/src/release/generated/baselineProfiles/baseline-prof.txt"
        self.assertFalse(gate.is_release_only([profile], ""))

    def test_any_other_build_file_change_needs_a_new_check(self) -> None:
        diff = self.version_bump + "+        minSdk = 30\n"
        self.assertFalse(gate.is_release_only([gate.APP_BUILD], diff))

    def test_a_source_change_needs_a_new_check(self) -> None:
        paths = ["CHANGELOG.md", "app/src/main/java/Feature.kt"]
        self.assertFalse(gate.is_release_only(paths, ""))


def listing(*paths: str, blob: str = "a" * 40) -> str:
    return "".join(f"100644 blob {blob}\t{path}\0" for path in paths)


class InputKeyTest(unittest.TestCase):
    code = ("app/src/main/java/Feature.kt", "gradle.properties", ".github/workflows/verify.yml")

    def test_prose_notes_skills_and_github_settings_keep_the_key(self) -> None:
        extra = (
            "README.md",
            ".docs/notes.md",
            "docs/product-constraints.md",
            "site/README.md",
            "release-notes/v1.0.0.md",
            ".github/dependabot.yml",
            ".github/claude/design_review.py",
            ".codex/skills/theoria-release/SKILL.md",
            ".codex/skills/theoria-release/theoria-release.ts",
        )
        self.assertEqual(gate.input_key(listing(*self.code)), gate.input_key(listing(*self.code, *extra)))

    def test_build_inputs_change_the_key(self) -> None:
        base = gate.input_key(listing(*self.code))
        for path in [
            "core-sources/src/test/resources/site/README.md",
            "scripts/check.sh",
            ".jscpd.json",
            ".github/workflows/device-validation.yml",
            ".github/workflows/release.yml",
            "site/open/index.html",
            "docs/adr/0001-comment-links.md",
            "docs/adr/unguarded.txt",
        ]:
            with self.subTest(path=path):
                self.assertNotEqual(base, gate.input_key(listing(*self.code, path)))

    def test_subsystem_docs_change_the_key_adr_0299(self) -> None:
        base = gate.input_key(listing(*self.code))
        for path in ["docs/subsystems/README.md", "docs/subsystems/media.md"]:
            with self.subTest(path=path):
                self.assertNotEqual(base, gate.input_key(listing(*self.code, path)))

    def test_every_path_a_live_adr_names_changes_the_key(self) -> None:
        root = SCRIPTS_DIR.parent
        tracked = gate.git("-C", str(root), "ls-files", "-z").split("\0")
        for record in check_adrs.records(root):
            if record.superseded:
                continue
            for heading in ("Applies to", "Guarded by"):
                for bullet in check_adrs.bullets(record.text, heading):
                    for place in check_adrs.resolve(bullet, record.name, root, {}, set())[0]:
                        named = place.relative_to(root).as_posix()
                        files = [path for path in tracked if path == named or path.startswith(f"{named}/")]
                        with self.subTest(adr=record.name, path=named):
                            self.assertNotEqual([], files)
                            self.assertEqual([], [path for path in files if not gate.affects_checks(path)])

    def test_content_changes_the_key(self) -> None:
        self.assertNotEqual(gate.input_key(listing(*self.code)), gate.input_key(listing(*self.code, blob="b" * 40)))


class ResultRefTest(unittest.TestCase):
    """record and has against a throwaway origin, including the release-only exception."""

    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.repo = pathlib.Path(temp.name, "repo")
        origin = pathlib.Path(temp.name, "origin.git")
        subprocess.run(["git", "init", "-q", "--bare", origin], check=True)
        subprocess.run(["git", "init", "-q", self.repo], check=True)
        self.git("remote", "add", "origin", str(origin))
        self.commit({gate.APP_BUILD: 'versionCode = 1\nversionName = "1.0.0"\n'})

    def git(self, *arguments: str) -> None:
        env = {**os.environ, "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@t", "GIT_COMMITTER_NAME": "t",
               "GIT_COMMITTER_EMAIL": "t@t"}
        subprocess.run(["git", *arguments], cwd=self.repo, env=env, check=True, capture_output=True)

    def commit(self, files: dict[str, str]) -> None:
        for path, text in files.items():
            (self.repo / path).parent.mkdir(parents=True, exist_ok=True)
            (self.repo / path).write_text(text)
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "change")

    def gate(self, *arguments: str) -> int:
        return subprocess.run(
            [sys.executable, SCRIPTS_DIR / "release_gate.py", *arguments], cwd=self.repo, capture_output=True
        ).returncode

    def test_each_kind_is_recorded_separately(self) -> None:
        self.assertEqual(1, self.gate("has", "check"))
        self.assertEqual(0, self.gate("record", "check"))
        self.assertEqual(0, self.gate("has", "check"))
        self.assertEqual(1, self.gate("has", "release"))

    def test_a_docs_commit_reuses_the_result_and_a_source_commit_does_not(self) -> None:
        self.gate("record", "check")
        self.commit({"README.md": "docs"})
        self.assertEqual(0, self.gate("has", "check"))
        self.commit({"app/src/main/Feature.kt": "code"})
        self.assertEqual(1, self.gate("has", "check"))

    def test_a_version_bump_reuses_the_parent_result(self) -> None:
        self.gate("record", "release")
        self.commit({gate.APP_BUILD: 'versionCode = 2\nversionName = "1.0.1"\n', "release-notes/v1.0.1.md": "n"})
        self.assertEqual(0, self.gate("has", "release"))

    def test_same_key_leaves_out_the_parent_result_of_a_version_bump(self) -> None:
        self.gate("record", "release")
        self.commit({"README.md": "docs"})
        self.assertEqual(0, self.gate("has", "--same-key", "release"))
        self.commit({gate.APP_BUILD: 'versionCode = 2\nversionName = "1.0.1"\n', "release-notes/v1.0.1.md": "n"})
        self.assertEqual(0, self.gate("has", "release"))
        self.assertEqual(1, self.gate("has", "--same-key", "release"))

    def test_a_version_set_from_an_expression_is_not_a_release_only_change(self) -> None:
        self.gate("record", "check")
        self.commit({gate.APP_BUILD: 'versionCode = computed()\nversionName = "1.0.0"\n'})
        self.assertEqual(1, self.gate("has", "check"))

    def test_a_landed_release_commit_must_carry_the_approved_version_and_notes(self) -> None:
        self.commit({gate.APP_BUILD: 'versionCode = 2\nversionName = "1.0.1"\n', "release-notes/v1.0.1.md": "New\n"})
        notes = self.repo.parent / "notes.md"
        notes.write_text("\nNew\n\n")
        self.assertEqual(0, self.gate("approved", "1.0.1", str(notes), "HEAD"))
        self.assertEqual(1, self.gate("approved", "1.0.2", str(notes), "HEAD"))
        self.assertEqual(1, self.gate("approved", "1.0.1", str(notes), "HEAD^"))
        notes.write_text("Other")
        self.assertEqual(1, self.gate("approved", "1.0.1", str(notes), "HEAD"))

    def test_moving_a_checked_file_into_the_release_notes_needs_a_new_result(self) -> None:
        self.commit({"docs/adr/0001-rule.md": "rule"})
        self.gate("record", "check")
        (self.repo / "docs/adr/0001-rule.md").unlink()
        self.commit({"release-notes/v1.0.1.md": "rule"})
        self.assertEqual(1, self.gate("has", "check"))


class ReleasePushTest(unittest.TestCase):
    """One repository stands for GitHub: https is rewritten to it, and a stand-in `ssh` serves it."""

    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = pathlib.Path(temp.name)
        self.repo = self.root / "repo"
        self.github = self.root / "github.git"
        subprocess.run(["git", "init", "-q", "--bare", self.github], check=True)
        subprocess.run(["git", "init", "-q", self.repo], check=True)
        self.git("config", "user.name", "t")
        self.git("config", "user.email", "t@t")
        self.git("remote", "add", "origin", "https://github.com/owner/name.git")
        self.git("config", f"url.{self.github}.insteadOf", "https://github.com/owner/name.git")
        self.commit({gate.APP_BUILD: 'versionCode = 1\nversionName = "1.0.0"\n'})
        self.git("push", "-q", "origin", "HEAD:refs/heads/main")
        self.commit({gate.APP_BUILD: 'versionCode = 2\nversionName = "1.0.1"\n', "release-notes/v1.0.1.md": "n"})
        self.used_ssh = self.root / "used-ssh"
        self.key = self.root / "release-key"
        self.serve_ssh(f'exec git receive-pack "{self.github}"')

    def serve_ssh(self, command: str) -> None:
        ssh = self.root / "bin" / "ssh"
        ssh.parent.mkdir(exist_ok=True)
        ssh.write_text(f'#!/bin/sh\ntouch "{self.used_ssh}"\n{command}\n')
        ssh.chmod(0o755)

    def git(self, *arguments: str) -> str:
        return subprocess.run(["git", *arguments], cwd=self.repo, check=True, capture_output=True, text=True).stdout

    def commit(self, files: dict[str, str]) -> None:
        for path, text in files.items():
            (self.repo / path).parent.mkdir(parents=True, exist_ok=True)
            (self.repo / path).write_text(text)
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "change")

    def push_error(self) -> str:
        self.push(status=1)
        return self.stderr

    def push(self, status: int = 0) -> str:
        env = {**os.environ, "THEORIA_RELEASE_KEY": str(self.key), "PATH": f"{self.root / 'bin'}:{os.environ['PATH']}"}
        env.pop("GIT_SSH_COMMAND", None)
        result = subprocess.run([sys.executable, SCRIPTS_DIR / "release_gate.py", "push"], cwd=self.repo, env=env,
                                capture_output=True, text=True)
        self.assertEqual(status, result.returncode, result.stderr)
        self.stderr = result.stderr
        return result.stdout

    def landed(self) -> bool:
        main = subprocess.run(["git", "-C", self.github, "rev-parse", "main"], capture_output=True, text=True).stdout
        return main == self.git("rev-parse", "HEAD")

    def test_without_a_key_the_checkouts_own_credentials_push(self) -> None:
        self.assertIn("own credentials", self.push())
        self.assertTrue(self.landed())
        self.assertFalse(self.used_ssh.exists())

    def test_the_release_key_pushes_when_it_exists(self) -> None:
        self.key.write_text("key")
        self.assertIn("Pushed with the release deploy key.", self.push())
        self.assertTrue(self.landed())
        self.assertTrue(self.used_ssh.exists())

    def test_a_refused_key_still_releases_and_says_so(self) -> None:
        self.key.write_text("key")
        self.serve_ssh("echo refused-by-github >&2; exit 1")
        output = self.push()
        self.assertIn("own credentials", output)
        self.assertIn("refused-by-github", output)
        self.assertTrue(self.landed())

    def test_when_both_are_refused_the_keys_reason_is_kept(self) -> None:
        self.key.write_text("key")
        self.serve_ssh("echo refused-by-github >&2; exit 1")
        hook = self.github / "hooks" / "pre-receive"
        hook.write_text("#!/bin/sh\nexit 1\n")
        hook.chmod(0o755)
        self.assertIn("refused-by-github", self.push_error())

    def test_a_url_rewrite_off_ssh_is_not_counted_as_the_release_key(self) -> None:
        self.key.write_text("key")
        self.git("config", "--add", f"url.{self.github}.insteadOf", "git@github.com:owner/name.git")
        self.assertIn("own credentials", self.push())

    def test_a_commit_already_on_main_is_not_attributed_to_anyone(self) -> None:
        self.key.write_text("key")
        self.push()
        self.assertIn("what pushed it is unknown", self.push())

    def test_only_one_release_commit_on_top_of_main_is_pushed(self) -> None:
        self.key.write_text("key")
        self.commit({"app/Feature.kt": "class Feature"})
        self.push(status=1)
        self.git("reset", "-q", "--hard", "HEAD~2")
        self.commit({"app/Feature.kt": "class Feature"})
        self.push(status=1)
        self.git("reset", "-q", "--hard", "HEAD~1")
        self.commit({"CHANGELOG.md": "notes without a version bump"})
        self.push(status=1)
        self.assertFalse(self.used_ssh.exists())


if __name__ == "__main__":
    unittest.main()
