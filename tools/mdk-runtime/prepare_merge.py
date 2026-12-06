#!/usr/bin/env python3
"""Apply two checked Windows command-length adaptations to the pinned MIT script."""
import argparse
import hashlib
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--vendor", required=True, type=Path)
parser.add_argument("--output", required=True, type=Path)
args = parser.parse_args()
source = args.vendor / "mklibffmpeg.sh"
data = source.read_bytes()
assert hashlib.sha256(data).hexdigest() == "41df5650fc89853c0ce151ec8da8f8368396e5a2f575fbf518a0a3aefb25f275", "Unexpected upstream merge script"
text = data.decode("utf-8")
for kind, old in (
    ("shared", "\t$$(LD) $(SHFLAGS) $(LDFLAGS) $(LDSOFLAGS) $$(LD_O) $$(filter %.o,$$^) $(FFEXTRALIBS)"),
    ("static", "\t$$(LD) -r $(SHFLAGS_R) $(LDRFLAGS) $$(LD_O) $$(filter %.o,$$^) $(FFEXTRALIBS_R)"),
):
    assert text.count(old) == 1, "Upstream linker recipe changed"
    text = text.replace(old, "\t$$(file >libffmpeg-" + kind + ".rsp,$$(filter %.o,$$^))\n" +
        old.replace("$$(filter %.o,$$^)", "@libffmpeg-" + kind + ".rsp"))
args.output.mkdir(parents=True, exist_ok=True)
(args.output / "mklibffmpeg.sh").write_text(text, encoding="utf-8", newline="\n")
(args.output / "libffmpegres.rc.in").write_bytes((args.vendor / "libffmpegres.rc.in").read_bytes())
