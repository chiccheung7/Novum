"""Recompile the locked Flutter plugin against Novum's Media3 source API.

Only the version line in the official private pub-cache build file is patched.
This is not dependency force/substitution of a precompiled 1.9.x AAR. The
generated Maven POM and the Android plugin compilation both use Media3 1.11.1.
Unknown source revisions fail closed; the documented exact patch is idempotent.
"""

import argparse
import hashlib
import json
from pathlib import Path

VERSION = "2.13.0"
ARCHIVE = "dbae03b7d74b30f2265f0d0c97849b26d2763811bbe6440b93ccd2281041c03a"
ORIGINAL = "ec250357fef4d3c7153a3c13f36b644cc69f405ec7983cf099f80bc36ab1f6ae"
PATCHED = "7e9b8619b27b702f6b93ec1eb78a6066615088ffe274cd0592fd7c1f25641a53"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pub-cache", required=True, type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    package = f"video_player_android-{VERSION}"
    stamp = args.pub_cache / "hosted-hashes/pub.dev" / f"{package}.sha256"
    if stamp.read_text().strip() != ARCHIVE:
        raise SystemExit("The Flutter Android video plugin archive is unreviewed")
    path = args.pub_cache / "hosted/pub.dev" / package / "android/build.gradle.kts"
    data = path.read_bytes()
    before = hashlib.sha256(data).hexdigest()
    if before == ORIGINAL:
        old, new = b'val exoplayerVersion = "1.9.2"', b'val exoplayerVersion = "1.11.1"'
        if data.count(old) != 1:
            raise SystemExit("Expected a single upstream Media3 declaration")
        data = data.replace(old, new)
        if hashlib.sha256(data).hexdigest() != PATCHED:
            raise SystemExit("The minimal source patch produced an unexpected file")
        path.write_bytes(data)
    elif before != PATCHED:
        raise SystemExit("Unexpected local changes in the Flutter Android plugin build file")
    receipt = {
        "package": package,
        "officialArchiveSha256": ARCHIVE,
        "buildFileOriginalSha256": ORIGINAL,
        "buildFilePatchedSha256": PATCHED,
        "media3Version": "1.11.1",
        "sourcePatch": "tools/patches/video-player-android-media3.patch",
        "strategy": "compile official locked plugin source against host Media3 API",
    }
    target = root / ".gradle/fvp-validation/video-player-source-patch.json"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print("Flutter Android video plugin source prepared for Media3 1.11.1")


if __name__ == "__main__":
    main()
