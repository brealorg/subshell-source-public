#!/usr/bin/env python3
"""RELNOTES03_THE_GITHUB_NOTES_COME_FROM_THE_SCOPE_V1 (owner 2026-12-08, from 1.0.13).

The GitHub release notes are written from tools/release-scope/vNNN.json, the
same approved text the app bundles, instead of by hand: headline, highlights,
the pictures in `media`, the thanks line from `credits`, and the source line.

RELNOTES03_A_RELEASE_CAN_SHOW_PICTURES_V1: `media` sits next to `release`
(never inside it: `release` is the bundled changelog entry, word for word):

    "media": [{"path": "site/assets/screenshots/account-filter-feed.webp",
               "alt": "All, with a row saying 2 posts hidden by your filters."}]

path  a picture in the public repo brealorg/subshell, under site/assets/
      (.webp .png .jpg .gif); GitHub shows no video from a repository
alt   what the picture shows, for screen readers; plain text
At most four. Each is linked at the public commit the release is published
on (raw.githubusercontent.com/<repo>/<commit>/<path>), which is pushed before
Stage A, so the picture is there when the release appears and never changes.

  release-notes.py check SPEC
      validates `media` (exit 1 with FAIL=...)
  release-notes.py render SPEC --public-commit SHA [--public-dir DIR] [--out FILE]
      the notes; with --public-dir every picture must exist at SHA in that clone
"""

from __future__ import annotations

import html
import json
import re
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True  # no __pycache__ in the tree
sys.path.insert(0, str(HERE))
import credits as credits_tool  # noqa: E402

PUBLIC_REPO = "brealorg/subshell"
SOURCE_REPO = "brealorg/subshell-source-public"
MAX_MEDIA = 4
MAX_ALT = 200
PICTURE_PATH = re.compile(r"^site/assets/[a-z0-9][a-z0-9/_-]*\.(webp|png|jpg|gif)$")
COMMIT = re.compile(r"^[0-9a-f]{40}$")
PICTURE_WIDTH = 240


def fail(reason: str) -> None:
    print(f"FAIL=RELNOTES03_{reason}")
    sys.exit(1)


def load(spec_path: str) -> dict:
    try:
        return json.loads(Path(spec_path).read_text())
    except (OSError, ValueError):
        fail("SPEC_UNREADABLE")
        raise  # unreachable


def check_media(spec: dict) -> list[dict]:
    if "media" in spec.get("release", {}):
        fail("MEDIA_INSIDE_RELEASE")
    media = spec.get("media", [])
    if not isinstance(media, list):
        fail("MEDIA_NOT_A_LIST")
    if len(media) > MAX_MEDIA:
        fail("TOO_MANY_PICTURES")
    seen = set()
    for index, item in enumerate(media):
        if not isinstance(item, dict):
            fail(f"PICTURE_{index}_NOT_AN_OBJECT")
        if set(item) != {"path", "alt"}:
            fail(f"PICTURE_{index}_FIELDS")
        path, alt = item["path"], item["alt"]
        if not isinstance(path, str) or not PICTURE_PATH.match(path) or ".." in path.split("/"):
            fail(f"PICTURE_{index}_PATH")
        if path in seen:
            fail(f"PICTURE_{index}_TWICE")
        seen.add(path)
        if (
            not isinstance(alt, str)
            or alt != alt.strip()
            or not 0 < len(alt) <= MAX_ALT
            or any(c in alt for c in '<>"\n\r\t`')
        ):
            fail(f"PICTURE_{index}_ALT")
    return media


def picture_block(media: list[dict], commit: str) -> str:
    lines = ["<p>"]
    for item in media:
        url = f"https://raw.githubusercontent.com/{PUBLIC_REPO}/{commit}/{item['path']}"
        alt = html.escape(item["alt"], quote=True)
        lines.append(f'  <img src="{url}" alt="{alt}" width="{PICTURE_WIDTH}">')
    lines.append("</p>")
    return "\n".join(lines)


def render(spec: dict, commit: str) -> str:
    if not COMMIT.match(commit):
        fail("PUBLIC_COMMIT_NOT_A_FULL_SHA")
    media = check_media(spec)
    release = spec["release"]
    version = release["versionName"]
    parts = [release["headline"].strip(), "Highlights:\n" + "\n".join(f"- {h}" for h in release["highlights"])]
    if media:
        parts.append(picture_block(media, commit))
    thanks = credits_tool.render(spec.get("credits", []), github=True)
    if thanks:
        parts.append(thanks)
    parts.append(f"Source: https://github.com/{SOURCE_REPO}/tree/v{version} (snapshot of this release).")
    return "\n\n".join(parts) + "\n"


def require_pictures(media: list[dict], public_dir: str, commit: str) -> None:
    for index, item in enumerate(media):
        found = subprocess.run(
            ["git", "-C", public_dir, "cat-file", "-e", f"{commit}:{item['path']}"],
            capture_output=True,
        )
        if found.returncode != 0:
            fail(f"PICTURE_{index}_NOT_AT_PUBLIC_COMMIT")


def main(argv: list[str]) -> None:
    if len(argv) == 2 and argv[0] == "check":
        check_media(load(argv[1]))
        print("RESULT=RELNOTES03_MEDIA_VALID")
        return
    if len(argv) >= 3 and argv[0] == "render":
        spec = load(argv[1])
        options = dict(zip(argv[2::2], argv[3::2]))
        if len(argv[2:]) % 2 or set(options) - {"--public-commit", "--public-dir", "--out"} or "--public-commit" not in options:
            fail("USAGE")
        text = render(spec, options["--public-commit"])
        if "--public-dir" in options:
            require_pictures(spec.get("media", []), options["--public-dir"], options["--public-commit"])
        if "--out" in options:
            Path(options["--out"]).write_text(text)
            print(f"NOTES_FILE={options['--out']}")
        else:
            sys.stdout.write(text)
        return
    print(__doc__)
    sys.exit(2)


if __name__ == "__main__":
    main(sys.argv[1:])
