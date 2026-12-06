#!/usr/bin/env python3
"""Regression coverage for rejecting stale runtime provenance before packaging."""
import copy
import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


SPEC = importlib.util.spec_from_file_location("mdk_runtime_verify", Path(__file__).with_name("verify.py"))
VERIFY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(VERIFY)


class RuntimeCacheTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.work = Path(self.directory.name)
        self.recipes = {"build.sh": "reviewed-build-recipe"}
        self.verifier = "reviewed-verification-tool"
        self.receipt = {
            "recipe_sources": self.recipes.copy(), "ndk": VERIFY.NDK_VERSION,
            "source_archive_sha256": VERIFY.SOURCE_SHA, "ffmpeg_commit": VERIFY.COMMIT,
            "verification_tool_sha256": self.verifier, "reference_sdk": VERIFY.reference_sdk(),
            "api": 24, "external_tls": False, "license": "LGPL-2.1-or-later", "abis": {},
        }
        self.files = {
            "lib/libffmpeg.so": "sha256", "config.h": "config_h_sha256",
            "config_components.h": "config_components_h_sha256", "config.mak": "config_mak_sha256",
            "mdk-ffmpeg-smoke": "smoke_sha256",
        }
        for abi in ("armeabi-v7a", "arm64-v8a"):
            record = {}
            for name, field in self.files.items():
                output = self.work / "output" / abi / name
                output.parent.mkdir(parents=True, exist_ok=True)
                output.write_bytes(f"verified {abi} {name}".encode())
                record[field] = VERIFY.sha(output)
            self.receipt["abis"][abi] = record

    def validate(self, receipt=None, abis=("armeabi-v7a", "arm64-v8a")):
        VERIFY.verify_cache(self.receipt if receipt is None else receipt,
            self.recipes, self.work, abis, self.verifier)

    def test_accepts_intact_dual_abi_and_single_abi_cache(self):
        self.validate()
        self.validate(abis=("arm64-v8a",))

    def test_rejects_each_changed_output_in_either_abi(self):
        for abi in ("armeabi-v7a", "arm64-v8a"):
            for name in self.files:
                with self.subTest(abi=abi, name=name):
                    output = self.work / "output" / abi / name
                    content = output.read_bytes()
                    output.write_bytes(content + b"tampered")
                    with self.assertRaisesRegex(ValueError, "Cached output changed"):
                        self.validate()
                    output.write_bytes(content)

    def test_rejects_changed_reference_sdk_and_build_or_verification_inputs(self):
        for field in ("recipe_sources", "ndk", "source_archive_sha256", "ffmpeg_commit",
                "verification_tool_sha256", "reference_sdk"):
            with self.subTest(field=field):
                receipt = copy.deepcopy(self.receipt)
                receipt[field] = "stale or unreviewed"
                with self.assertRaisesRegex(ValueError, "input fingerprint changed"):
                    self.validate(receipt)

    def test_rejects_changed_runtime_policy(self):
        for field, value in (("api", 21), ("external_tls", True), ("license", "GPL-3.0")):
            with self.subTest(field=field):
                receipt = copy.deepcopy(self.receipt)
                receipt[field] = value
                with self.assertRaisesRegex(ValueError, "Runtime policy changed"):
                    self.validate(receipt)

    def test_reference_sdk_is_optional_but_an_unreviewed_sdk_is_rejected(self):
        VERIFY.verify_sdk(None)
        sdk = self.work / "reference-sdk"
        fixture = {}
        for name in VERIFY.MDK_SDK_LIBRARIES:
            library = sdk / "lib" / name
            library.parent.mkdir(parents=True, exist_ok=True)
            library.write_bytes(f"sdk {name}".encode())
            fixture[name] = hashlib.sha256(library.read_bytes()).hexdigest()
        with patch.object(VERIFY, "MDK_SDK_LIBRARIES", fixture):
            VERIFY.verify_sdk(sdk)
            for name in fixture:
                with self.subTest(name=name):
                    library = sdk / "lib" / name
                    data = library.read_bytes()
                    library.write_bytes(data + b"changed")
                    with self.assertRaisesRegex(ValueError, "Unreviewed reference MDK SDK library"):
                        VERIFY.verify_sdk(sdk)
                    library.write_bytes(data)


if __name__ == "__main__":
    unittest.main()
