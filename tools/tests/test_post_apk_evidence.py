"""Real artifact bytes and synthetic Android JUnit outputs; no private learner data."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from post_apk_evidence import checked_cases, verify_apk


class PublishedEvidenceTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.apk = self.folder / "DualSub-Replay.apk"
        self.apk.write_bytes(b"fixture")
        self.sha = "1" * 40
        info = dict(apk=self.apk.name, version="3.0.42", version_code=200042,
                    size=7, sha256=hashlib.sha256(b"fixture").hexdigest())
        (self.folder / "update-info.json").write_text(json.dumps(info), encoding="utf-8")

    def test_bound_to_exact_source_version_and_bytes(self):
        def check(tag_commit=None, version="3.0.42"):
            return verify_apk(self.folder, version, self.sha, tag_commit or self.sha)
        self.assertIn(self.sha, check())
        with self.assertRaisesRegex(ValueError, "source commit"):
            check("2"*40)
        with self.assertRaisesRegex(ValueError, "manifest"):
            check(version="3.0.43")
        self.apk.write_bytes(b"tamper!")
        with self.assertRaisesRegex(ValueError, "manifest"):
            check()

    def test_required_journey_must_actually_run_and_pass(self):
        key = "Example#practice"
        path = self.folder / "TEST-run.xml"
        def check(inside="", additional=""):
            path.write_text(f'<testsuite><testcase classname="Example" name="practice">{inside}</testcase>{additional}</testsuite>', encoding="utf8")
            return checked_cases(self.folder, [key])
        self.assertIn("1 distinct", check())
        with self.assertRaisesRegex(ValueError, "failed"):
            check("<error/>")
        with self.assertRaisesRegex(ValueError, "skipped|executed"):
            check("<skipped/>", '<testcase classname="Other" name="pass"/>')
        with self.assertRaisesRegex(ValueError, "missing"):
            checked_cases(self.folder, ["Other#absent"])
        path.unlink()
        with self.assertRaisesRegex(ValueError, "Not verified"):
            checked_cases(self.folder, [key])


if __name__ == "__main__":
    unittest.main()
