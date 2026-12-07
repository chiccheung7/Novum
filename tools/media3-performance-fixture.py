#!/usr/bin/env python3
"""Build and serve a fixed, synthetic Media3 presentation benchmark.

Generate (no dependencies are downloaded):
  python tools/media3-performance-fixture.py --ffmpeg PATH --output DIR
Serve through adb reverse tcp:18771 tcp:18771:
  python tools/media3-performance-fixture.py --serve DIR --port 18771

Only the two named fixture resources are exposed, on IPv4 loopback. The low
texture source measures copying/upload/presentation costs, not complex HEVC,
HDR, high-bitrate networking, audible output, or final product acceptance.
"""
from __future__ import annotations

import argparse
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import os
from pathlib import Path
import re
import subprocess
import tempfile


VIDEO = "hevc-4k-2997-45s.mp4"
SUBTITLE = "subtitles.srt"
FPS_NUMERATOR, FPS_DENOMINATOR = 30_000, 1_001
DURATION_SECONDS = 45
FRAME_COUNT = math.ceil(DURATION_SECONDS * FPS_NUMERATOR / FPS_DENOMINATOR)
MARKER_FRAMES = (0, 1, 3, 100, 999, FRAME_COUNT - 1)
RESOURCES = {"/" + VIDEO: "video/mp4", "/" + SUBTITLE: "application/x-subrip; charset=utf-8"}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def video_filter() -> str:
    filters = ["scale=3840:2160:flags=neighbor", "drawbox=x=0:y=0:w=iw:h=ih/8:color=black:t=fill"]
    for bit in range(12):
        filters.append(
            f"drawbox=x=iw*{bit}/12:y=0:w=iw/12:h=ih/8:color=white:t=fill:"
            f"enable='mod(floor(n/{1 << bit}),2)'"
        )
    return ",".join(filters)


def encoding_arguments(output: Path) -> list[str]:
    return [
        "-y", "-hide_banner", "-nostdin",
        "-f", "lavfi", "-i", "testsrc2=size=480x270:rate=30000/1001",
        "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
        "-filter:v", video_filter(), "-t", str(DURATION_SECONDS),
        "-c:v", "libx265", "-preset", "ultrafast", "-crf", "27", "-pix_fmt", "yuv420p",
        "-x265-params", "pools=4:frame-threads=2:keyint=60:min-keyint=60:scenecut=0:log-level=warning",
        "-c:a", "aac", "-b:a", "96k", "-af", "volume=0.05", "-tag:v", "hvc1",
        "-movflags", "+faststart", str(output),
    ]


def decode_markers(data: bytes, expected: tuple[int, ...] = MARKER_FRAMES) -> list[dict]:
    width, height, channels = 128, 72, 3
    stride = width * height * channels
    if len(data) != len(expected) * stride:
        raise ValueError(f"Expected {len(expected)} marker samples; received {len(data)} bytes")
    results = []
    for sample, frame in enumerate(expected):
        decoded = 0
        for bit in range(12):
            x, y = math.floor((bit + 0.5) * width / 12), math.floor(height / 16)
            offset = sample * stride + (y * width + x) * channels
            if sum(data[offset:offset + channels]) > 128 * channels:
                decoded |= 1 << bit
        if decoded != frame:
            raise ValueError(f"Encoded marker {frame} decoded as {decoded}")
        results.append({"expectedFrame": frame, "decodedFrame": decoded, "passed": True})
    return results


