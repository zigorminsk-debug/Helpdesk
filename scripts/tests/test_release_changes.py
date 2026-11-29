import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("release_changes", Path(__file__).resolve().parents[1] / "release_changes.py")
notes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(notes)


class ReleaseChangesTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.old = os.getcwd()
        os.chdir(self.temp.name)
        self.run_git("init", "-q")
        self.run_git("config", "user.email", "test@example.invalid")
        self.run_git("config", "user.name", "Test")
        Path("base").write_text("one")
        self.commit("Initial")
        self.run_git("tag", "v1.0.1")

    def tearDown(self):
        os.chdir(self.old)
        self.temp.cleanup()

    @staticmethod
    def run_git(*args):
        return subprocess.run(["git", *args], check=True, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE).stdout.strip()

    def commit(self, message):
        self.run_git("add", ".")
        self.run_git("commit", "-q", "-m", message)
        return self.run_git("rev-parse", "HEAD")

    def test_fragment_and_published_ancestor(self):
        Path("docs/release-notes").mkdir(parents=True)
        Path("docs/release-notes/feature.md").write_text("- Исправлена ошибка.\n")
        head = self.commit("Fix problem")
        self.run_git("tag", "v1.0.2")  # a tag alone is not a published release
        result = notes.generate(head, "v1.0.3", ["v1.0.1"])
        self.assertIn("v1.0.1", result)
        self.assertIn("Исправлена ошибка", result)
        self.assertIn("Fix problem", result)
        self.assertNotIn("v1.0.2", result)

    def test_same_commit_rebuild(self):
        head = self.run_git("rev-parse", "HEAD")
        self.assertIn("Повторная сборка", notes.generate(head, "v1.0.2", ["v1.0.1"]))

    def test_unrelated_and_future_tags_ignored(self):
        self.run_git("checkout", "-qb", "other")
        Path("other").write_text("other")
        self.commit("Other change")
        self.run_git("tag", "v1.0.9")
        self.run_git("checkout", "-q", "-")
        Path("new").write_text("new")
        head = self.commit("Actual change")
        self.assertIn("v1.0.1", notes.generate(head, "v1.0.10", ["v1.0.1", "v1.0.9", "v1.0.11"]))
        self.assertIn("Actual change", notes.generate(head, "v1.0.10", ["v1.0.1"]))

    def test_missing_baseline_is_explicit(self):
        head = self.run_git("rev-parse", "HEAD")
        self.assertIn("не найден", notes.generate(head, "v1.0.2", []))


if __name__ == "__main__":
    unittest.main()
