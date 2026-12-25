import contextlib
import importlib.util
import io
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile
import zlib


SPEC = importlib.util.spec_from_file_location(
    "verify_install_profile", Path(__file__).resolve().parents[1] / "verify_install_profile.py")
checker = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(checker)

DEX = {"classes.dex": b"dex one", "classes2.dex": b"dex two"}


def profile(checksums, classes=8_000, listed=None):
    names = b"".join(
        struct.pack("<IIIH", checksum, 10, 10, len(name)) + name.encode() for name, checksum in checksums.items())
    contents = {
        checker.DEX_FILES: struct.pack("<H", len(checksums)) + names,
        checker.CLASSES: struct.pack("<HH", 0, classes) + bytes(2 * (classes if listed is None else listed)),
    }
    header, body = b"", b""
    start = 12 + 16 * len(contents)
    for kind, content in contents.items():
        packed = zlib.compress(content)
        header += struct.pack("<IIII", kind, start + len(body), len(packed), len(content))
        body += packed
    return checker.S_FORMAT + struct.pack("<I", len(contents)) + header + body


class VerifyInstallProfileTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.apk = Path(temporary.name) / "app.apk"
        self.matching = {name: zlib.crc32(content) for name, content in DEX.items()}

    def check(self, content):
        with zipfile.ZipFile(self.apk, "w") as archive:
            for name, dex in DEX.items():
                archive.writestr(name, dex)
            if content is not None:
                archive.writestr(checker.PROFILE, content)
        errors = io.StringIO()
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(errors):
            status = checker.main([str(self.apk)])
        return status, errors.getvalue()

    def assert_refused(self, content, reason):
        status, errors = self.check(content)
        self.assertEqual(1, status)
        self.assertIn(reason, errors)

    def test_accepts_only_a_profile_made_from_the_packaged_code_adr_0357(self):
        self.assertEqual((0, ""), self.check(profile(self.matching)))
        self.assert_refused(profile({**self.matching, "classes2.dex": 1}), "other code than the APK's classes2.dex")
        self.assert_refused(profile({**self.matching, "classes3.dex": 1}), "other code than the APK's classes3.dex")

    def test_refuses_a_missing_unreadable_or_empty_profile_adr_0357(self):
        self.assert_refused(None, "is missing")
        self.assert_refused(b"pro\x00010\x00" + bytes(40), "not in the format")
        self.assert_refused(profile(self.matching)[:40], "is damaged")
        self.assert_refused(profile(self.matching, listed=0), "is damaged")
        self.assert_refused(profile({}), "covers no code")

    def test_refuses_a_profile_whose_rules_no_longer_name_the_apps_classes_adr_0357(self):
        self.assert_refused(profile(self.matching, classes=checker.MINIMUM_CLASSES - 1), "regenerate")


if __name__ == "__main__":
    unittest.main()
