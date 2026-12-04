# Self-authored AV1 regression media

All pixels, fixture-generation code and generated media here are authored for Novum and dedicated
under CC0-1.0. No downloaded third-party video, image, audio, logo or font is used. The downloaded
encoder is a separate build tool with its own licenses; it is not included in these assets or the app.

From the repository root on Windows, with Python 3.9 or newer:

```powershell
python ffmpeg-decoder/tools/generate_av1_fixtures.py
```

Optional `--cache-dir` and `--output-dir` arguments keep tool downloads, source YUV, decoded checks,
logs and alternative output separate. Defaults are `.gradle/av1-fixtures` for the cache and this
directory for the selected media and manifest. Android/Gradle and a network video source are not
needed for generation. The Python script uses only the standard library.

## Reviewed tool source

The script reads official [PyPI 0.6.0 metadata](https://pypi.org/pypi/imageio-ffmpeg/0.6.0/json), requires
the recorded hash to match the pinned value, downloads the Windows amd64 wheel and verifies its
SHA-256 before extracting or executing its FFmpeg binary.

- Wheel: `imageio_ffmpeg-0.6.0-py3-none-win_amd64.whl`, 31,246,824 bytes.
- Wheel SHA-256: `02fa47c83703c37df6bfe4896aab339013f62bf02c5ebf2dce6da56af04ffc0a`.
- Extracted binary: `ffmpeg-win-x86_64-v7.1.exe`, FFmpeg 7.1 essentials build.
- Binary SHA-256: `2ce797a0f88d7f067180338fb227f7b1928ea727bd9a4d7a1d022f7c52af71a3`.
- Actual `libaom-av1` encoder/decoder: `3.10.0-110-g3817481261`.

The wheel's version/configuration, encoder/decoder listings, encoder help, license files, official
metadata and executed command arrays remain in the cache. This wheel does **not** contain libdav1d:
host round-trip checks use its libaom decoder. The Android tests separately require the real JNI
probe for `libdav1d` and feed these libaom-encoded packets to dav1d.

## Contents and assertions

Every fixture is 64 x 48, eight frames at 24 fps, with a distinct animated four-quadrant YUV pattern.
The exact input formula, packet offsets/sizes, all hashes and bitstream color tags are recorded in
`manifest.json`.

| Asset | Bitstream | Purpose |
| --- | --- | --- |
| `av1-sdr8.ivf` | Main, YUV420P8, BT.709 limited SDR | Exact eight-bit YUV pixels; real EGL output |
| `av1-sdr10.ivf` | Main, YUV420P10LE, BT.709 limited SDR | Ten-bit decode, eight-bit YUV reduction and explicit RGBA CPU fallback |
| `av1-pq10.ivf` | YUV420P10LE, BT.2020/PQ | Native HDR refusal even when Java Format has no ColorInfo |
| `av1-hlg10.ivf` | YUV420P10LE, BT.2020/HLG | Native HDR refusal even when Java Format has no ColorInfo |
| `av1-professional12.ivf` | Professional, YUV420P12LE, BT.709 SDR | Native profile/depth refusal with codec/profile metadata omitted |
| `av1-high444.ivf` | High, YUV444P8, BT.709 SDR | Native chroma/profile refusal with codec/profile metadata omitted |
| `av1-ycgco10.ivf` | Main, YUV420P10LE, YCgCo matrix with BT.709 primaries/transfer | Native unsupported-matrix refusal with codec/profile/color metadata omitted |
| `av1-sdr8.webm` | Losslessly remuxed SDR8 packets | Actual Media3 extraction, reflection-selected renderer, SurfaceView seek/recreation and PixelCopy |

The eight media files total **28,491 bytes**. Lossless libaom encoding is requested explicitly with
`-crf 0 -b:v 0 -aom-params lossless=1`, one thread, one tile, no lookahead and no alternate-reference
frames. Every encoded fixture and WebM remux is produced twice and required to match byte-for-byte.
Decoding each IVF must reproduce **every raw source sample** exactly, including nonzero low bits
in ten- and twelve-bit inputs. `showinfo` must confirm color matrix, primaries and transfer in the
actual AV1 headers.

Input and output color descriptors are both specified to FFmpeg. Omitting the raw-input descriptors
would allow its filter graph to convert the pixels before encoding and would break the independent
known-pixel expectation.

IVF uses a 1/24 time base and timestamps 0 through 7. Tests assign the exact integer microsecond PTS:

```text
0, 41666, 83333, 125000, 166666, 208333, 250000, 291666
```

They drain EOS, flush and decode again; retain independent frames across flush/codec release;
assert EGL versus CPU output return codes; and verify all four color quadrants. Ten-bit output is
currently reduced to eight bits, so its YUV and RGBA assertions permit the documented rounding/dither
tolerance. This is SDR coverage and does not claim high-bit-depth display or HDR tone mapping.

The SurfaceView test reuses the existing test-only Activity and verifies real holder destruction and
creation, not a fake SurfaceHolder. The test's initial and replacement displays must contain all four
authored color quadrants and the ExoPlayer clock must advance after seek. Pixel correctness and API35
emulator lifecycle tests do not establish performance or driver compatibility on ARM televisions.
