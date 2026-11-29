import base64
import json
import re
import tempfile
from unittest.mock import patch
import importlib.util
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
spec = importlib.util.spec_from_file_location("create_release_history", Path(__file__).resolve().parents[1] / "create_release_history.py")
history = importlib.util.module_from_spec(spec)
spec.loader.exec_module(history)


class CreateReleaseHistoryTest(unittest.TestCase):
    def test_curated_history_future_and_candidate(self):
        base = [{"version": "1.0.100", "status": "Из архива", "changes": ["Проверено"]}]
        releases = [
            {"tag_name": "v1.0.100", "draft": False, "prerelease": False, "body": "старый шаблон"},
            {"tag_name": "v1.0.101", "draft": False, "prerelease": False, "body": "## Что изменилось\n\n- Новая функция\n\n### Коммиты сборки\n- commit"},
            {"tag_name": "v1.0.102", "draft": True, "prerelease": False, "body": "- draft"},
        ]
        entries = history.build_entries(base, releases, "v1.0.102", "## Что изменилось\n\n- Текущая функция\n\n### Коммиты сборки\n- commit")
        self.assertEqual(["1.0.102", "1.0.101", "1.0.100"], [x["version"] for x in entries])
        self.assertEqual(["Текущая функция"], entries[0]["changes"])
        self.assertEqual(["Новая функция"], entries[1]["changes"])
        self.assertEqual(["Проверено"], entries[2]["changes"])

    def test_generated_kotlin_round_trips_unicode_and_special_characters(self):
        entries = [{"version": "1.0.103", "status": "Текущая сборка", "changes": ['Тест: $VAR \\ «ёж»']}]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "History.kt"
            with patch.object(history, "SOURCE_FILE", path):
                history.write_kotlin(entries)
            block = path.read_text(encoding="utf-8").split("val chunks = listOf(", 1)[1].split(")", 1)[0]
            chunks = re.findall(r'"([A-Za-z0-9+/=]+)"', block)
            self.assertEqual(entries, json.loads(base64.b64decode("".join(chunks))))

    def test_rebuild_is_not_mislabelled_as_missing_notes(self):
        notes = "## Что изменилось\n\nПовторная сборка того же коммита: изменений исходного кода нет."
        self.assertIn("Повторная сборка", history.note_lines(notes)[0])

    def test_missing_notes_and_duplicate_candidate(self):
        self.assertIn("недоступно", history.note_lines("Старый шаблон")[0])
        with self.assertRaises(ValueError):
            history.build_entries([{"version": "1.0.102", "status": "", "changes": []}], [], "v1.0.102", "")
