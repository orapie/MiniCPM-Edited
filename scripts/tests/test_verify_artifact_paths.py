import io
from pathlib import Path
import sys
import tempfile
import unittest
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
sys.path.insert(0, str(ROOT / "three_body_2_kb_builder/scripts"))
from portable_paths import portable_path
from verify_artifact_paths import has_host_path, verify_paths


class HostPathTest(unittest.TestCase):
    def test_relative_metadata_for_project_and_external_inputs(self):
        self.assertEqual(portable_path(ROOT / "raw_data/book.txt"), "raw_data/book.txt")
        with tempfile.TemporaryDirectory() as directory:
            self.assertEqual(portable_path(Path(directory) / "source.txt"), "source.txt")

    def test_detects_foreign_build_hosts_and_current_checkout(self):
        for path in ("/Users/example/code/main.cpp", ";/home/example/core.c;main;3;2;;",
                     r"C:\Users\example\a.cpp", r"E:\\工程\\assets\\book.txt",
                     "D:/work/tree/foo.h", str(ROOT / "app")):
            for encoding in ("utf-8", "utf-16le", "utf-16be"):
                with self.subTest(path=path, encoding=encoding):
                    self.assertTrue(has_host_path(b"\xff" + path.encode(encoding) + b"\0\0"))

    def test_ignores_device_paths_urls_and_binary_noise(self):
        for value in (b"/data/local/tmp/", b"/proc/self/status", b"/sys/devices/system/cpu",
                      b"https://example.org/a/b", b"llama.cpp-omni/src/llama-impl.cpp",
                      b"R:\\\xf3\x97\xc1\xad\xff\xf0!\x18=\x91R5\\"):
            self.assertFalse(has_host_path(value), value)

    def test_nested_jar_fails_without_printing_the_personal_path(self):
        jar = io.BytesIO()
        with ZipFile(jar, "w", ZIP_DEFLATED) as inner:
            inner.writestr("Sample.class", b"/Users/private-user/src/Sample.kt")
        with tempfile.TemporaryDirectory() as directory:
            artifact = Path(directory) / "sdk.aar"
            with ZipFile(artifact, "w", ZIP_DEFLATED) as archive:
                archive.writestr("classes.jar", jar.getvalue())
            with self.assertRaisesRegex(ValueError, "Sample.class") as error:
                verify_paths(artifact)
            self.assertNotIn("private-user", str(error.exception))

    def test_rejects_paths_in_compressed_native_code_and_sqlite(self):
        for member in ("lib/arm64-v8a/libggml.so", "assets/database/kb.sqlite3"):
            with self.subTest(member=member), tempfile.TemporaryDirectory() as directory:
                artifact = Path(directory) / "build.apk"
                with ZipFile(artifact, "w", ZIP_DEFLATED) as archive:
                    archive.writestr(member, b"\x00;/home/builder/src/test.c;func;1;2;;\x00")
                with self.assertRaisesRegex(ValueError, "Host path"):
                    verify_paths(artifact)


if __name__ == "__main__":
    unittest.main()
