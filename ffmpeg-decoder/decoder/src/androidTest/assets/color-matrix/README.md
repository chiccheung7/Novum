These CC0-1.0 fixtures contain one self-authored constant-green 64x48 YUV420P AVC
frame each. `h264-bt709.h264` carries BT.709 SDR metadata. `h264-ycgco.h264` has
identical encoded pixels but the SPS matrix coefficient alone is changed to
YCgCo (8), so it must be rejected rather than rendered using guessed coefficients.

Both files include their own SPS/PPS/IDR. The integration test first decodes the
supported file, then queues the unsupported file into the same decoder without a
format/size change or container ColorInfo, verifying the native per-frame boundary.
The source is generated test data, not an example of correctly authored YCgCo media.

Reproduce with `python ffmpeg-decoder/tools/generate_matrix_fixtures.py`. The tool
reuses the pinned encoder prepared by `generate_av1_fixtures.py`; it checks its
SHA256 before execution. Commands, hashes and scope are recorded in `manifest.json`.
