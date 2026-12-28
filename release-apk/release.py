#!/usr/bin/env python3
"""Publish a signed APK as a GitHub Release of the app's OWN repository, for App Drawer to discover.

The release gets two assets: the APK and `app-drawer.json` (package name, versionCode, versionName, label,
sha256, APK asset name, icon), so App Drawer knows what the APK is without downloading it.
Works with the workflow's built-in GITHUB_TOKEN (needs `permissions: contents: write`).

Environment: APK_PATH, GH_TOKEN, REPO (owner/name), TAG, TARGET (commit sha), RELEASE_NAME, NOTES,
ASSET_NAME, plus GITHUB_API_URL / GITHUB_UPLOADS_URL overrides (used by the tests).
"""
import hashlib
import json
import os
import re
import sys
import urllib.parse

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "publish-apk"))
from publish import ApiError, Github, read_apk  # noqa: E402

API = os.environ.get("GITHUB_API_URL", "https://api.github.com").rstrip("/")
UPLOADS = os.environ.get("GITHUB_UPLOADS_URL", "https://uploads.github.com").rstrip("/")
META_NAME = "app-drawer.json"


def safe(name):
    return re.sub(r"[^A-Za-z0-9._-]", "_", name)


def main():
    apk = os.environ["APK_PATH"]
    repo = os.environ["REPO"]
    gh = Github(repo, os.environ["GH_TOKEN"], "")

    package, code, version_name, label, icon = read_apk(apk)
    with open(apk, "rb") as f:
        raw = f.read()
    sha256 = hashlib.sha256(raw).hexdigest()
    tag = os.environ.get("TAG") or f"v{version_name}"
    asset_name = safe(os.environ.get("ASSET_NAME") or f"{repo.split('/')[-1]}-{version_name}.apk")
    if not asset_name.lower().endswith(".apk"):
        asset_name += ".apk"
    print(f"APK: {package} {version_name} (code {code}), {len(raw)} bytes -> {repo} release {tag}")

    meta = {
        "packageName": package, "versionCode": code, "versionName": version_name, "label": label,
        "sha256": sha256, "apk": asset_name, "iconPng": icon,
    }

    # Was the tag pushed by a person (keep it on failure) or will the release create it (remove it on failure)?
    try:
        gh.call("GET", f"{API}/repos/{repo}/git/ref/tags/{urllib.parse.quote(tag)}")
        tag_existed = True
    except ApiError as e:
        if e.status != 404:
            raise
        tag_existed = False

    created = False
    try:
        _, body = gh.call("GET", f"{API}/repos/{repo}/releases/tags/{urllib.parse.quote(tag)}")
        release = json.loads(body)
        if any(a["name"].lower().endswith(".apk") or a["name"] == META_NAME for a in release.get("assets", [])):
            sys.exit(f"Release {tag} already has an APK. Bump the version (tag) and run again.")
        print(f"Using the existing empty release {tag}")
    except ApiError as e:
        if e.status != 404:
            raise
        payload = {
            "tag_name": tag, "name": os.environ.get("RELEASE_NAME") or f"{label} {version_name}",
            "body": os.environ.get("NOTES", ""), "draft": False, "prerelease": False,
        }
        if os.environ.get("TARGET"):
            payload["target_commitish"] = os.environ["TARGET"]
        _, body = gh.call("POST", f"{API}/repos/{repo}/releases", payload)
        release = json.loads(body)
        created = True
    release_id = release["id"]

    def upload(name, data, ctype):
        url = f"{UPLOADS}/repos/{repo}/releases/{release_id}/assets?name={urllib.parse.quote(name)}"
        gh.call("POST", url, raw=data, ctype=ctype)

    try:
        upload(asset_name, raw, "application/vnd.android.package-archive")
        upload(META_NAME, json.dumps(meta, ensure_ascii=False, indent=2).encode("utf-8"), "application/json")
    except BaseException:
        # Never leave a half-made release behind (App Drawer would see an APK without its metadata).
        if created:
            try:
                gh.call("DELETE", f"{API}/repos/{repo}/releases/{release_id}")
                if not tag_existed:
                    gh.call("DELETE", f"{API}/repos/{repo}/git/refs/tags/{urllib.parse.quote(tag)}")
            except ApiError:
                pass
        raise
    print(f"Released {label} {version_name} (code {code}) as {repo}@{tag}")
    out = os.environ.get("GITHUB_OUTPUT")
    if out:
        with open(out, "a") as f:
            f.write(f"tag={tag}\nversion-code={code}\nversion-name={version_name}\npackage={package}\n")


if __name__ == "__main__":
    main()
