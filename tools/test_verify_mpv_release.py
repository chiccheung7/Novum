"""Regression checks for the MPV verifier's native artifact boundaries.

Run: python -m unittest discover -s tools -p test_verify_mpv_release.py
Fixtures are small ELF/ZIP artifacts, not a device or release-build substitute.
"""

import importlib.util
import io
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile


spec = importlib.util.spec_from_file_location("verify_mpv", Path(__file__).with_name("verify-mpv-release.py"))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)


def elf64(alignment=16384):
    data = bytearray(256)
    data[:7] = b"\x7fELF\x02\x01\x01"
    struct.pack_into("<HHIQQQIHHHHHH", data, 16,
                     3, 183, 1, 0, 64, 0, 0, 64, 56, 1, 0, 0, 0)
    struct.pack_into("<IIQQQQQQ", data, 64, 1, 5, 0, 0, 0, 256, 256, alignment)
    return bytes(data)


def native_result(change=None):
    source, target = io.BytesIO(), io.BytesIO()
    files = {f"lib/arm64-v8a/{name}": elf64() for name in gate.COHORT}
    with zipfile.ZipFile(source, "w") as upstream:
        for path, data in files.items():
            upstream.writestr(path.replace("lib/", "jni/", 1), data)
    if change:
        change(files)
    with zipfile.ZipFile(target, "w") as apk:
        for path, data in files.items():
            apk.writestr(path, data)
    issues = []
    with zipfile.ZipFile(source) as upstream, zipfile.ZipFile(target) as apk:
        rows = gate.verify_native(apk, upstream, {"arm64-v8a"}, None, issues)
    return rows, issues


class NativeBoundaryTests(unittest.TestCase):
    def test_complete_exact_cohort(self):
        rows, issues = native_result()
        self.assertEqual([], issues)
        self.assertEqual(4, len(rows))
        self.assertTrue(all(row["comparison"] == "raw-exact" for row in rows))

    def test_valid_elf_with_different_bytes_is_rejected(self):
        def change(files):
            path = "lib/arm64-v8a/libmpv.so"
            data = bytearray(files[path])
            data[-1] ^= 1
            files[path] = bytes(data)
        _, issues = native_result(change)
        self.assertTrue(any("Native bytes differ" in issue for issue in issues))

    def test_missing_library_fails(self):
        _, issues = native_result(lambda files: files.pop("lib/arm64-v8a/libplayer.so"))
        self.assertTrue(any("Missing cohort library" in issue for issue in issues))

    def test_legacy_or_extra_abi_cannot_hide_in_valid_cohort(self):
        for path in ("lib/arm64-v8a/libvlcjni.so", "lib/arm64-v8a/libvlc.so",
                     "lib/arm64-v8a/libvlccore.so", "lib/arm64-v8a/libavcodec.so",
                     "lib/arm64-v8a/libswscale.so", "lib/x86_64/libmpv.so"):
            with self.subTest(path=path):
                _, issues = native_result(lambda files: files.update({path: elf64()}))
                self.assertTrue(any("Legacy" in issue or "Packaged ABIs" in issue for issue in issues))

    def test_64bit_4k_load_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "alignment below 16384"):
            gate.elf_loads(elf64(4096), "arm64-v8a", "libplayer.so")

    def test_load_address_must_match_file_offset_modulo_alignment(self):
        data = bytearray(elf64())
        struct.pack_into("<Q", data, 80, 4096)
        with self.assertRaisesRegex(ValueError, "invalid PT_LOAD"):
            gate.elf_loads(bytes(data), "arm64-v8a", "libplayer.so")

    def test_empty_program_table_and_wrong_machine_fail(self):
        for offset, value in ((56, 0), (18, 62)):
            data = bytearray(elf64())
            struct.pack_into("<H", data, offset, value)
            with self.assertRaises(ValueError):
                gate.elf_loads(bytes(data), "arm64-v8a", "libmpv.so")

    def test_armv7_only_audited_two_libraries_may_use_4k(self):
        data = bytearray(256)
        data[:7] = b"\x7fELF\x01\x01\x01"
        struct.pack_into("<HHIIIIIHHHHHH", data, 16,
                         3, 40, 1, 0, 52, 0, 0, 52, 32, 1, 0, 0, 0)
        struct.pack_into("<IIIIIIII", data, 52, 1, 0, 0, 0, 256, 256, 5, 4096)
        for name in ("libplayer.so", "libc++_shared.so"):
            self.assertFalse(gate.elf_loads(bytes(data), "armeabi-v7a", name)["all_loads_16k"])
        for name in ("libmpv.so", "libffmpeg.so"):
            with self.assertRaises(ValueError):
                gate.elf_loads(bytes(data), "armeabi-v7a", name)

    def test_zip_crc_is_actually_read(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "corrupted.apk"
            with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_STORED) as archive:
                archive.writestr("asset", b"crc-fixture")
            path.write_bytes(path.read_bytes().replace(b"crc-fixture", b"bad-fixture"))
            with self.assertRaises((ValueError, zipfile.BadZipFile)):
                gate.checked_zip(path)


if __name__ == "__main__":
    unittest.main()
