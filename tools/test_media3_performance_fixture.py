"""Regression tests for the synthetic frame marker and loopback range server."""
import http.client
import importlib.util
from pathlib import Path
import tempfile
import threading
import unittest

SPEC = importlib.util.spec_from_file_location("media3_performance_fixture", Path(__file__).with_name("media3-performance-fixture.py"))
FIXTURE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(FIXTURE)


class FixtureTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="novum-media3-perf-test-")
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.payload = b"0123456789abcdef"
        (self.directory / FIXTURE.VIDEO).write_bytes(self.payload)
        (self.directory / FIXTURE.SUBTITLE).write_bytes(b"1\n00:00:00,000 --> 00:00:45,000\nFixture\n")
        (self.directory / "secret.txt").write_text("not served", encoding="utf-8")
        self.server = FIXTURE.make_server(self.directory, port=0)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.addCleanup(self.close_server)

    def close_server(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)

    def request(self, method="GET", path=None, headers=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        try:
            connection.request(method, path or "/" + FIXTURE.VIDEO, headers=headers or {})
            response = connection.getresponse()
            return response.status, dict(response.getheaders()), response.read()
        finally:
            connection.close()

    def test_full_get_and_head_bind_only_loopback(self):
        self.assertEqual("127.0.0.1", self.server.server_address[0])
        status, headers, body = self.request()
        self.assertEqual(200, status)
        self.assertEqual(self.payload, body)
        self.assertEqual(str(len(body)), headers["Content-Length"])
        self.assertEqual("bytes", headers["Accept-Ranges"])
        self.assertEqual("video/mp4", headers["Content-Type"])
        status, head_headers, body = self.request("HEAD")
        self.assertEqual(200, status)
        self.assertEqual(b"", body)
        self.assertEqual(headers["Content-Length"], head_headers["Content-Length"])

    def test_single_range_forms_and_head(self):
        for value, span, body in (("bytes=2-5", "2-5", b"2345"), ("bytes=12-", "12-15", b"cdef"),
                                  ("bytes=-3", "13-15", b"def"), ("bytes=13-999", "13-15", b"def"),
                                  ("bytes=-99", "0-15", self.payload)):
            for method in ("GET", "HEAD"):
                with self.subTest(value=value, method=method):
                    status, headers, actual = self.request(method, headers={"Range": value})
                    self.assertEqual(206, status)
                    self.assertEqual(f"bytes {span}/16", headers["Content-Range"])
                    self.assertEqual(str(len(body)), headers["Content-Length"])
                    self.assertEqual(body if method == "GET" else b"", actual)

    def test_invalid_or_multiple_ranges_have_416_with_entity_size(self):
        for value in ("bytes=16-", "bytes=9-2", "bytes=-0", "bytes=-", "bytes=0-1,3-4", "items=1-2",
                      "bytes=" + "9" * 100 + "-", "bytes=a-b"):
            with self.subTest(value=value):
                status, headers, body = self.request(headers={"Range": value})
                self.assertEqual(416, status)
                self.assertEqual("bytes */16", headers["Content-Range"])
                self.assertEqual(b"", body)

    def test_if_range_mismatch_returns_full_entity(self):
        status, headers, body = self.request(headers={"Range": "bytes=0-1", "If-Range": '"different-entity"'})
        self.assertEqual(200, status)
        self.assertEqual(self.payload, body)
        self.assertNotIn("Content-Range", headers)

    def test_duplicate_ranges_and_head_416(self):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        try:
            connection.putrequest("GET", "/" + FIXTURE.VIDEO)
            connection.putheader("Range", "bytes=0-1")
            connection.putheader("Range", "bytes=3-4")
            connection.endheaders()
            response = connection.getresponse()
            self.assertEqual(416, response.status)
            self.assertEqual(b"", response.read())
        finally:
            connection.close()
        status, headers, body = self.request("HEAD", headers={"Range": "bytes=16-"})
        self.assertEqual(416, status)
        self.assertEqual("bytes */16", headers["Content-Range"])
        self.assertEqual(b"", body)

    def test_subtitle_and_no_arbitrary_paths_or_listing(self):
        status, headers, body = self.request(path="/" + FIXTURE.SUBTITLE)
        self.assertEqual(200, status)
        self.assertTrue(headers["Content-Type"].startswith("application/x-subrip"))
        self.assertIn(b"Fixture", body)
        for path in ("/", "/secret.txt", "/../secret.txt", "/%2e%2e/secret.txt", "/subtitles.srt/extra",
                     "/subtitles.srt?name=secret.txt", "/subtitles%2esrt", "//elsewhere/subtitles.srt"):
            with self.subTest(path=path):
                self.assertEqual(404, self.request(path=path)[0])

    def test_marker_decoder_reads_lsb_first_and_rejects_invalid_samples(self):
        frames = (0, 1, 3, 100, 999, 1348)
        data = bytearray(128 * 72 * 3 * len(frames))
        for sample, frame in enumerate(frames):
            for bit in range(12):
                offset = (sample * 128 * 72 + 4 * 128 + int((bit + 0.5) * 128 / 12)) * 3
                if frame & (1 << bit):
                    data[offset:offset + 3] = b"\xff\xff\xff"
        self.assertTrue(all(row["passed"] for row in FIXTURE.decode_markers(bytes(data), frames)))
        with self.assertRaises(ValueError):
            FIXTURE.decode_markers(b"invalid", frames)
        with self.assertRaises(ValueError):
            FIXTURE.decode_markers(bytes(len(data)), frames)

    def test_encoder_contract_is_fixed(self):
        arguments = FIXTURE.encoding_arguments(Path(FIXTURE.VIDEO))
        self.assertEqual("45", arguments[arguments.index("-t") + 1])
        self.assertEqual("libx265", arguments[arguments.index("-c:v") + 1])
        self.assertEqual("aac", arguments[arguments.index("-c:a") + 1])
        self.assertIn("scale=3840:2160:flags=neighbor", FIXTURE.video_filter())
        self.assertIn("floor(n/2048)", FIXTURE.video_filter())
        self.assertEqual(1349, FIXTURE.FRAME_COUNT)


if __name__ == "__main__":
    unittest.main()
