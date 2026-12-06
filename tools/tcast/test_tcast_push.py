"""Pure regressions for install result identity and safe consent, without TV access."""
import importlib.util
import contextlib
import io
import os
import struct
import tempfile
from pathlib import Path
import subprocess
import unittest
from unittest.mock import Mock, patch

MODULE_PATH = Path(__file__).with_name("tcast_push.py")
spec = importlib.util.spec_from_file_location("tcast_push_under_test", MODULE_PATH)
tcast = importlib.util.module_from_spec(spec)
with patch.object(subprocess, "run", side_effect=AssertionError("Import must not execute ADB")):
    spec.loader.exec_module(tcast)


def result(stdout="", code=0, stderr=""):
    return subprocess.CompletedProcess([], code, stdout, stderr)


def consent(package=tcast.TCAST_PACKAGE, label="Install Novum?", button="同意", enabled="true", bounds="[10,20][110,80]"):
    return (f'<hierarchy><node package="{package}" text="{label}"/>'
            f'<node package="{package}" resource-id="{tcast.POSITIVE_ID}" text="{button}" '
            f'enabled="{enabled}" clickable="true" bounds="{bounds}"/></hierarchy>')


class ConsentTest(unittest.TestCase):
    def test_expected_live_owned_button(self):
        self.assertEqual((60, 50), tcast.agree_position(consent(), "Novum"))

    def test_generic_agree_in_another_app_is_never_tapped(self):
        self.assertIsNone(tcast.agree_position(consent(package="com.tcl.cyberui"), "Novum"))

    def test_other_apk_consent_is_not_accepted(self):
        self.assertIsNone(tcast.agree_position(consent(label="Install AnotherApp?"), "Novum"))

    def test_disabled_or_different_positive_button_is_not_accepted(self):
        for xml in (consent(enabled="false"), consent(button="卸载"), consent(bounds="[110,20][10,80]"), "<invalid"):
            with self.subTest(xml=xml):
                self.assertIsNone(tcast.agree_position(xml, "Novum"))

    def test_duplicate_consent_buttons_are_ambiguous(self):
        xml = consent().replace("</hierarchy>", consent().split("<hierarchy>")[1])
        self.assertIsNone(tcast.agree_position(xml, "Novum"))

    def test_failed_dump_cannot_read_a_stale_file(self):
        adb = Mock(side_effect=[result(), result("ERROR: could not dump", code=1), result()])
        self.assertIsNone(tcast.fresh_ui_dump(adb, "/sdcard/novum-tcast-request.xml"))
        self.assertFalse(any(call.args[0][1] == "cat" for call in adb.call_args_list))
        self.assertEqual(["shell", "rm", "-f", "/sdcard/novum-tcast-request.xml"], adb.call_args_list[-1].args[0])

    def test_zero_exit_without_dump_confirmation_cannot_read_stale_file(self):
        adb = Mock(side_effect=[result(), result(""), result()])
        self.assertIsNone(tcast.fresh_ui_dump(adb, "/sdcard/novum-tcast-request.xml"))
        self.assertEqual(3, adb.call_count)

    def test_dump_must_confirm_the_same_request_path(self):
        adb = Mock(side_effect=[result(), result("UI hierchary dumped to: /sdcard/old.xml"), result()])
        self.assertIsNone(tcast.fresh_ui_dump(adb, "/sdcard/novum-tcast-request.xml"))

    def test_successful_fresh_dump_reads_and_removes_own_file(self):
        path = "/sdcard/novum-tcast-request.xml"
        adb = Mock(side_effect=[result(), result(f"UI hierchary dumped to: {path}"), result(consent()), result()])
        self.assertEqual(consent(), tcast.fresh_ui_dump(adb, path))
        self.assertEqual(["shell", "cat", path], adb.call_args_list[2].args[0])


