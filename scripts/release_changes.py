#!/usr/bin/env python3
"""Generate release-specific notes using only published ancestor releases and committed fragments."""
import os
import re
import subprocess
import sys

FRAGMENT_DIR = "docs/release-notes/"
VERSION = re.compile(r"^v1\.0\.(\d+)$")


def git(*args, check=True):
    return subprocess.run(["git", *args], check=check, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def previous_release(head, current_tag, tags):
    current = VERSION.fullmatch(current_tag)
    if not current:
        raise ValueError("Unexpected release tag: " + current_tag)
    candidates = []
    for tag in set(tags):
        match = VERSION.fullmatch(tag)
        if not match or int(match.group(1)) >= int(current.group(1)):
            continue
        commit = git("rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}", check=False)
        if commit.returncode != 0:
            continue
        sha = commit.stdout.strip()
        if git("merge-base", "--is-ancestor", sha, head, check=False).returncode != 0:
            continue
        distance = int(git("rev-list", "--count", f"{sha}..{head}").stdout.strip())
        candidates.append((distance, -int(match.group(1)), tag, sha))
    return min(candidates) if candidates else None


def generate(head, current_tag, published_tags):
    base = previous_release(head, current_tag, published_tags)
    lines = ["## Что изменилось", ""]
    if base:
        _, _, tag, sha = base
        lines.append(f"Изменения относительно предыдущего опубликованного релиза в истории этой сборки: **{tag}**.")
        revision = f"{sha}..{head}"
        if sha == git("rev-parse", f"{head}^{{commit}}").stdout.strip():
            return "\n".join(lines + ["", "Повторная сборка того же коммита: изменений исходного кода относительно указанного релиза нет.", ""])
        diff_args = [sha, head]
    else:
        lines.append("Предыдущий опубликованный релиз в истории сборки не найден; показаны доступные сведения текущей сборки.")
        revision = head
        # No trustworthy baseline: only fragments introduced by the current commit.
        parent = git("rev-parse", f"{head}^", check=False)
        diff_args = [parent.stdout.strip(), head] if parent.returncode == 0 else [git("hash-object", "-w", "-t", "tree", "/dev/null").stdout.strip(), head]

    changed = git("diff", "--name-only", "--diff-filter=AM", *diff_args, "--", FRAGMENT_DIR).stdout.splitlines()
    fragments = []
    for path in changed:
        if not path.startswith(FRAGMENT_DIR) or not path.endswith(".md"):
            continue
        result = git("show", f"{head}:{path}", check=False)
        if result.returncode == 0 and result.stdout.strip():
            fragments.append(result.stdout.strip())
    if fragments:
        lines += ["", *[fragment + "\n" for fragment in fragments]]
    else:
        lines += ["", "Подготовленного описания изменений для этого интервала нет; ниже приведён список коммитов."]

    log = git("log", "--reverse", "--format=- %s (`%h`)", "--max-count=30", revision).stdout.strip()
    if log:
        lines += ["", "### Коммиты сборки", log]
        count = int(git("rev-list", "--count", revision).stdout.strip())
        if count > 30:
            lines.append(f"Показаны последние 30 из {count} коммитов.")
    return "\n".join(lines) + "\n"


def main():
    head = os.environ["GITHUB_SHA"]
    repo = os.environ["GITHUB_REPOSITORY"]
    tag = sys.argv[1]
    result = subprocess.run([
        "gh", "api", f"repos/{repo}/releases?per_page=100", "--paginate", "--jq",
        ".[] | select(.draft == false and .prerelease == false) | .tag_name"
    ], check=True, text=True, stdout=subprocess.PIPE)
    print(generate(head, tag, result.stdout.splitlines()), end="")


if __name__ == "__main__":
    main()
