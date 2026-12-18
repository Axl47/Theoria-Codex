#!/usr/bin/env python3
"""Release metadata and recorded check results, keyed by the code that can affect them.

Without a subcommand, it decides whether the checked-out commit can be released and whether its code
already passed scripts/check.sh. The Release workflow runs this first, and the theoria-release workflow
runs it before pushing. It prints the release identifiers, or writes them to GITHUB_OUTPUT. A missing result
is not an error: the workflow then runs the check itself.

`prepare <version> <notes-file>` writes a release commit's files: the version and its Android code,
the notes, and the dated CHANGELOG.md section.

`approved <version> <notes-file> <commit>` exits 0 when the commit is that version with those notes; the
theoria-release workflow asks it about a release commit it finds on main instead of writing.

`push` sends the release commit at HEAD to main, as the repository's release deploy key when this machine has
one (see the theoria-release skill), and with the checkout's own credentials otherwise.

The other subcommands share the result refs with check.sh and the workflows:
  input-key [<commit>]          print the key naming every result for that commit's inputs
  record <kind> [<commit>]      push refs/<kind ref>/<key> to origin
  has <kind> [<commit>]         exit 0 when that result exists on origin, 1 otherwise; --same-key leaves out
                                the parent result a release-only commit may reuse
where kind is check (scripts/check.sh), release (check.sh --part release), screenshots (check.sh --part
screenshots, Linux only) or device (emulator tests).
"""
from __future__ import annotations

import argparse
import dataclasses
import datetime
import hashlib
import os
import pathlib
import re
import shlex
import subprocess
import sys


APP_BUILD = "app/build.gradle.kts"
RELEASE_KEY = "~/.ssh/theoria-release"
VERSION_CODE_BASE = 1_500_000_000
VERSION_LINE = re.compile(r'^[+-]\s*(versionName\s*=\s*"[^"$]*"|versionCode\s*=\s*[0-9_]+)\s*$')
UNRELEASED = "## [Unreleased]\n\n"
RESULT_REFS = {
    "check": "refs/verified",
    "release": "refs/verified-release",
    "screenshots": "refs/verified-screenshots",
    "device": "refs/verified-device",
}


class ReleaseError(Exception):
    """A release metadata problem the person preparing the release has to fix."""


@dataclasses.dataclass(frozen=True)
class Release:
    version: tuple[int, int, int]

    @property
    def name(self) -> str:
        return ".".join(map(str, self.version))

    @property
    def tag(self) -> str:
        return f"v{self.name}"

    @property
    def notes_file(self) -> str:
        return f"release-notes/{self.tag}.md"

    @property
    def version_code(self) -> int:
        """The Android code the updater orders releases by, collision-free while minor and patch stay below 100."""
        major, minor, patch = self.version
        return VERSION_CODE_BASE + major * 10_000 + minor * 100 + patch


def parse_version(name: str) -> Release:
    if re.fullmatch(r"\d{1,4}\.\d{1,2}\.\d{1,2}", name) is None:
        raise ReleaseError(f"versionName {name} must be X.Y.Z with minor and patch below 100.")
    major, minor, patch = map(int, name.split("."))
    return Release((major, minor, patch))


def parse_release(build_text: str) -> Release:
    """Read the declared version and require the Android code the updater's ordering depends on."""
    name = re.search(r'^\s*versionName\s*=\s*"([^"]+)"', build_text, re.MULTILINE)
    code = re.search(r"^\s*versionCode\s*=\s*([0-9_]+)", build_text, re.MULTILINE)
    if name is None or code is None:
        raise ReleaseError(f"Could not read versionName and versionCode from {APP_BUILD}.")
    release = parse_version(name.group(1))
    if int(code.group(1).replace("_", "")) != release.version_code:
        raise ReleaseError(f"versionCode must be {release.version_code} for {release.name}.")
    return release


def set_line(text: str, pattern: str, replacement: str) -> str:
    updated, count = re.subn(pattern, replacement, text, flags=re.MULTILINE)
    if count != 1:
        raise ReleaseError(f"Expected one line in {APP_BUILD} matching {pattern}, found {count}.")
    return updated


