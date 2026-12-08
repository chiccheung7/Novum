"""Exercise session install requests without a TV or ADB."""
import argparse
import contextlib
import hashlib
import io
from pathlib import Path
import queue
import struct
import tempfile
import unittest
from unittest.mock import Mock, patch

import tcast_session as session


class SessionInstallTest(unittest.TestCase):
    def install_request(self, apk, output):
        commands = queue.Queue()
        commands.put({"action": "install"})
        commands.put({"action": "quit"})
        args = argparse.Namespace(tv="192.0.2.25", apk=apk, output=output, port=8765,
                                  host_ip="192.0.2.23", save_app_list=False)
        sock = Mock()
        with patch.object(session.argparse.ArgumentParser, "parse_args", return_value=args), \
                patch.object(session.queue, "Queue", return_value=commands), \
                patch.object(session.threading, "Thread"), \
                patch.object(session.socket, "socket"), \
                patch.object(session.socket, "create_connection", return_value=sock), \
                patch.object(session.http.server, "ThreadingHTTPServer") as server, \
                patch.object(session, "make_apk_handler", wraps=session.make_apk_handler) as handler, \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, session.main())
        server.return_value.shutdown.assert_called_once()
        server.return_value.server_close.assert_called_once()
        sock.close.assert_called_once()
        packet = sock.sendall.call_args_list[-1].args[0]
        self.assertEqual(len(packet) - 4, struct.unpack(">i", packet[:4])[0])
        fields = packet[4:].decode().split(">>")
        self.assertEqual(["223", "INSTALL", "com.novum.tv", "Novum"], fields[:4])
        self.assertEqual(hashlib.md5(fields[4].encode()).hexdigest(), fields[-1])
        return fields[4], handler.call_args.args

    def test_rebuilding_the_same_apk_path_uses_a_new_content_bound_download(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            apk = output / "app.apk"
            urls = []
            for content in (b"first build", b"second build"):
                apk.write_bytes(content)
                url, handler_args = self.install_request(apk, output)
                digest = hashlib.sha256(content).hexdigest()
                route = f"/Novum-{digest}.apk"
                self.assertEqual(f"http://192.0.2.23:8765{route}", url)
                self.assertEqual((apk.resolve(), route, digest), handler_args[:3])
                urls.append(url)
            self.assertNotEqual(*urls)

    def test_failed_tv_connection_closes_the_download_server(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            apk = output / "app.apk"
            apk.write_bytes(b"fixture build")
            args = argparse.Namespace(tv="192.0.2.25", apk=apk, output=output, port=8765,
                                      host_ip="192.0.2.23", save_app_list=False)
            with patch.object(session.argparse.ArgumentParser, "parse_args", return_value=args), \
                    patch.object(session.threading, "Thread"), \
                    patch.object(session, "discover_lan_host", side_effect=AssertionError("Explicit interface")), \
                    patch.object(session.socket, "create_connection", side_effect=TimeoutError), \
                    patch.object(session.http.server, "ThreadingHTTPServer") as server:
                with self.assertRaises(TimeoutError):
                    session.main()
            server.return_value.shutdown.assert_called_once()
            server.return_value.server_close.assert_called_once()


if __name__ == "__main__":
    unittest.main()
