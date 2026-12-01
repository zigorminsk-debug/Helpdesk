#!/usr/bin/env python3
"""Propose the next version from published GitHub releases; never reserve it here."""
import os
import re
import subprocess
import sys

VERSION = re.compile(r"^v(\d+)\.(\d+)\.(\d+)$")


def next_version(tags):
    numbers = []
    for tag in tags:
        match = VERSION.fullmatch(tag.strip())
        if not match:
            continue
        major, minor, patch = map(int, match.groups())
        if (major, minor) > (1, 0):
            raise ValueError(f"Published release {tag} uses a newer version series; manual migration is required")
        if (major, minor) == (1, 0):
            numbers.append(patch)
    if not numbers:
        raise ValueError("No published v1.0.N releases found; refusing to guess a version")
    number = max(numbers) + 1
    if number > 65535:
        raise ValueError("Windows version limit reached; manual migration is required")
    return number


def available(tag):
    result = subprocess.run(["git", "ls-remote", "--exit-code", "--refs", "--tags", "origin", f"refs/tags/{tag}"],
                            text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if result.returncode == 0:
        raise RuntimeError(f"Tag {tag} already exists, possibly from an unfinished draft; resolve it before retrying")
    if result.returncode != 2:
        raise RuntimeError(f"Could not verify remote tag {tag}: {result.stderr.strip()}")


def main():
    repo = os.environ["GITHUB_REPOSITORY"]
    result = subprocess.run([
        "gh", "api", f"repos/{repo}/releases?per_page=100", "--paginate", "--jq",
        ".[] | select(.draft == false) | .tag_name"
    ], check=True, text=True, stdout=subprocess.PIPE)
    number = next_version(result.stdout.splitlines())
    tag = f"v1.0.{number}"
    if len(sys.argv) == 3 and sys.argv[1] == "--verify":
        if sys.argv[2] != tag:
            raise RuntimeError(f"Version changed since build: expected {tag}, got {sys.argv[2]}. Start a fresh build.")
        available(tag)
        print(f"Next version {tag} is still available", file=sys.stderr)
    elif len(sys.argv) == 1:
        available(tag)
        print(f"version_name=1.0.{number}")
        print(f"version_code={1000 + number}")
        print(f"apk_name=help-csl-v1.0.{number}.apk")
        print(f"Provisional candidate: {tag}", file=sys.stderr)
    else:
        raise ValueError("Use without arguments or --verify <tag>")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, subprocess.CalledProcessError) as exc:
        print(f"Version selection failed: {exc}", file=sys.stderr)
        sys.exit(1)
