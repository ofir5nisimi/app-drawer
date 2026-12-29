"""Checks the built App Drawer APK itself: APK_PATH=... python -m unittest discover -s scripts -p "test_*.py"

Regression: on newer Android versions Wireless ADB pairing failed with
  NoSuchMethodException: com.android.org.conscrypt.Conscrypt.exportKeyingMaterial
even with the right code. libadb-android falls back to that private Android method, now blocked for apps, when the app does not
bundle its own Conscrypt. It looks the bundled one up by name, so the shrinker must not rename or drop it.
Unit tests can't see this: Robolectric brings its own Conscrypt.
"""
import glob
import os
import re
import subprocess
import tempfile
import unittest
import zipfile

APK = os.environ["APK_PATH"]


def dexdump():
    sdk = os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"]
    version = lambda p: [int(n) for n in re.findall(r"\d+", p.split("build-tools")[1])]
    return max(glob.glob(f"{sdk}/build-tools/*/dexdump"), key=version)


def class_dumps(names):
    """{class descriptor: dexdump text} for the classes really defined in the APK (not just mentioned)."""
    found = {}
    with zipfile.ZipFile(APK) as z, tempfile.TemporaryDirectory() as tmp:
        for dex in (n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)):
            text = subprocess.run([dexdump(), z.extract(dex, tmp)], capture_output=True, check=True).stdout.decode("utf8", "replace")
            for block in re.split(r"(?m)^Class #\d+ +-$", text)[1:]:
                name = re.search(r"Class descriptor +: '([^']+)'", block).group(1)
                if name in names:
                    found[name] = block
    return found


class BundledConscrypt(unittest.TestCase):
    PROVIDER = "Lorg/conscrypt/OpenSSLProvider;"
    CONSCRYPT = "Lorg/conscrypt/Conscrypt;"

    @classmethod
    def setUpClass(cls):
        cls.classes = class_dumps({cls.PROVIDER, cls.CONSCRYPT})

    def test_tls_provider_is_bundled_with_its_constructor(self):
        self.assertIn(self.PROVIDER, self.classes)
        self.assertRegex(self.classes[self.PROVIDER], r"name +: '<init>'\s+type +: '\(\)V'")

    def test_export_keying_material_is_bundled_with_the_exact_signature(self):
        self.assertIn(self.CONSCRYPT, self.classes)
        self.assertRegex(
            self.classes[self.CONSCRYPT],
            r"name +: 'exportKeyingMaterial'\s+type +: '\(Ljavax/net/ssl/SSLSocket;Ljava/lang/String;\[BI\)\[B'",
        )

    def test_native_library_is_there_for_real_phones(self):
        with zipfile.ZipFile(APK) as z:
            for abi in ("arm64-v8a", "armeabi-v7a"):
                self.assertIn(f"lib/{abi}/libconscrypt_jni.so", z.namelist())


class InstallHelper(unittest.TestCase):
    """Installs without Wi-Fi: the ADB shell starts this class by name, so the shrinker must not rename or drop it."""
    HELPER = "Lcom/appdrawer/adb/InstallHelper;"

    def test_helper_can_be_started_by_name(self):
        classes = class_dumps({self.HELPER})
        self.assertIn(self.HELPER, classes)
        self.assertRegex(
            classes[self.HELPER],
            r"name +: 'main'\s+type +: '\(\[Ljava/lang/String;\)V'\s+access +: 0x\w+ \(PUBLIC STATIC",
        )


if __name__ == "__main__":
    unittest.main()