def bump_build(build_text: str, release: Release) -> str:
    """Declare `release` in app/build.gradle.kts, leaving the Gradle-property overrides alone."""
    text = set_line(build_text, r'^(\s*versionName\s*=\s*)"[^"]*"$', rf'\g<1>"{release.name}"')
    return set_line(text, r"^(\s*versionCode\s*=\s*)[0-9_]+$", rf"\g<1>{release.version_code:_}")


def date_changelog(changelog: str, release: Release, day: datetime.date) -> str:
    """Move the [Unreleased] entries under a dated heading for `release`, leaving [Unreleased] empty."""
    if UNRELEASED not in changelog:
        raise ReleaseError("CHANGELOG.md has no [Unreleased] section.")
    return changelog.replace(UNRELEASED, f"{UNRELEASED}## [{release.name}] - {day.isoformat()}\n\n", 1)


def prepare(version: str, notes_file: str) -> Release:
    """Write the release commit's files in the current checkout."""
    release = parse_version(version)
    notes = pathlib.Path(notes_file).read_text(encoding="utf-8").strip()
    if not notes:
        raise ReleaseError(f"{notes_file} is empty.")
    build = pathlib.Path(APP_BUILD)
    build.write_text(bump_build(build.read_text(encoding="utf-8"), release), encoding="utf-8")
    pathlib.Path(release.notes_file).write_text(f"{notes}\n", encoding="utf-8")
    changelog = pathlib.Path("CHANGELOG.md")
    dated = date_changelog(changelog.read_text(encoding="utf-8"), release, datetime.date.today())
    changelog.write_text(dated, encoding="utf-8")
    return release


def require_approved(commit: str, release: Release, notes_file: str) -> None:
    """A resumed release run did not necessarily write the release commit it finds on main."""
    approved = pathlib.Path(notes_file).read_text(encoding="utf-8").strip()
    try:
        build, notes = git("show", f"{commit}:{APP_BUILD}"), git("show", f"{commit}:{release.notes_file}")
    except subprocess.CalledProcessError as error:
        raise ReleaseError(error.stderr.strip()) from error
    declared = re.search(r'^\s*versionName\s*=\s*"([^"]+)"', build, re.MULTILINE)
    if declared is None or declared.group(1) != release.name or notes != approved:
        raise ReleaseError(f"{commit[:9]} is not {release.name} with the approved notes.")


def deploy_url(origin: str) -> str | None:
    """The SSH address of a GitHub origin, or None for any other remote."""
    repository = re.fullmatch(r"(?:https://github\.com/|(?:ssh://)?git@github\.com[:/])(.+?)(?:\.git)?/?", origin)
    return f"git@github.com:{repository.group(1)}.git" if repository else None


def remote_main() -> str:
    return git("ls-remote", "origin", "refs/heads/main").split()[0]


def require_release_commit(main: str) -> None:
    """The deploy key passes the ruleset, so it may only carry one release commit on top of main."""
    parents = git("rev-list", "--parents", "-n", "1", "HEAD").split()[1:]
    bumps = APP_BUILD in git("diff", "--name-only", "HEAD^", "HEAD").splitlines() if parents == [main] else False
    if not (bumps and adds_only_release_files("HEAD")):
        raise ReleaseError("HEAD is not a release commit on top of main, so it was not pushed.")


