#!/usr/bin/env python3
"""Offline policy/self-test for RELEASETOOL02A pure functions."""

from __future__ import annotations

import importlib.util
from pathlib import Path
import tempfile


ROOT = Path(__file__).resolve().parents[2]
DRIVER = ROOT / "tools/release02/promote-github-beta.py"

spec = importlib.util.spec_from_file_location("release02a", DRIVER)
assert spec and spec.loader
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def expect_error(fn, marker: str) -> None:
    try:
        fn()
    except module.PromotionError as exc:
        assert marker in str(exc), (marker, str(exc))
    else:
        raise AssertionError(f"expected PromotionError containing {marker}")


record = {
    "SOURCE_COMMIT": "1" * 40,
    "SOURCE_TREE": "2" * 40,
    "VERSION_NAME": "0.80.0-beta.1",
    "VERSION_CODE": "300",
    "APPLICATION_ID": "io.github.brealorg.subshell",
    "SIGNER_CERT_SHA256": "AA:BB",
    "APK_SHA256": "a" * 64,
    "APK_SIZE_BYTES": "123",
    "PREVIEW_APK": "/tmp/example.apk",
    "RELEASE_GATE": "PASS",
}

module.validate_record_values(record)
module.validate_topology(record["SOURCE_COMMIT"], "3" * 40, "brealorg/subshell")

names = module.asset_names(record["VERSION_NAME"])
assert names == (
    "Subshell-0.80.0-beta.1.apk",
    "Subshell-0.80.0-beta.1.apk.sha256",
    "release-record.txt",
)

public_record = module.public_record_text(
    record,
    "brealorg/subshell",
    "3" * 40,
    "v0.80.0-beta.1",
    names[0],
)
assert "app_source_commit=" + "1" * 40 in public_record
assert "app_source_private_commit_public=NO" in public_record
# SECAUDIT26: the record names the public snapshot and no longer says the
# source is unpublished.
assert "app_source_public_repository=brealorg/subshell-source-public" in public_record
assert "app_source_public_tag=v0.80.0-beta.1" in public_record
assert "app_source_public_tree=" + record["SOURCE_TREE"] in public_record
assert "app_source_publicly_pushed" not in public_record
assert "PROJECT_INFRA_SITE_RELEASES_ONLY" not in public_record
assert "public_release_target_commit=" + "3" * 40 in public_record
assert "qualified_apk_rebuilt=NO_BIT_IDENTICAL_PREVIEW_PROMOTION" in public_record

expected = {
    names[0]: ("a" * 64, 123),
    names[1]: ("b" * 64, 90),
    names[2]: ("c" * 64, 500),
}

payload_exact = {
    "tag_name": "v0.80.0-beta.1",
    "target_commitish": "3" * 40,
    "prerelease": False,
    "draft": False,
    "name": "Subshell 0.80.0-beta.1",
    "assets": [
        {
            "name": name,
            "state": "uploaded",
            "digest": f"sha256:{sha}",
            "size": size,
        }
        for name, (sha, size) in expected.items()
    ],
}

missing = module.verify_release_payload(
    payload_exact,
    tag="v0.80.0-beta.1",
    title="Subshell 0.80.0-beta.1",
    public_target="3" * 40,
    expected_assets=expected,
    allow_missing_assets=False,
)
assert missing == set()

payload_missing = dict(payload_exact)
payload_missing["assets"] = payload_exact["assets"][:1]
missing = module.verify_release_payload(
    payload_missing,
    tag="v0.80.0-beta.1",
    title="Subshell 0.80.0-beta.1",
    public_target="3" * 40,
    expected_assets=expected,
    allow_missing_assets=True,
)
assert missing == {names[1], names[2]}

expect_error(
    lambda: module.verify_release_payload(
        payload_missing,
        tag="v0.80.0-beta.1",
        title="Subshell 0.80.0-beta.1",
        public_target="3" * 40,
        expected_assets=expected,
        allow_missing_assets=False,
    ),
    "REMOTE_MISSING_ASSETS",
)

payload_unexpected = dict(payload_exact)
payload_unexpected["assets"] = payload_exact["assets"] + [
    {
        "name": "unexpected.bin",
        "state": "uploaded",
        "digest": "sha256:" + "d" * 64,
        "size": 1,
    }
]
expect_error(
    lambda: module.verify_release_payload(
        payload_unexpected,
        tag="v0.80.0-beta.1",
        title="Subshell 0.80.0-beta.1",
        public_target="3" * 40,
        expected_assets=expected,
        allow_missing_assets=True,
    ),
    "REMOTE_UNEXPECTED_ASSETS",
)

payload_wrong_digest = dict(payload_exact)
payload_wrong_digest["assets"] = [dict(x) for x in payload_exact["assets"]]
payload_wrong_digest["assets"][0]["digest"] = "sha256:" + "0" * 64
expect_error(
    lambda: module.verify_release_payload(
        payload_wrong_digest,
        tag="v0.80.0-beta.1",
        title="Subshell 0.80.0-beta.1",
        public_target="3" * 40,
        expected_assets=expected,
        allow_missing_assets=False,
    ),
    "REMOTE_ASSET_DIGEST_MISMATCH",
)

# RELEASE48_RELEASES_ARE_NOT_PRERELEASES_V1: a pre-release is not a published version.
payload_prerelease = dict(payload_exact)
payload_prerelease["prerelease"] = True
expect_error(
    lambda: module.verify_release_payload(
        payload_prerelease,
        tag="v0.80.0-beta.1",
        title="Subshell 0.80.0-beta.1",
        public_target="3" * 40,
        expected_assets=expected,
        allow_missing_assets=False,
    ),
    "REMOTE_RELEASE_IS_PRERELEASE",
)

