"""Tests release.py against a fake GitHub API. Needs aapt2 (ANDROID_HOME) and a real APK:
    APK_PATH=app/build/outputs/apk/release/app-release.apk python -m unittest release-apk/test_release.py
"""
import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
APK = os.environ.get("APK_PATH", os.path.join(HERE, "..", "app", "build", "outputs", "apk", "release", "app-release.apk"))


class FakeGitHub:
    def __init__(self, tag_exists=False, release=None, fail_upload=None):
        self.tag_exists, self.release, self.fail_upload = tag_exists, release, fail_upload
        self.calls, self.uploads, self.deleted = [], {}, []
        fake = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def reply(self, code, obj):
                data = json.dumps(obj).encode()
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                fake.calls.append(("GET", self.path, self.headers.get("Authorization")))
                if "/git/ref/tags/" in self.path:
                    return self.reply(200, {"ref": "x"}) if fake.tag_exists else self.reply(404, {"message": "Not Found"})
                if "/releases/tags/" in self.path:
                    return self.reply(200, fake.release) if fake.release else self.reply(404, {"message": "Not Found"})
                self.reply(404, {"message": "Not Found"})

            def do_POST(self):
                body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
                fake.calls.append(("POST", self.path, self.headers.get("Authorization")))
                if self.path.endswith("/releases"):
                    fake.release = {"id": 77, "assets": [], **json.loads(body)}
                    return self.reply(201, fake.release)
                if "/assets?name=" in self.path:
                    name = self.path.split("name=")[1]
                    if fake.fail_upload and fake.fail_upload in name:
                        return self.reply(500, {"message": "upload broke"})
                    fake.uploads[name] = (body, self.headers.get("Content-Type"))
                    return self.reply(201, {"id": len(fake.uploads), "name": name, "size": len(body)})
                self.reply(404, {"message": "Not Found"})

            def do_DELETE(self):
                fake.calls.append(("DELETE", self.path, None))
                fake.deleted.append(self.path)
                self.send_response(204)
                self.end_headers()

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.server.server_port}"

    def run(self, **env):
        out = tempfile.NamedTemporaryFile(delete=False)
        e = {**os.environ, "APK_PATH": APK, "GH_TOKEN": "tok", "REPO": "me/myapp", "TARGET": "abc123",
             "GITHUB_API_URL": self.url, "GITHUB_UPLOADS_URL": self.url, "GITHUB_OUTPUT": out.name, "NOTES": "- new stuff"}
        e.update(env)
        p = subprocess.run([sys.executable, os.path.join(HERE, "release.py")], env=e, capture_output=True, text=True)
        with open(out.name) as f:
            outputs = dict(l.split("=", 1) for l in f.read().splitlines() if "=" in l)
        os.unlink(out.name)
        return p, outputs

    def close(self):
        self.server.shutdown()


@unittest.skipUnless(os.path.exists(APK), f"no APK at {APK}")
class ReleaseTest(unittest.TestCase):
    def test_creates_release_with_apk_and_metadata(self):
        gh = FakeGitHub()
        try:
            p, outputs = gh.run(TAG="v0.9.0")
            self.assertEqual(p.returncode, 0, p.stderr + p.stdout)
            self.assertEqual(gh.release["tag_name"], "v0.9.0")
            self.assertEqual(gh.release["target_commitish"], "abc123")
            self.assertEqual(gh.release["body"], "- new stuff")
            apk_name = [n for n in gh.uploads if n.endswith(".apk")]
            self.assertEqual(len(apk_name), 1)
            body, ctype = gh.uploads["app-drawer.json"]
            self.assertEqual(ctype, "application/json")
            meta = json.loads(body)
            self.assertEqual(meta["packageName"], "com.appdrawer")
            self.assertEqual(meta["apk"], apk_name[0])
            self.assertEqual(len(meta["sha256"]), 64)
            self.assertEqual(gh.uploads[apk_name[0]][1], "application/vnd.android.package-archive")
            self.assertEqual(outputs["package"], "com.appdrawer")
            self.assertEqual(outputs["version-code"], str(meta["versionCode"]))
            self.assertTrue(all(c[2] == "Bearer tok" for c in gh.calls if c[0] != "DELETE"))
            self.assertEqual(gh.deleted, [])
        finally:
            gh.close()

    def test_default_tag_comes_from_version_name(self):
        gh = FakeGitHub()
        try:
            p, outputs = gh.run(TAG="")
            self.assertEqual(p.returncode, 0, p.stderr)
            self.assertTrue(outputs["tag"].startswith("v"))
            self.assertEqual(gh.release["tag_name"], outputs["tag"])
        finally:
            gh.close()

    def test_failed_upload_removes_release_but_keeps_a_pushed_tag(self):
        gh = FakeGitHub(tag_exists=True, fail_upload="app-drawer.json")
        try:
            p, _ = gh.run(TAG="v1.0.0")
            self.assertNotEqual(p.returncode, 0)
            self.assertEqual(gh.deleted, ["/repos/me/myapp/releases/77"])
        finally:
            gh.close()

    def test_failed_upload_removes_release_and_the_tag_it_created(self):
        gh = FakeGitHub(tag_exists=False, fail_upload=".apk")
        try:
            p, _ = gh.run(TAG="v1.0.0")
            self.assertNotEqual(p.returncode, 0)
            self.assertEqual(gh.deleted, ["/repos/me/myapp/releases/77", "/repos/me/myapp/git/refs/tags/v1.0.0"])
        finally:
            gh.close()

    def test_refuses_a_release_that_already_has_an_apk(self):
        gh = FakeGitHub(tag_exists=True, release={"id": 5, "assets": [{"name": "myapp-1.0.0.apk"}]})
        try:
            p, _ = gh.run(TAG="v1.0.0")
            self.assertNotEqual(p.returncode, 0)
            self.assertIn("already has an APK", p.stderr + p.stdout)
            self.assertEqual(gh.uploads, {})
            self.assertEqual(gh.deleted, [])
        finally:
            gh.close()

    def test_fills_an_existing_empty_release(self):
        gh = FakeGitHub(tag_exists=True, release={"id": 9, "assets": []})
        try:
            p, _ = gh.run(TAG="v1.0.0")
            self.assertEqual(p.returncode, 0, p.stderr)
            self.assertFalse(any(c[1].endswith("/releases") and c[0] == "POST" for c in gh.calls))
            self.assertIn("app-drawer.json", gh.uploads)
            self.assertTrue(any("/releases/9/assets" in c[1] for c in gh.calls))
        finally:
            gh.close()

    def test_failure_on_existing_release_never_deletes_it(self):
        gh = FakeGitHub(tag_exists=True, release={"id": 9, "assets": []}, fail_upload=".apk")
        try:
            p, _ = gh.run(TAG="v1.0.0")
            self.assertNotEqual(p.returncode, 0)
            self.assertEqual(gh.deleted, [])
        finally:
            gh.close()


if __name__ == "__main__":
    unittest.main()