def push_release(key: pathlib.Path) -> int:
    """Push HEAD to main as the release deploy key. The checkout's own credentials remain the fallback, which
    main's ruleset refuses once the owner's bypass is gone."""
    # Git calls a push that changes nothing a success, whichever credential it used.
    head, main = git("rev-parse", "HEAD"), remote_main()
    if main == head:
        print("The release commit was already on main, so what pushed it is unknown.")
        return 0
    require_release_commit(main)
    refspec = "HEAD:refs/heads/main"
    url = deploy_url(git("config", "--get", "remote.origin.url"))
    # The release workflow keeps only stdout, so why the key was passed over goes there too.
    reason = ""
    if key.is_file() and url is None:
        reason = "\norigin is not a GitHub address."
    elif key.is_file():
        # No ssh config or agent identity, which would let the owner's own key answer as this one, and no other
        # transport, which a url.insteadOf rewrite would use with the owner's credentials.
        ssh = (f"ssh -F /dev/null -i {shlex.quote(str(key))} -o IdentitiesOnly=yes -o IdentityAgent=none "
               "-o BatchMode=yes -o StrictHostKeyChecking=accept-new")
        pushed = subprocess.run(["git", "push", "--quiet", url, refspec], capture_output=True, text=True,
                                env={**os.environ, "GIT_SSH_COMMAND": ssh, "GIT_ALLOW_PROTOCOL": "ssh"})
        if pushed.returncode == 0:
            print("Pushed with the release deploy key.")
            return 0
        reason = f"\nThe release deploy key could not push:\n{pushed.stderr.strip()}"
        if remote_main() == head:
            print("The release commit reached main, but what pushed it is unknown.")
            return 0
    pushed = subprocess.run(["git", "push", "--quiet", "origin", refspec], capture_output=True, text=True)
    if pushed.returncode != 0:
        print(f"{pushed.stderr.strip()}{reason}", file=sys.stderr)
        return 1
    print(f"Pushed with this checkout's own credentials, not the release deploy key.{reason}")
    return 0


def require_newer_than_published(release: Release, tags: list[str]) -> None:
    published = [
        tuple(map(int, match.groups()))
        for match in (re.fullmatch(r"v(\d+)\.(\d+)\.(\d+)", tag) for tag in tags)
        if match is not None
    ]
    if published and release.version <= max(published):
        newest = ".".join(map(str, max(published)))
        raise ReleaseError(f"{release.name} must be newer than the published {newest}.")


def is_release_only(changed_paths: list[str], build_diff: str) -> bool:
    """True when a commit cannot change what scripts/check.sh verifies, beyond the version itself."""
    for path in changed_paths:
        if path == APP_BUILD:
            changed = [
                line for line in build_diff.splitlines()
                if line[:1] in "+-" and not line.startswith(("+++", "---"))
            ]
            if not all(VERSION_LINE.match(line) for line in changed):
                return False
        elif path != "CHANGELOG.md" and not path.startswith("release-notes/"):
            return False
    return True


def git(*arguments: str) -> str:
    return subprocess.run(["git", *arguments], check=True, capture_output=True, text=True).stdout.strip()


def affects_checks(path: str) -> bool:
    """False only for files no build or check reads: Markdown outside source trees, the ADRs and the subsystem
    docs, release notes, the agent skills in `.codex/`, and GitHub settings outside `.github/workflows/`, every
    file of which the Python tests or the ADRs may read. The only Markdown checks read is the ADRs
    (check_adrs.py) and the subsystem docs (check_subsystems.py); jscpd scans only Kotlin."""
    if path.startswith(".github/"):
        return path.startswith(".github/workflows/")
    if path.startswith(("release-notes/", ".codex/")):
        return False
    return not path.endswith(".md") or "/src/" in f"/{path}" or path.startswith(("docs/adr/", "docs/subsystems/"))


def input_key(listing: str) -> str:
    """Hash the NUL-separated `git ls-tree -r -z` entries that can affect the build or the checks."""
    entries = sorted(
        entry for entry in listing.split("\0") if entry and affects_checks(entry.split("\t", 1)[1])
    )
    return hashlib.sha256("\0".join(entries).encode()).hexdigest()


def commit_key(commit: str) -> str:
    return input_key(git("ls-tree", "-r", "-z", "--full-tree", commit))


def result_ref(kind: str, commit: str) -> str:
    return f"{RESULT_REFS[kind]}/{commit_key(commit)}"


def is_recorded(kind: str, commit: str) -> bool:
    return bool(git("ls-remote", "origin", result_ref(kind, commit)))


