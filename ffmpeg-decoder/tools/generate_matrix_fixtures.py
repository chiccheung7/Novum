"""Create tiny self-authored AVC fixtures; only their SPS color matrix differs."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

repo = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--encoder", type=Path, default=repo / ".gradle/av1-fixtures/encoder/ffmpeg-win-x86_64-v7.1.exe")
parser.add_argument("--output-dir", type=Path, default=repo / "ffmpeg-decoder/decoder/src/androidTest/assets/color-matrix")
args = parser.parse_args()
encoder_hash = "2ce797a0f88d7f067180338fb227f7b1928ea727bd9a4d7a1d022f7c52af71a3"
assert hashlib.sha256(args.encoder.read_bytes()).hexdigest() == encoder_hash, "Use the pinned imageio-ffmpeg 0.6.0 Windows encoder"
args.output_dir.mkdir(parents=True, exist_ok=True)
source = args.output_dir / "h264-bt709.h264"
commands = [
    ["-f", "lavfi", "-i", "color=c=green:s=64x48:r=24", "-frames:v", "1",
     "-c:v", "libx264", "-threads", "1", "-preset", "veryslow", "-qp", "0",
     "-pix_fmt", "yuv420p", "-color_range", "tv", "-colorspace", "bt709",
     "-color_primaries", "bt709", "-color_trc", "bt709", "-x264-params",
     "keyint=1:bframes=0:repeat-headers=1", "-f", "h264", source.name],
    ["-i", source.name, "-c:v", "copy", "-bsf:v", "h264_metadata=matrix_coefficients=8",
     "-f", "h264", "h264-ycgco.h264"],
]
for command in commands:
    subprocess.run([str(args.encoder.resolve()), "-hide_banner", "-loglevel", "error", "-y", *command],
                   cwd=args.output_dir, check=True)
files = []
for name, matrix in [(source.name, "bt709"), ("h264-ycgco.h264", "ycgco")]:
    path = args.output_dir / name
    decoded = subprocess.run([str(args.encoder.resolve()), "-hide_banner", "-i", name,
                              "-vf", "showinfo", "-f", "null", "-"],
                             cwd=args.output_dir, capture_output=True, text=True, check=True)
    assert f"color_space:{matrix}" in decoded.stderr, decoded.stderr
    assert "s:64x48" in decoded.stderr and "fmt:yuv420p" in decoded.stderr, decoded.stderr
    files.append({"file": name, "bytes": path.stat().st_size,
                  "sha256": hashlib.sha256(path.read_bytes()).hexdigest(), "matrix": matrix})
manifest = {"content_origin": "Synthetic constant-green pixels; no third-party media input",
            "content_license": "CC0-1.0", "width": 64, "height": 48, "frames_per_file": 1,
            "pixel_format": "yuv420p", "codec": "H.264 Annex B, each file contains SPS/PPS/IDR",
            "generator": "ffmpeg-decoder/tools/generate_matrix_fixtures.py",
            "encoder_wheel": "imageio_ffmpeg-0.6.0-py3-none-win_amd64.whl",
            "encoder_wheel_sha256": "02fa47c83703c37df6bfe4896aab339013f62bf02c5ebf2dce6da56af04ffc0a",
            "encoder_sha256": encoder_hash, "commands": commands, "files": files,
            "scope": "Native per-frame matrix rejection with absent container ColorInfo, not visual YCgCo support"}
(args.output_dir / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
print(json.dumps(files))
