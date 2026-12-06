"""Archive boundary regressions; no SDK cache, generated Maven repo or APK is changed."""
import copy
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import warnings
import zipfile


SPEC = importlib.util.spec_from_file_location("package_fvp", Path(__file__).with_name("package-fvp.py"))
PACKAGING = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PACKAGING)


def sha(data):
    return hashlib.sha256(data).hexdigest()


DISABLED = "GPL VERSION3 NONFREE OPENSSL GNUTLS MBEDTLS LIBTLS TLS_PROTOCOL HTTPS_PROTOCOL".split()
ENABLED = ("NETWORK HTTP_PROTOCOL TCP_PROTOCOL FILE_PROTOCOL CRYPTO_PROTOCOL HLS_DEMUXER "
           "H264_DECODER HEVC_DECODER AAC_DECODER DCA_DECODER TRUEHD_DECODER MEDIACODEC "
           "ZLIB PNG_DECODER PNG_ENCODER").split()


class PackagingTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="novum-runtime-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.work = self.root / "runtime"
        self.work.mkdir()
        self.recipes = self.root / "recipes"
        recipe_sources = {}
        for name in PACKAGING.RECIPE_FILES:
            path = self.recipes / name
            path.parent.mkdir(parents=True, exist_ok=True)
            content = ("recipe " + name + "\n").encode()
            path.write_bytes(content)
            recipe_sources[name] = sha(content)
        self.start_patch("RECIPE_ROOT", self.recipes)
        self.original = {"AndroidManifest.xml": b"manifest", "classes.jar": b"unchanged-jar"}
        for abi in PACKAGING.ALL_ABIS:
            for name in ("libc++_shared.so", "libffmpeg.so", "libfvp.so", "libmdk.so"):
                self.original[f"jni/{abi}/{name}"] = f"original {abi}/{name}".encode()
        self.start_patch("ORIGINAL_COHORT", PACKAGING.inventory(self.original))
        self.start_patch("UNCHANGED_COHORT", PACKAGING.inventory(self.original, True))
        self.start_patch("ORIGINAL_ARM", {
            abi: sha(self.original[f"jni/{abi}/libffmpeg.so"]) for abi in PACKAGING.ABIS
        })
        receipt = dict(ffmpeg_commit=PACKAGING.FFMPEG_COMMIT,
                       source_archive_sha256=PACKAGING.SOURCE_SHA,
                       ndk="28.2.13676358", api=24, external_tls=False,
                       license="LGPL-2.1-or-later", recipe_sources=recipe_sources, abis={})
        for abi in PACKAGING.ABIS:
            out = self.work / "output" / abi
            (out / "lib").mkdir(parents=True)
            library = ("replacement " + abi).encode()
            (out / "lib/libffmpeg.so").write_bytes(library)
            contents = {
                "config.h": "".join(f"#define CONFIG_{name} 0\n" for name in DISABLED).encode(),
                "config_components.h": "".join(f"#define CONFIG_{name} 1\n" for name in ENABLED).encode(),
                "config.mak": b"CONFIG_GPL=no\n", "COPYING.LGPLv2.1": b"LGPL license fixture\n",
                "LICENSE.md": b"FFmpeg license fixture\n", "exports.txt": b"avcodec_version\n",
            }
            for name, content in contents.items():
                (out / name).write_bytes(content)
            receipt["abis"][abi] = dict(
                sha256=sha(library), bytes=len(library), config_h_sha256=sha(contents["config.h"]),
                config_components_h_sha256=sha(contents["config_components.h"]),
                config_mak_sha256=sha(contents["config.mak"]), minimum_elf_load_alignment=16384,
                needed=["libc.so"], exports=1080,
            )
        self.verification = self.work / "runtime-verification.json"
        self.verification.write_text(json.dumps(receipt), encoding="utf-8")
        self.archive = self.root / "fvp_release-1.0.aar"
        with zipfile.ZipFile(self.archive, "w") as archive:
            for name, content in self.original.items():
                archive.writestr(name, content)
        self.module = self.archive.with_suffix(".module")
        self.metadata = dict(formatVersion="1.1", component=dict(group="com.mediadevkit.fvp", module="fvp_release", version="1.0"), variants=[
            dict(name=variant, files=[dict(name=self.archive.name, url=self.archive.name, size=0)])
            for variant in ("releaseApiElements-published", "releaseRuntimeElements-published")
        ])
        self.module.write_text(json.dumps(self.metadata), encoding="utf-8")

    def start_patch(self, name, value):
        context = patch.object(PACKAGING, name, value)
        context.start()
        self.addCleanup(context.stop)

    def package(self):
        return PACKAGING.package(self.archive, self.work)

    def packaged(self):
        self.package()
        return PACKAGING.read_entries(self.archive)

    def edit_receipt(self, mutate):
        receipt = json.loads(self.verification.read_text())
        mutate(receipt)
        self.verification.write_text(json.dumps(receipt), encoding="utf-8")

    def assert_metadata_integrity(self):
        artifact = self.archive.read_bytes()
        for variant in json.loads(self.module.read_bytes())["variants"]:
            record = variant["files"][0]
            self.assertEqual(len(artifact), record["size"])
            for algorithm in ("md5", "sha1", "sha256", "sha512"):
                self.assertEqual(hashlib.new(algorithm, artifact).hexdigest(), record[algorithm])
        for path in (self.archive, self.module):
            for algorithm in ("md5", "sha1", "sha256", "sha512"):
                self.assertEqual(hashlib.new(algorithm, path.read_bytes()).hexdigest(),
                                 path.with_name(path.name + "." + algorithm).read_text())

    def test_replaces_only_arm_runtime_and_publishes_complete_checksums(self):
        entries = self.packaged()
        for name, content in self.original.items():
            if name in {f"jni/{abi}/libffmpeg.so" for abi in PACKAGING.ABIS}:
                self.assertNotEqual(content, entries[name])
            else:
                self.assertEqual(content, entries[name], name)
        receipt = json.loads(entries[PACKAGING.RECEIPT])
        self.assertFalse(receipt["mdk_playback_validated"])
        self.assertEqual(json.loads(self.verification.read_text())["recipe_sources"], receipt["recipe_sources"])
        self.assertNotIn(str(self.root), entries[PACKAGING.RECEIPT].decode())
        self.assertEqual(set(PACKAGING.ABIS), set(receipt["abis"]))
        self.assert_metadata_integrity()

    def test_repeated_packaging_is_byte_identical(self):
        first = self.package()
        artifact, metadata = self.archive.read_bytes(), self.module.read_bytes()
        second = self.package()
        self.assertEqual(first, second)
        self.assertEqual(artifact, self.archive.read_bytes())
        self.assertEqual(metadata, self.module.read_bytes())
        self.assert_metadata_integrity()

    def test_gradle_module_version_header_precedes_component(self):
        self.package()
        metadata = json.loads(self.module.read_text())
        self.assertEqual("formatVersion", next(iter(metadata)))
        self.assertEqual("1.1", metadata["formatVersion"])
        self.assertEqual(self.metadata["component"], metadata["component"])
        self.assert_metadata_integrity()

    def test_repairs_previously_sorted_module_metadata(self):
        # This is the malformed order produced by an earlier package-fvp run.
        self.module.write_text(json.dumps(self.metadata, sort_keys=True))
        self.assertEqual("component", next(iter(json.loads(self.module.read_text()))))
        self.package()
        self.assertEqual("formatVersion", next(iter(json.loads(self.module.read_text()))))
        self.assert_metadata_integrity()

    def test_stale_recipe_receipt_rejected_before_archive_is_changed(self):
        (self.recipes / "build.sh").write_bytes(b"new build recipe")
        original = self.archive.read_bytes()
        with self.assertRaisesRegex(ValueError, "recipe changed"):
            self.package()
        self.assertEqual(original, self.archive.read_bytes())

    def test_revalidated_archive_rejects_new_repository_recipe(self):
        entries = self.packaged()
        (self.recipes / "prepare_merge.py").write_bytes(b"changed linker adaptation")
        with self.assertRaisesRegex(ValueError, "recipe changed"):
            PACKAGING.validate_packaged(entries)

    def test_missing_recipe_record_is_rejected(self):
        self.edit_receipt(lambda record: record.pop("recipe_sources"))
        with self.assertRaisesRegex(ValueError, "recipe changed"):
            self.package()

    def test_unknown_sdk_content_rejected_before_archive_is_changed(self):
        with zipfile.ZipFile(self.archive, "a") as archive:
            archive.writestr("jni/x86/libmdk.so.new", b"not a native entry")
        # Corrupt a pinned library while retaining a valid archive.
        entries = PACKAGING.read_entries(self.archive)
        entries["jni/x86/libmdk.so"] += b"changed"
        with zipfile.ZipFile(self.archive, "w") as archive:
            for name, content in entries.items():
                archive.writestr(name, content)
        original = self.archive.read_bytes()
        with self.assertRaisesRegex(ValueError, "Unreviewed original SDK"):
            self.package()
        self.assertEqual(original, self.archive.read_bytes())

    def test_duplicate_zip_entries_rejected(self):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.archive, "a") as archive:
                archive.writestr("classes.jar", b"ambiguous")
        with self.assertRaisesRegex(ValueError, "Duplicate AAR entries"):
            self.package()

    def test_runtime_modified_after_verification_is_rejected(self):
        (self.work / "output/armeabi-v7a/lib/libffmpeg.so").write_bytes(b"modified")
        with self.assertRaisesRegex(ValueError, "Verified runtime changed"):
            self.package()

    def test_configuration_modified_after_verification_is_rejected(self):
        (self.work / "output/arm64-v8a/config.mak").write_bytes(b"different flags")
        with self.assertRaisesRegex(ValueError, "Verified configuration changed"):
            self.package()

    def test_invalid_module_does_not_partially_overwrite_aar(self):
        self.module.write_text(json.dumps(dict(variants=[])))
        original = self.archive.read_bytes()
        with self.assertRaisesRegex(ValueError, "API and runtime"):
            self.package()
        self.assertEqual(original, self.archive.read_bytes())

    def test_duplicate_ass_library_is_rejected(self):
        entries = self.packaged()
        entries["jni/arm64-v8a/libass.so"] = b"unwanted duplicate"
        with self.assertRaisesRegex(ValueError, "native inventory"):
            PACKAGING.validate_packaged(entries)

    def test_untouched_sdk_library_cannot_be_replaced_with_receipt(self):
        entries = self.packaged()
        entries["jni/arm64-v8a/libmdk.so"] = b"unreviewed MDK"
        with self.assertRaisesRegex(ValueError, "unchanged SDK"):
            PACKAGING.validate_packaged(entries)

    def test_changed_aar_payload_rejected(self):
        entries = self.packaged()
        entries["jni/armeabi-v7a/libffmpeg.so"] += b"tampered"
        with self.assertRaisesRegex(ValueError, "Replacement mismatch"):
            PACKAGING.validate_packaged(entries)

    def test_tls_and_license_claims_are_checked_against_embedded_configuration(self):
        entries = self.packaged()
        for flag in ("GPL", "VERSION3", "NONFREE", "TLS_PROTOCOL", "HTTPS_PROTOCOL"):
            with self.subTest(flag=flag):
                altered = copy.deepcopy(entries)
                name = PACKAGING.PREFIX + "armeabi-v7a/config.h"
                altered[name] = altered[name].replace(f"CONFIG_{flag} 0".encode(), f"CONFIG_{flag} 1".encode())
                receipt = json.loads(altered[PACKAGING.RECEIPT])
                receipt["abis"]["armeabi-v7a"]["files"]["config.h"] = sha(altered[name])
                altered[PACKAGING.RECEIPT] = json.dumps(receipt).encode()
                with self.assertRaisesRegex(ValueError, "disabled configuration"):
                    PACKAGING.validate_packaged(altered)

    def test_external_tls_dependency_rejected_even_with_updated_payload_hash(self):
        entries = self.packaged()
        name = "jni/arm64-v8a/libffmpeg.so"
        entries[name] += b"wolfSSL"
        receipt = json.loads(entries[PACKAGING.RECEIPT])
        receipt["abis"]["arm64-v8a"].update(sha256=sha(entries[name]), bytes=len(entries[name]))
        entries[PACKAGING.RECEIPT] = json.dumps(receipt).encode()
        with self.assertRaisesRegex(ValueError, "Unexpected dependency"):
            PACKAGING.validate_packaged(entries)


if __name__ == "__main__":
    unittest.main()