class InstallResultTest(unittest.TestCase):
    def test_stage_four_failure_is_terminal(self):
        self.assertEqual("failed", tcast.install_event("223>>PROGRESS>>com.novum.tv>>Novum>>4>>2>>request", "com.novum.tv", "request"))

    def test_other_request_and_package_and_partial_messages_are_ignored(self):
        for msg in ("223>>PROGRESS>>com.novum.tv>>Novum>>5>>0>>stale", "223>>PROGRESS>>other.pkg>>Novum>>5>>0>>request", "223", "150>>YES"):
            with self.subTest(msg=msg):
                self.assertIsNone(tcast.install_event(msg, "com.novum.tv", "request"))

    def test_success_is_only_a_report_until_apk_identity_checked(self):
        self.assertEqual("reported_success", tcast.install_event("223>>PROGRESS>>com.novum.tv>>Novum>>5>>0>>request", "com.novum.tv", "request"))

    def test_url_changes_when_apk_content_changes(self):
        self.assertNotEqual(tcast.apk_route("a" * 64), tcast.apk_route("b" * 64))

    def test_missing_package_is_not_success(self):
        adb = Mock(return_value=result())
        self.assertFalse(tcast.verify_installed(adb, "com.novum.tv", "a" * 64)[0])
        self.assertEqual(1, adb.call_count)

    def test_old_installed_apk_is_not_success(self):
        adb = Mock(side_effect=[result("package:/data/app/~~nonce/pkg=/base.apk\n"), result("b" * 64 + "  /data/app/~~nonce/pkg=/base.apk")])
        self.assertFalse(tcast.verify_installed(adb, "com.novum.tv", "a" * 64)[0])

    def test_apk_read_denied_is_not_success(self):
        adb = Mock(side_effect=[result("package:/data/app/pkg/base.apk\n"), result(code=1, stderr="Permission denied")])
        self.assertFalse(tcast.verify_installed(adb, "com.novum.tv", "a" * 64)[0])

    def test_ambiguous_base_apk_or_unsafe_path_is_rejected(self):
        for paths in ("package:/data/app/pkg/base.apk\npackage:/data/app/other/base.apk\n", "package:/data/app/$(anything)/base.apk\n"):
            adb = Mock(return_value=result(paths))
            self.assertFalse(tcast.verify_installed(adb, "com.novum.tv", "a" * 64)[0])
            self.assertEqual(1, adb.call_count)

    def test_installed_base_hash_matches_exactly_with_split_apks(self):
        adb = Mock(side_effect=[result("package:/data/app/pkg/base.apk\npackage:/data/app/pkg/split_config.apk\n"), result("a" * 64 + "  /data/app/pkg/base.apk\n")])
        self.assertTrue(tcast.verify_installed(adb, "com.novum.tv", "a" * 64)[0])
        self.assertEqual(["shell", "sha256sum", "/data/app/pkg/base.apk"], adb.call_args_list[1].args[0])


class MainResultTest(unittest.TestCase):
    def run_install(self, stage, match_hash):
        class FakeSocket:
            install = None

            def settimeout(self, timeout):
                pass

            def sendall(self, data):
                message = data[4:].decode()
                if message.startswith("223>>INSTALL"):
                    self.install = message

            def recv(self, size):
                request = self.install.split(">>")[-1]
                body = f"223>>PROGRESS>>com.novum.tv>>Novum>>{stage}>>2>>{request}".encode()
                return struct.pack(">i", len(body)) + body

            def close(self):
                pass

        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "test.apk"
            apk.write_bytes(b"test apk identity")
            digest = tcast.file_sha256(apk)
            commands = []

            def adb(command, **kwargs):
                commands.append(command)
                if "devices" in command:
                    return result("test:5555\tdevice\n")
                if "path" in command:
                    return result("package:/data/app/test/base.apk\n")
                if "sha256sum" in command:
                    return result((digest if match_hash else "0" * 64) + "  /data/app/test/base.apk\n")
                return result()

            output = io.StringIO()
            with patch.dict(os.environ, {"TV_SERIAL": "test:5555", "TV_PKG": "com.novum.tv", "TV_AUTO_CONFIRM": "0"}), \
                    patch.object(tcast.subprocess, "run", side_effect=adb), \
                    patch.object(tcast.socket, "create_connection", return_value=FakeSocket()), \
                    patch.object(tcast.http.server, "HTTPServer"), \
                    patch.object(tcast.time, "sleep"), contextlib.redirect_stdout(output):
                code = tcast.main(["test", str(apk)])
            return code, output.getvalue(), commands

    def test_terminal_failure_returns_nonzero_and_never_announces_success(self):
        code, output, commands = self.run_install("4", False)
        self.assertEqual(1, code)
        self.assertIn("安装失败", output)
        self.assertNotIn("[ok]", output)
        self.assertFalse(any("sha256sum" in command for command in commands))

    def test_reported_success_with_old_apk_returns_nonzero(self):
        code, output, commands = self.run_install("5", False)
        self.assertEqual(1, code)
        self.assertIn("不一致", output)
        self.assertNotIn("[ok]", output)

    def test_reported_success_requires_actual_matching_installed_apk(self):
        code, output, commands = self.run_install("5", True)
        self.assertEqual(0, code)
        self.assertIn("[ok]", output)
        self.assertTrue(any("sha256sum" in command for command in commands))


if __name__ == "__main__":
    unittest.main()