def is_verified(kind: str, commit: str = "HEAD") -> bool:
    """The commit's inputs passed, or it only adds release files to a commit whose inputs did."""
    if is_recorded(kind, commit):
        return True
    return adds_only_release_files(commit) and is_recorded(kind, f"{commit}^")


def adds_only_release_files(commit: str) -> bool:
    try:
        changed = git("diff", "--name-only", "--no-renames", f"{commit}^", commit).splitlines()
        build_diff = git("diff", "--no-color", "--unified=0", f"{commit}^", commit, "--", APP_BUILD)
    except subprocess.CalledProcessError:  # A root commit, or a shallow clone without the parent.
        return False
    return is_release_only(changed, build_diff)


def run_result_command(arguments: argparse.Namespace) -> int:
    if arguments.command == "input-key":
        print(commit_key(arguments.commit))
        return 0
    if arguments.command == "record":
        ref = result_ref(arguments.kind, arguments.commit)
        commit = git("rev-parse", "--verify", f"{arguments.commit}^{{commit}}")
        git("push", "--quiet", "origin", f"+{commit}:{ref}")
        print(f"Recorded {ref}.")
        return 0
    found = is_recorded if arguments.same_key else is_verified
    return 0 if found(arguments.kind, arguments.commit) else 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--rehearsal",
        action="store_true",
        help="Allow a version that is already published, for runs that cannot publish.",
    )
    commands = parser.add_subparsers(dest="command")
    prepare_command = commands.add_parser("prepare", help="Write a release commit's files.")
    prepare_command.add_argument("version")
    prepare_command.add_argument("notes_file")
    commands.add_parser("push", help="Push the release commit at HEAD to main.")
    approved_command = commands.add_parser("approved", help="Exit 0 when a commit is this release as approved.")
    for name in ("version", "notes_file", "commit"):
        approved_command.add_argument(name)
    key_command = commands.add_parser("input-key", help="Print the result key for a commit.")
    key_command.add_argument("commit", nargs="?", default="HEAD")
    for name, help_text in [("record", "Push a result ref."), ("has", "Exit 0 when a result exists.")]:
        command = commands.add_parser(name, help=help_text)
        command.add_argument("kind", choices=sorted(RESULT_REFS))
        command.add_argument("commit", nargs="?", default="HEAD")
        if name == "has":
            command.add_argument("--same-key", action="store_true", help="Only a result for this exact input key.")
    arguments = parser.parse_args()
    if arguments.command in ("prepare", "push", "approved"):
        try:
            if arguments.command == "prepare":
                print(f"Prepared {prepare(arguments.version, arguments.notes_file).tag}.")
                return 0
            if arguments.command == "approved":
                require_approved(arguments.commit, parse_version(arguments.version), arguments.notes_file)
                return 0
            return push_release(pathlib.Path(os.environ.get("THEORIA_RELEASE_KEY", RELEASE_KEY)).expanduser())
        except ReleaseError as error:
            print(f"::error::{error}", file=sys.stderr)
            return 1
    if arguments.command is not None:
        return run_result_command(arguments)
    try:
        release = parse_release(pathlib.Path(APP_BUILD).read_text(encoding="utf-8"))
        notes = pathlib.Path(release.notes_file)
        if not notes.is_file() or not notes.read_text(encoding="utf-8").strip():
            raise ReleaseError(f"Missing release notes: {release.notes_file}")
        if not arguments.rehearsal:
            refs = git("ls-remote", "--tags", "--refs", "origin", "v*").splitlines()
            require_newer_than_published(release, [ref.rsplit("/", 1)[1] for ref in refs])
    except ReleaseError as error:
        print(f"::error::{error}", file=sys.stderr)
        return 1

    outputs = {
        "version": release.name,
        "tag": release.tag,
        "notes-file": release.notes_file,
        "verified": str(is_verified("check")).lower(),
    }
    text = "".join(f"{key}={value}\n" for key, value in outputs.items())
    if output_path := os.environ.get("GITHUB_OUTPUT"):
        with open(output_path, "a", encoding="utf-8") as output:
            output.write(text)
    else:
        print(text, end="")
    return 0


if __name__ == "__main__":
    sys.exit(main())
