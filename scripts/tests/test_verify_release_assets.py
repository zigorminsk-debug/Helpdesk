import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("verify_release_assets", Path(__file__).resolve().parents[1] / "verify_release_assets.py")
assets = importlib.util.module_from_spec(spec)
spec.loader.exec_module(assets)


class VerifyReleaseAssetsTest(unittest.TestCase):
    def test_only_complete_drafts_can_be_published(self):
        release = {"isDraft": True, "assets": [{"name": "app.apk", "state": "uploaded", "size": 3}]}
        assets.validate(release, ["app.apk"])
        for bad in [
            {"isDraft": False, "assets": release["assets"]},
            {"isDraft": True, "assets": []},
            {"isDraft": True, "assets": [{"name": "app.apk", "state": "new", "size": 3}]},
            {"isDraft": True, "assets": [{"name": "app.apk", "state": "uploaded", "size": 0}]},
        ]:
            with self.assertRaises(ValueError): assets.validate(bad, ["app.apk"])
