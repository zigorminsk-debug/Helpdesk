import importlib.util
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("next_release_version", Path(__file__).resolve().parents[1] / "next_release_version.py")
version = importlib.util.module_from_spec(spec)
spec.loader.exec_module(version)


class NextReleaseVersionTest(unittest.TestCase):
    def test_next_published_version_ignores_run_numbers_and_non_version_tags(self):
        self.assertEqual(102, version.next_version(["v1.0.1", "v1.0.99", "v1.0.101", "garbage"]))
        self.assertEqual(102, version.next_version(["v1.0.101"]))  # failed builds add no published release
        self.assertEqual(103, version.next_version(["v1.0.101", "v1.0.102"]))

    def test_fails_closed_for_no_release_or_new_series(self):
        with self.assertRaises(ValueError): version.next_version([])
        with self.assertRaises(ValueError): version.next_version(["v1.0.101", "v2.0.0"])
        with self.assertRaises(ValueError): version.next_version(["v1.0.65535"])

    def test_tag_collision_and_remote_error_do_not_get_reused(self):
        with patch.object(version.subprocess, "run", return_value=SimpleNamespace(returncode=0, stderr="")):
            with self.assertRaises(RuntimeError): version.available("v1.0.102")
        with patch.object(version.subprocess, "run", return_value=SimpleNamespace(returncode=128, stderr="network")):
            with self.assertRaises(RuntimeError): version.available("v1.0.102")
        with patch.object(version.subprocess, "run", return_value=SimpleNamespace(returncode=2, stderr="")):
            version.available("v1.0.102")


if __name__ == "__main__":
    unittest.main()
