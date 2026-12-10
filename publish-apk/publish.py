#!/usr/bin/env python3
"""Publish an APK into an App Drawer catalog (GitHub repo with catalog.json + one release per version).

Mirrors what the App Drawer app does on "Publish", so both stay interchangeable. Standard library only
(Pillow is optional, used to shrink the launcher icon). Environment variables:
  APK_PATH, CATALOG_REPO (owner/repo), CATALOG_TOKEN, CATALOG_BRANCH, CHANGELOG, APP_NAME,
  APP_DESCRIPTION, APP_CATEGORY, plus GITHUB_API_URL / GITHUB_UPLOADS_URL overrides (used by the tests).
"""
import base64
import datetime
import glob
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

API = os.environ.get("GITHUB_API_URL", "https://api.github.com").rstrip("/")
UPLOADS = os.environ.get("GITHUB_UPLOADS_URL", "https://uploads.github.com").rstrip("/")


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(f"GitHub API {status}: {message}")
        self.status = status


def find_aapt2():
    roots = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"), "/usr/local/lib/android/sdk"]
    for root in filter(None, roots):
        found = sorted(glob.glob(os.path.join(root, "build-tools", "*", "aapt2")))
        if found:
            return found[-1]
    sys.exit("aapt2 not found (set ANDROID_HOME to an SDK with build-tools)")


def read_apk(path):
    out = subprocess.run([find_aapt2(), "dump", "badging", path], capture_output=True, check=True).stdout.decode("utf-8", "replace")
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", out)
    if not m:
        sys.exit("Could not read package/version from the APK")
    package, code, version_name = m.group(1), int(m.group(2)), m.group(3) or m.group(2)
    label = re.search(r"^application-label:'([^']*)'", out, re.M)
    icons = re.findall(r"^application-icon-(\d+):'([^']+)'", out, re.M)
    icon_path = max(icons, key=lambda x: int(x[0]))[1] if icons else None
    icon_png = None
    if icon_path and icon_path.lower().endswith((".png", ".webp")):
        with zipfile.ZipFile(path) as z:
            icon_png = shrink_icon(z.read(icon_path))
    return package, code, version_name, (label.group(1) if label else package), icon_png


def shrink_icon(data):
    """Return a <=192px PNG (base64) or None when it can't be produced."""
    try:
        from PIL import Image
        img = Image.open(io.BytesIO(data)).convert("RGBA")
        img.thumbnail((192, 192))
        buf = io.BytesIO()
        img.save(buf, "PNG", optimize=True)
        return base64.b64encode(buf.getvalue()).decode()
    except Exception as e:  # Pillow missing or odd image: icon is optional
        print(f"note: skipping icon ({e})")
        return None


class Github:
    def __init__(self, repo, token, branch):
        self.repo, self.token, self.branch = repo, token, branch

    def call(self, method, url, body=None, accept="application/vnd.github+json", raw=None, ctype="application/json"):
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        req = urllib.request.Request(url, data=data, method=method)
        req.add_header("Accept", accept)
        req.add_header("Authorization", f"Bearer {self.token}")
        req.add_header("X-GitHub-Api-Version", "2022-11-28")
        if data is not None:
            req.add_header("Content-Type", ctype)
        try:
            with urllib.request.urlopen(req, timeout=600) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            payload = e.read().decode("utf-8", "replace")
            try:
                payload = json.loads(payload).get("message", payload)
            except Exception:
                pass
            raise ApiError(e.code, payload)

    def fetch_catalog(self):
        url = f"{API}/repos/{self.repo}/contents/catalog.json?ref={self.branch}"
        try:
            _, body = self.call("GET", url)
        except ApiError as e:
            if e.status != 404:
                raise
            self.call("GET", f"{API}/repos/{self.repo}")  # raises if the repo itself is missing/inaccessible
            return {"schema": 1, "apps": []}, None
        meta = json.loads(body)
        if meta.get("content"):
            text = base64.b64decode(meta["content"]).decode("utf-8")
        else:  # >1 MB: ask for the raw bytes
            text = self.call("GET", url, accept="application/vnd.github.raw+json")[1].decode("utf-8")
        return json.loads(text), meta["sha"]

    def put_catalog(self, catalog, sha, message):
        content = base64.b64encode(json.dumps(catalog, indent=2, ensure_ascii=False).encode()).decode()
        body = {"message": message, "content": content, "branch": self.branch}
        if sha:
            body["sha"] = sha
        self.call("PUT", f"{API}/repos/{self.repo}/contents/catalog.json", body)

    def update_catalog(self, message, transform):
        for _ in range(4):
            catalog, sha = self.fetch_catalog()
            try:
                self.put_catalog(transform(catalog), sha, message)
                return
            except ApiError as e:
                if e.status not in (409, 422):
                    raise
                time.sleep(1)
        sys.exit("catalog.json kept changing while saving; please re-run")