def generate(ffmpeg: Path, output: Path) -> dict:
    ffmpeg, output = ffmpeg.resolve(strict=True), output.resolve()
    if not ffmpeg.is_file():
        raise ValueError("--ffmpeg must name a local executable")
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".media3-fixture-", dir=output) as temporary:
        stage = Path(temporary)
        arguments = encoding_arguments(stage / VIDEO)
        with (output / "encode.log").open("wb") as log:
            subprocess.run([str(ffmpeg), *arguments], check=True, stdout=log, stderr=subprocess.STDOUT)
        selection = "+".join(f"eq(n,{frame})" for frame in MARKER_FRAMES)
        with (output / "verify.log").open("wb") as log:
            sampled = subprocess.run([
                str(ffmpeg), "-hide_banner", "-nostdin", "-threads", "4", "-i", str(stage / VIDEO),
                "-vf", f"select='{selection}',scale=128:72:flags=neighbor", "-fps_mode", "passthrough",
                "-an", "-pix_fmt", "rgb24", "-f", "rawvideo", "pipe:1",
            ], check=True, stdout=subprocess.PIPE, stderr=log)
        validation = decode_markers(sampled.stdout)
        (stage / SUBTITLE).write_text(
            "1\n00:00:00,000 --> 00:00:45,000\n"
            "NOVUM synthetic performance fixture | \u4e2d\u6587\u6d4b\u8bd5\u5b57\u5e55\n", encoding="utf-8",
        )
        receipt = {
            "fixture": "4K low-texture 29.97 HEVC output-pipeline benchmark",
            "video": VIDEO, "bytes": (stage / VIDEO).stat().st_size, "sha256": sha256(stage / VIDEO),
            "width": 3840, "height": 2160,
            "fpsNumerator": FPS_NUMERATOR, "fpsDenominator": FPS_DENOMINATOR,
            "frames": FRAME_COUNT, "videoDurationSeconds": FRAME_COUNT * FPS_DENOMINATOR / FPS_NUMERATOR,
            "codec": "HEVC Main 8-bit yuv420p hvc1", "audio": "AAC-LC 48000 Hz mono, low-level 440 Hz sine",
            "subtitle": SUBTITLE, "subtitleSha256": sha256(stage / SUBTITLE),
            "marker": {"bits": 12, "bitOrder": "left-to-right LSB-to-MSB", "black": 0, "white": 1,
                       "bitCenterXNormalized": "(bit+0.5)/12", "centerYNormalized": "1/16",
                       "heightNormalized": "1/8", "expression": "floor(n/2^bit)%2", "firstFrame": 0,
                       "sampleThresholdRgbAverage": 128},
            "generation": {"encoder": str(ffmpeg), "encoderSha256": sha256(ffmpeg),
                           "scriptSha256": sha256(Path(__file__)),
                           "arguments": encoding_arguments(Path(VIDEO)),
                           "picture": "480x270 testsrc2 nearest-neighbor scaled to 3840x2160 plus frame marker",
                           "limitations": "Low texture only; does not certify complex HEVC, HDR, high bitrate, or networking"},
            "markerValidation": validation,
        }
        (stage / "fixture.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        for name in (VIDEO, SUBTITLE, "fixture.json"):
            os.replace(stage / name, output / name)
    return receipt


def byte_range(value: str, size: int) -> tuple[int, int]:
    """Parse one inclusive byte range; reject invalid/multiple/unsatisfiable ranges."""
    match = re.fullmatch(r"bytes=(\d*)-(\d*)", value.strip(), re.IGNORECASE)
    if match is None or not any(match.groups()) or size <= 0:
        raise ValueError("Invalid byte range")
    first, last = match.groups()
    # Bound integer parsing rather than accepting arbitrarily large request fields.
    if len(first) > 20 or len(last) > 20:
        raise ValueError("Invalid byte range")
    if not first:
        length = int(last)
        if length <= 0:
            raise ValueError("Invalid suffix range")
        return max(0, size - length), size - 1
    start = int(first)
    end = min(int(last), size - 1) if last else size - 1
    if start >= size or start > end:
        raise ValueError("Unsatisfiable byte range")
    return start, end


def make_server(directory: Path, port: int = 18771) -> ThreadingHTTPServer:
    root = directory.resolve(strict=True)
    if not root.is_dir():
        raise ValueError("--serve must name a fixture directory")

    class FixtureHandler(BaseHTTPRequestHandler):
        server_version = "NovumFixture/1"

        def do_HEAD(self):
            self.respond(head=True)

        def do_GET(self):
            self.respond(head=False)

        def respond(self, head: bool):
            # Match the raw target exactly: no decoding, query strings, or path normalization.
            if self.path not in RESOURCES:
                self.send_error(404, "Fixture resource not found")
                return
            try:
                path = (root / self.path[1:]).resolve(strict=True)
                if path.parent != root or not path.is_file():
                    raise FileNotFoundError
                source = path.open("rb")
            except (OSError, ValueError, RuntimeError):
                self.send_error(404, "Fixture resource not found")
                return
            with source:
                stat = os.fstat(source.fileno())
                size = stat.st_size
                modified = self.date_time_string(stat.st_mtime)
                ranges = self.headers.get_all("Range", [])
                # The fixtures are static. An unmatched If-Range asks for the full entity.
                if self.headers.get("If-Range") not in (None, modified):
                    ranges = []
                start, end, status = 0, size - 1, 200
                if ranges:
                    try:
                        if len(ranges) != 1:
                            raise ValueError("Only one range supported")
                        start, end = byte_range(ranges[0], size)
                        status = 206
                    except ValueError:
                        self.send_response(416)
                        self.send_header("Accept-Ranges", "bytes")
                        self.send_header("Content-Range", f"bytes */{size}")
                        self.send_header("Content-Length", "0")
                        self.end_headers()
                        return
                length = max(0, end - start + 1)
                self.send_response(status)
                self.send_header("Content-Type", RESOURCES[self.path])
                self.send_header("Content-Length", str(length))
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("Last-Modified", modified)
                self.send_header("X-Content-Type-Options", "nosniff")
                if status == 206:
                    self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
                self.end_headers()
                if head:
                    return
                source.seek(start)
                remaining = length
                try:
                    while remaining:
                        block = source.read(min(256 * 1024, remaining))
                        if not block:
                            break
                        self.wfile.write(block)
                        remaining -= len(block)
                except (BrokenPipeError, ConnectionResetError):
                    pass

        def log_message(self, format, *args):
            # Never log arbitrary request paths/headers; only the fixed access result.
            if len(args) >= 2 and args[1] in ("200", "206", "404", "416"):
                print(f"fixture HTTP {args[1]}", flush=True)

    return ThreadingHTTPServer(("127.0.0.1", port), FixtureHandler)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--ffmpeg", type=Path, help="Local FFmpeg executable with libx265 and AAC encoders")
    mode.add_argument("--serve", type=Path, metavar="DIR", help="Serve only the two fixed fixture resources")
    parser.add_argument("--output", type=Path, metavar="DIR", help="Generated fixture directory")
    parser.add_argument("--port", type=int, default=18771, help="IPv4 loopback server port (default: 18771)")
    args = parser.parse_args()
    if args.ffmpeg:
        if args.output is None:
            parser.error("--output is required with --ffmpeg")
        print(json.dumps(generate(args.ffmpeg, args.output), indent=2))
        return
    if args.output is not None:
        parser.error("--output is only valid with --ffmpeg")
    if not 1 <= args.port <= 65535:
        parser.error("--port must be between 1 and 65535")
    with make_server(args.serve, args.port) as server:
        print(f"Serving fixed synthetic fixtures at http://127.0.0.1:{server.server_port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
