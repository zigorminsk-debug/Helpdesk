#!/usr/bin/env python3
"""Ensure a draft contains all three uploaded, nonempty installer assets before publication."""
import json
import subprocess
import sys


def validate(release, expected):
    if not release.get("isDraft"):
        raise ValueError("Expected an unpublished draft")
    assets = {item.get("name"): item for item in release.get("assets", [])}
    for name in expected:
        item = assets.get(name)
        if not item or item.get("state") != "uploaded" or item.get("size", 0) <= 0:
            raise ValueError(f"Missing or incomplete asset: {name}")


def main():
    if len(sys.argv) < 3:
        raise ValueError("Expected a tag and at least one asset name")
    result = subprocess.run(["gh", "release", "view", sys.argv[1], "--json", "isDraft,assets"],
                            check=True, text=True, stdout=subprocess.PIPE)
    validate(json.loads(result.stdout), sys.argv[2:])


if __name__ == "__main__":
    main()