def main():
    apk = os.environ["APK_PATH"]
    repo = os.environ["CATALOG_REPO"]
    gh = Github(repo, os.environ["CATALOG_TOKEN"], os.environ.get("CATALOG_BRANCH") or "main")
    changelog = os.environ.get("CHANGELOG", "")

    package, code, version_name, label, icon = read_apk(apk)
    with open(apk, "rb") as f:
        raw = f.read()
    sha256, size = hashlib.sha256(raw).hexdigest(), len(raw)
    print(f"APK: {package} {version_name} (code {code}), {size} bytes")

    catalog, sha = gh.fetch_catalog()
    if sha is None:
        gh.put_catalog(catalog, None, "Initialize App Drawer catalog")
        catalog, sha = gh.fetch_catalog()
    existing = next((a for a in catalog["apps"] if a["packageName"] == package), None)
    if existing and any(v["versionCode"] == code for v in existing["versions"]):
        sys.exit(f"versionCode {code} is already published for {existing['name']}. Bump versionCode.")
    if existing and existing["versions"] and code < max(v["versionCode"] for v in existing["versions"]):
        print("warning: this is older than the latest published version")

    name = os.environ.get("APP_NAME") or (existing or {}).get("name") or label
    tag = re.sub(r"[^A-Za-z0-9._-]", "_", f"{package}-v{version_name}")
    file_name = re.sub(r"[^A-Za-z0-9._-]", "_", f"{package}-{version_name}.apk")

    _, body = gh.call("POST", f"{API}/repos/{repo}/releases", {
        "tag_name": tag, "target_commitish": gh.branch, "name": f"{name} {version_name}",
        "body": changelog, "draft": False, "prerelease": False,
    })
    release_id = json.loads(body)["id"]

    def cleanup():
        try:
            gh.call("DELETE", f"{API}/repos/{repo}/releases/{release_id}")
            gh.call("DELETE", f"{API}/repos/{repo}/git/refs/tags/{tag}")
        except ApiError:
            pass

    try:
        url = f"{UPLOADS}/repos/{repo}/releases/{release_id}/assets?name={urllib.parse.quote(file_name)}"
        _, body = gh.call("POST", url, raw=raw, ctype="application/vnd.android.package-archive")
        asset = json.loads(body)
        version = {
            "versionName": version_name, "versionCode": code, "tag": tag, "releaseId": release_id,
            "assetId": asset["id"], "assetName": file_name, "size": asset.get("size", size), "sha256": sha256,
            "changelog": changelog,
            "publishedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        }

        def transform(cat):
            old = next((a for a in cat["apps"] if a["packageName"] == package), None)
            entry = {
                "packageName": package,
                "name": name,
                "description": (old or {}).get("description") or os.environ.get("APP_DESCRIPTION", ""),
                "category": (old or {}).get("category") or os.environ.get("APP_CATEGORY") or "Other",
                "iconPng": (old or {}).get("iconPng") or icon,
                "versions": sorted((old or {}).get("versions", []) + [version], key=lambda v: -v["versionCode"]),
            }
            apps = [a for a in cat["apps"] if a["packageName"] != package] + [entry]
            return {**cat, "apps": sorted(apps, key=lambda a: a["name"].lower())}

        gh.update_catalog(f"Publish {name} {version_name}", transform)
    except BaseException:
        cleanup()
        raise
    print(f"Published {name} {version_name} (code {code}) to {repo}")


if __name__ == "__main__":
    main()