proof = dict(record)
proof["VERSION_NAME"] = "0.80.0-beta.1-proof"
expect_error(lambda: module.validate_record_values(proof), "PROOF_VERSION_FORBIDDEN")

expect_error(
    lambda: module.validate_topology(record["SOURCE_COMMIT"], "main", "brealorg/subshell"),
    "PUBLIC_TARGET_NOT_IMMUTABLE_SHA",
)

with tempfile.TemporaryDirectory() as temp_dir:
    path = Path(temp_dir) / "record.env"
    path.write_text("A=1\nA=2\n")
    expect_error(lambda: module.parse_env_record(path), "DUPLICATE_KEY")

# RELEASETOOLREVIEW01_EXISTING_ONLY_NEVER_PUBLISHES_V1: --existing-only never
# creates the release or uploads an asset it lacks; without it a missing asset
# is still completed.
remote_calls: list[str] = []
module.release_create = lambda **kw: remote_calls.append("create")
module.release_upload_missing = lambda **kw: remote_calls.append("upload") or sorted(kw["missing"])


def reconcile(payload, existing_only):
    module.gh_release_payload = lambda repo, tag: payload
    return module.reconcile_release(
        repo="brealorg/subshell",
        tag="v0.80.0-beta.1",
        public_target="3" * 40,
        title="Subshell 0.80.0-beta.1",
        notes_file=Path("/tmp/notes.md"),
        assets={},
        expected_assets=expected,
        existing_only=existing_only,
    )


expect_error(lambda: reconcile(None, True), "EXISTING_ONLY_RELEASE_NOT_PRESENT")
expect_error(lambda: reconcile(payload_missing, True), "REMOTE_MISSING_ASSETS_")
assert remote_calls == [], remote_calls
assert reconcile(payload_exact, True) == (False, True, [])
assert remote_calls == [], remote_calls
assert reconcile(payload_missing, False) == (False, True, sorted([names[1], names[2]]))
assert remote_calls == ["upload"], remote_calls
assert reconcile(None, False)[0] is True
assert remote_calls == ["upload", "create"], remote_calls

# RELEASETOOLREVIEW01_BUILD_TOOLS_SORT_BY_NUMBER_V1: 36.1.0 is newer than 9.0.0.
assert sorted(["9.0.0", "36.1.0", "35.0.1"], key=module._natural_key)[-1] == "36.1.0"

# SECHARDEN08_A_TAG_ON_ANOTHER_COMMIT_STOPS_THE_RELEASE_V1: a tag that already exists must
# point to the release's public target; annotated tags are followed.
import json as _json
import subprocess as _subprocess


def fake_run(answers):
    def run(argv, *, cwd=None, check=True):
        body = answers[argv[2]]
        if body is None:
            return _subprocess.CompletedProcess(argv, 1, "", "HTTP 404: Not Found")
        return _subprocess.CompletedProcess(argv, 0, _json.dumps(body), "")
    return run


real_run = module.run
module.run = fake_run({"repos/r/git/ref/tags/v1": None})
assert module.gh_tag_commit("r", "v1") is None
module.run = fake_run({"repos/r/git/ref/tags/v1": {"object": {"type": "commit", "sha": "3" * 40}}})
assert module.gh_tag_commit("r", "v1") == "3" * 40
module.run = fake_run({
    "repos/r/git/ref/tags/v1": {"object": {"type": "tag", "sha": "9" * 40}},
    "repos/r/git/tags/" + "9" * 40: {"object": {"type": "commit", "sha": "4" * 40}},
})
assert module.gh_tag_commit("r", "v1") == "4" * 40
expect_error(lambda: module.require_tag_free_or_on_target("r", "v1", "3" * 40), "REMOTE_TAG_ON_ANOTHER_COMMIT")
module.run = fake_run({"repos/r/git/ref/tags/v1": {"object": {"type": "commit", "sha": "3" * 40}}})
module.require_tag_free_or_on_target("r", "v1", "3" * 40)
module.run = real_run
print("PASS=SECHARDEN08_A_TAG_ON_ANOTHER_COMMIT_STOPS_THE_RELEASE")
print("PASS=RELEASETOOLREVIEW01_EXISTING_ONLY_NEVER_CREATES_OR_UPLOADS")
print("PASS=RELEASETOOLREVIEW01_BUILD_TOOLS_SORT_BY_NUMBER")
print("PASS=RELEASETOOL02A_CANONICAL_PUBLIC_ASSET_NAMES")
print("PASS=RELEASETOOL02A_PRIVATE_PUBLIC_TOPOLOGY")
print("PASS=RELEASETOOL02A_EXPLICIT_IMMUTABLE_PUBLIC_TARGET")
print("PASS=RELEASETOOL02A_LOCALE_INDEPENDENT_ASSET_SET")
print("PASS=RELEASETOOL02A_RESUME_MISSING_ASSET_CLASSIFICATION")
print("PASS=RELEASETOOL02A_FAIL_CLOSED_WRONG_OR_UNEXPECTED_ASSETS")
print("PASS=RELEASETOOL02A_PROOF_VERSION_FORBIDDEN")
print("PASS=RELEASETOOL02A_PUBLIC_PROVENANCE_RECORD")
print("RESULT=SUBSHELL_RELEASETOOL02A_SELFTEST_PASS")
