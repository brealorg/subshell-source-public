#!/usr/bin/env python3
"""Selftest for RELNOTES03 (release-notes.py): the published 1.0.11 and 1.0.12
notes come out word for word from their scopes, pictures sit between the
highlights and the thanks, and a bad `media` list is refused."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TOOL = ROOT / "tools/release-scope/release-notes.py"
SHA = "0123456789abcdef0123456789abcdef01234567"

# As published on GitHub (worklog/v111 and v112 release-notes.md).
PUBLISHED_111 = """Subshell 1.0.11: posts that mention you, feeds that keep their place, and many fixes

Highlights:
- Mentions in posts: when someone names you as u/yourname in a post, it shows in Activity and you get a notification. Turn it off under Notifications › Notification types.
- Feeds keep their place: going from All to Home and back, or picking a feed from the side menu, no longer jumps to the top. Only a tap on the Home tab does.
- Back from All or Popular follows your gesture, like Back everywhere else.
- Direct Chat reconnects by itself after a dropped connection, and a reaction is never sent twice.
- Manage post: Reddit's refusals, unread flair lists and lost answers are explained properly, and flair can be removed in every community.
- Spanish: wording corrected by a native speaker (Publicación, Reportar, vídeo, etiqueta).
- Bug fixes: Reddit data export, spoilers in text, videos and headset buttons, polls, saved items, diagnostics and much more.
- If something does not work for you, tell us on r/subshell or GitHub.

Thanks to @Dr-Khal for fixing the Spanish wording.

Source: https://github.com/brealorg/subshell-source-public/tree/v1.0.11 (snapshot of this release).
"""
PUBLISHED_112_TAIL = """- If something does not work for you, tell us on r/subshell or GitHub.

Source: https://github.com/brealorg/subshell-source-public/tree/v1.0.12 (snapshot of this release).
"""

failures = []


def run(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, "-I", str(TOOL), *args], capture_output=True, text=True, env={"PYTHONDONTWRITEBYTECODE": "1"}
    )


def expect(name: str, ok: bool) -> None:
    print(("PASS=" if ok else "FAIL=") + name)
    if not ok:
        failures.append(name)


with tempfile.TemporaryDirectory() as tmp:
    tmp_path = Path(tmp)

    def spec_with(edit) -> str:
        spec = json.loads((ROOT / "tools/release-scope/v111.json").read_text())
        edit(spec)
        path = tmp_path / f"spec-{len(list(tmp_path.iterdir()))}.json"
        path.write_text(json.dumps(spec))
        return str(path)

    out = run("render", str(ROOT / "tools/release-scope/v111.json"), "--public-commit", SHA)
    expect("PUBLISHED_1_0_11_WORD_FOR_WORD", out.returncode == 0 and out.stdout == PUBLISHED_111)
    out = run("render", str(ROOT / "tools/release-scope/v112.json"), "--public-commit", SHA)
    expect("PUBLISHED_1_0_12_WORD_FOR_WORD", out.returncode == 0 and out.stdout.endswith(PUBLISHED_112_TAIL))

    pictures = [
        {"path": "site/assets/screenshots/a.webp", "alt": "First & best"},
        {"path": "site/assets/media/b.png", "alt": "Second"},
    ]
    with_media = spec_with(lambda s: s.__setitem__("media", pictures))
    out = run("render", with_media, "--public-commit", SHA)
    block = (
        "<p>\n"
        f'  <img src="https://raw.githubusercontent.com/brealorg/subshell/{SHA}/site/assets/screenshots/a.webp" alt="First &amp; best" width="240">\n'
        f'  <img src="https://raw.githubusercontent.com/brealorg/subshell/{SHA}/site/assets/media/b.png" alt="Second" width="240">\n'
        "</p>"
    )
    expect(
        "PICTURES_BETWEEN_HIGHLIGHTS_AND_THANKS",
        out.returncode == 0
        and f"or GitHub.\n\n{block}\n\nThanks to @Dr-Khal" in out.stdout
        and out.stdout.replace(block + "\n\n", "") == PUBLISHED_111,
    )
    expect("CHECK_ACCEPTS_MEDIA", run("check", with_media).returncode == 0)

    refused = [
        ("MEDIA_INSIDE_RELEASE", lambda s: s["release"].__setitem__("media", pictures)),
        ("TOO_MANY_PICTURES", lambda s: s.__setitem__(
            "media", [{"path": f"site/assets/p{i}.webp", "alt": "x"} for i in range(5)]
        )),
        ("PICTURE_0_PATH", lambda s: s.__setitem__("media", [{"path": "site/assets/media/clip.mp4", "alt": "x"}])),
        ("PICTURE_0_PATH", lambda s: s.__setitem__("media", [{"path": "site/assets/../../README.md", "alt": "x"}])),
        ("PICTURE_0_PATH", lambda s: s.__setitem__("media", [{"path": "https://example.org/a.webp", "alt": "x"}])),
        ("PICTURE_0_ALT", lambda s: s.__setitem__("media", [{"path": "site/assets/a.webp", "alt": 'a "quote"'}])),
        ("PICTURE_0_ALT", lambda s: s.__setitem__("media", [{"path": "site/assets/a.webp", "alt": ""}])),
        ("PICTURE_0_FIELDS", lambda s: s.__setitem__("media", [{"path": "site/assets/a.webp"}])),
        ("PICTURE_1_TWICE", lambda s: s.__setitem__("media", [pictures[0], pictures[0]])),
    ]
    for reason, edit in refused:
        out = run("check", spec_with(edit))
        expect(f"REFUSES_{reason}", out.returncode == 1 and f"FAIL=RELNOTES03_{reason}" in out.stdout)

    out = run("render", with_media, "--public-commit", "main")
    expect("REFUSES_A_BRANCH_NAME", out.returncode == 1 and "PUBLIC_COMMIT_NOT_A_FULL_SHA" in out.stdout)

    # --public-dir: every picture must be in the public commit.
    repo = tmp_path / "public"
    git = ["git", "-C", str(repo), "-c", "user.name=t", "-c", "user.email=t@example.invalid"]
    subprocess.run(["git", "init", "-q", str(repo)], check=True)
    (repo / "site/assets/screenshots").mkdir(parents=True)
    (repo / "site/assets/screenshots/a.webp").write_bytes(b"RIFF")
    subprocess.run([*git, "add", "."], check=True)
    subprocess.run([*git, "commit", "-q", "-m", "one"], check=True)
    commit = subprocess.run([*git, "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
    notes = tmp_path / "notes.md"
    out = run("render", with_media, "--public-commit", commit, "--public-dir", str(repo), "--out", str(notes))
    expect(
        "A_MISSING_PICTURE_STOPS_THE_NOTES",
        out.returncode == 1 and "PICTURE_1_NOT_AT_PUBLIC_COMMIT" in out.stdout and not notes.exists(),
    )
    one = spec_with(lambda s: s.__setitem__("media", pictures[:1]))
    out = run("render", one, "--public-commit", commit, "--public-dir", str(repo), "--out", str(notes))
    expect("PRESENT_PICTURES_WRITE_THE_NOTES", out.returncode == 0 and notes.is_file() and commit in notes.read_text())

print("RESULT=RELNOTES03_SELFTEST_" + ("FAIL" if failures else "PASS"))
sys.exit(1 if failures else 0)
