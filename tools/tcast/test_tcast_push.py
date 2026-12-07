"""Pure regressions for install result identity and safe consent, without TV access."""
import importlib.util
import contextlib
import io
import os
import struct
import tempfile
import threading
import urllib.request
import urllib.error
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

    def test_tcl_generic_push_prompt_with_spaced_button(self):
        xml = consent(label="正在发起应用推送，同意后将接收应用并进行安装", button="同 意")
        self.assertEqual((60, 50), tcast.agree_position(xml, "Novum Player Test"))

    def test_tcast_focus_accepts_overlay_and_activity(self):
        for component in (tcast.TCAST_PACKAGE, tcast.TCAST_PACKAGE + "/.MainActivity"):
            self.assertTrue(tcast.tcast_has_focus("  mCurrentFocus=Window{abc u0 " + component + "}"))

    def test_other_focus_and_focused_app_only_are_rejected(self):
        for output in ("mCurrentFocus=Window{abc u0 " + tcast.TCAST_PACKAGE + ".other}",
                       "mCurrentFocus=Window{abc u0 other.app/.MainActivity}",
                       "mFocusedApp=ActivityRecord{abc u0 " + tcast.TCAST_PACKAGE + "}",
                       "mCurrentFocus=null", ""):
            self.assertFalse(tcast.tcast_has_focus(output))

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
    def test_missing_device_address_exits_before_using_adb(self):
        output = io.StringIO()
        with patch.object(tcast.subprocess, "run", side_effect=AssertionError("ADB must not run")), \
                contextlib.redirect_stderr(output):
            self.assertEqual(2, tcast.main([]))
        self.assertIn("<电视 IP>", output.getvalue())

    def run_install(self, stage, match_hash, network_env=None, adb_missing=False, device_abis=None):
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
            root = Path(directory)
            apk = root / ("test.apk" if device_abis is None else
                          "app/build/outputs/apk/release/app-armeabi-v7a-release.apk")
            apk.parent.mkdir(parents=True, exist_ok=True)
            apk.write_bytes(b"test apk identity")
            if device_abis is not None:
                (apk.parent / "app-arm64-v8a-release.apk").write_bytes(b"wrong architecture")
            digest = tcast.file_sha256(apk)
            commands = []

            def adb(command, **kwargs):
                commands.append(command)
                if adb_missing:
                    raise FileNotFoundError("ADB unavailable")
                if "devices" in command:
                    return result("test:5555\tdevice\n")
                if "getprop" in command:
                    return result(device_abis or "")
                if "path" in command:
                    return result("package:/data/app/test/base.apk\n")
                if "sha256sum" in command:
                    return result((digest if match_hash else "0" * 64) + "  /data/app/test/base.apk\n")
                return result()

            output = io.StringIO()
            env = {"TV_SERIAL": "test:5555", "TV_PKG": "com.novum.tv", "TV_AUTO_CONFIRM": "0"}
            env.update(network_env or {})
            with patch.dict(os.environ, env, clear=True), \
                    patch.object(tcast, "__file__", str(root / "tools/tcast/tcast_push.py")), \
                    patch.object(tcast.subprocess, "run", side_effect=adb), \
                    patch.object(tcast, "discover_lan_host", return_value="192.0.2.23"), \
                    patch.object(tcast.socket, "create_connection", return_value=FakeSocket()) as control, \
                    patch.object(tcast.http.server, "HTTPServer") as server, \
                    patch.object(tcast.time, "sleep"), contextlib.redirect_stdout(output):
                code = tcast.main(["test", str(apk)] if device_abis is None else ["test"])
            return code, output.getvalue(), commands, server.call_args, control.call_args

    def test_terminal_failure_returns_nonzero_and_never_announces_success(self):
        code, output, commands, _, _ = self.run_install("4", False)
        self.assertEqual(1, code)
        self.assertIn("安装失败", output)
        self.assertNotIn("[ok]", output)
        self.assertFalse(any("sha256sum" in command for command in commands))

    def test_reported_success_with_old_apk_returns_nonzero(self):
        code, output, commands, _, _ = self.run_install("5", False)
        self.assertEqual(1, code)
        self.assertIn("不一致", output)
        self.assertNotIn("[ok]", output)

    def test_reported_success_requires_actual_matching_installed_apk(self):
        code, output, commands, _, _ = self.run_install("5", True)
        self.assertEqual(0, code)
        self.assertIn("[ok]", output)
        self.assertTrue(any("sha256sum" in command for command in commands))

    def test_default_lan_binds_selected_interface_and_never_requests_reverse(self):
        code, output, commands, server, control = self.run_install("5", True)
        self.assertEqual(0, code)
        self.assertEqual(("192.0.2.23", 8765), server.args[0])
        self.assertEqual(("192.0.2.23", 0), control.kwargs["source_address"])
        self.assertIn("network=lan", output)
        self.assertIn("download=http://192.0.2.23:8765/Novum-", output)
        self.assertIn("HTTP summary:", output)
        self.assertFalse(any("reverse" in command or "connect" in command or "devices" in command for command in commands))

    def test_explicit_reverse_binds_loopback_and_sets_and_removes_only_requested_port(self):
        code, output, commands, server, control = self.run_install("5", True, {"TV_USE_ADB_REVERSE": "1", "TV_SERVE_PORT": "8766"})
        self.assertEqual(0, code)
        self.assertEqual(("127.0.0.1", 8766), server.args[0])
        self.assertIn("network=adb-reverse", output)
        self.assertIn("download=http://127.0.0.1:8766/Novum-", output)
        self.assertTrue(any(command[-3:] == ["reverse", "tcp:8766", "tcp:8766"] for command in commands))
        self.assertTrue(any(command[-3:] == ["reverse", "--remove", "tcp:8766"] for command in commands))

    def test_explicit_lan_host_used_by_server_control_and_download_url(self):
        code, output, commands, server, control = self.run_install("5", True, {"TV_SERVE_HOST": "192.0.2.99"})
        self.assertEqual(0, code)
        self.assertEqual(("192.0.2.99", 8765), server.args[0])
        self.assertEqual(("192.0.2.99", 0), control.kwargs["source_address"])
        self.assertIn("download=http://192.0.2.99:8765/Novum-", output)

    def test_unavailable_adb_does_not_prevent_lan_install_but_result_remains_unverified(self):
        code, output, commands, server, control = self.run_install("5", False, adb_missing=True)
        self.assertEqual(1, code)
        self.assertIsNotNone(control)
        self.assertIn("T-Cast 已报告安装成功，但 ADB 内容核验不可用", output)
        self.assertNotIn("[ok]", output)
        self.assertTrue(any("path" in command for command in commands))
        self.assertFalse(any("reverse" in command for command in commands))


    def test_default_32_bit_device_uses_v7_apk_even_when_arm64_apk_exists(self):
        code, output, commands, _, _ = self.run_install("5", True, device_abis="armeabi-v7a,armeabi\n")
        self.assertEqual(0, code)
        self.assertIn("app-armeabi-v7a-release.apk", output)
        self.assertIn("[ok]", output)
        self.assertTrue(any(command[-3:] == ["shell", "getprop", "ro.product.cpu.abilist"] for command in commands))
        self.assertFalse(any("connect" in command or "reverse" in command for command in commands))


class DefaultApkTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.release = self.root / "app/build/outputs/apk/release"
        self.release.mkdir(parents=True)
        self.v7 = self.release / "app-armeabi-v7a-release.apk"
        self.v8 = self.release / "app-arm64-v8a-release.apk"
        self.v7.write_bytes(b"32-bit release")
        self.v8.write_bytes(b"64-bit release")

    def test_read_only_device_abi_selects_32_bit_build(self):
        adb = Mock(return_value=result("armeabi-v7a,armeabi\n"))
        self.assertEqual(self.v7, tcast.default_apk(self.root, {}, adb))
        adb.assert_called_once_with(["shell", "getprop", "ro.product.cpu.abilist"], timeout=8)

    def test_device_abi_preference_selects_64_bit_build(self):
        adb = Mock(return_value=result("arm64-v8a,armeabi-v7a,armeabi\n"))
        self.assertEqual(self.v8, tcast.default_apk(self.root, {}, adb))

    def test_missing_preferred_build_can_only_fall_back_to_supported_abi(self):
        self.v8.unlink()
        adb = Mock(return_value=result("arm64-v8a,armeabi-v7a\n"))
        self.assertEqual(self.v7, tcast.default_apk(self.root, {}, adb))
        adb = Mock(return_value=result("arm64-v8a\n"))
        with self.assertRaisesRegex(FileNotFoundError, "匹配的 Release 分包"):
            tcast.default_apk(self.root, {}, adb)

    def test_explicit_abi_does_not_require_or_query_adb(self):
        adb = Mock(side_effect=AssertionError("An explicit ABI must work without ADB"))
        for abi, apk in (("armeabi-v7a", self.v7), ("arm64-v8a", self.v8)):
            with self.subTest(abi=abi):
                self.assertEqual(apk, tcast.default_apk(self.root, {"TV_ABI": abi}, adb))
        adb.assert_not_called()

    def test_missing_explicit_build_never_substitutes_a_different_abi(self):
        self.v7.unlink()
        adb = Mock(side_effect=AssertionError("No query for an explicit ABI"))
        with self.assertRaisesRegex(FileNotFoundError, "TV_ABI=armeabi-v7a"):
            tcast.default_apk(self.root, {"TV_ABI": "armeabi-v7a"}, adb)
        adb.assert_not_called()

    def test_invalid_explicit_abi_is_rejected_before_adb_or_network(self):
        adb = Mock()
        for abi in ("", "unknown", "x86_64", "../../other"):
            with self.subTest(abi=abi), self.assertRaisesRegex(ValueError, "TV_ABI 仅支持"):
                tcast.default_apk(self.root, {"TV_ABI": abi}, adb)
        adb.assert_not_called()

    def test_unavailable_unauthorized_or_unknown_device_never_guesses_arm64(self):
        for response in (result(code=1, stderr="device offline"), result(""), result("x86_64,x86\n"), result("unknown\n")):
            with self.subTest(response=response.stdout), self.assertRaisesRegex(ValueError, "APK 路径或设置 TV_ABI"):
                tcast.default_apk(self.root, {}, Mock(return_value=response))
        for error in (FileNotFoundError("No ADB"), subprocess.TimeoutExpired("adb", 8)):
            with self.subTest(error=error), self.assertRaisesRegex(ValueError, "APK 路径或设置 TV_ABI"):
                tcast.default_apk(self.root, {}, Mock(side_effect=error))

    def test_unknown_device_main_exits_before_any_transfer_or_install(self):
        output = io.StringIO()
        with patch.dict(os.environ, {}, clear=True), \
                patch.object(tcast, "__file__", str(self.root / "tools/tcast/tcast_push.py")), \
                patch.object(tcast.subprocess, "run", return_value=result("")) as adb, \
                patch.object(tcast.socket, "create_connection") as control, \
                patch.object(tcast.http.server, "HTTPServer") as server, \
                contextlib.redirect_stdout(output):
            self.assertEqual(2, tcast.main(["test"]))
        self.assertIn("APK 路径或设置 TV_ABI", output.getvalue())
        self.assertEqual(1, adb.call_count)
        self.assertEqual(["shell", "getprop", "ro.product.cpu.abilist"], adb.call_args.args[0][-3:])
        server.assert_not_called()
        control.assert_not_called()


class NetworkChoiceTest(unittest.TestCase):
    def test_default_uses_tv_route_and_lan(self):
        route = Mock(return_value="192.0.2.23")
        network = tcast.transfer_network("192.0.2.25", {}, route)
        self.assertFalse(network["use_adb_reverse"])
        self.assertEqual("192.0.2.23", network["bind_host"])
        self.assertEqual(network["bind_host"], network["download_host"])
        route.assert_called_once_with("192.0.2.25")

    def test_explicit_host_does_not_probe_a_different_route(self):
        route = Mock(side_effect=AssertionError("Do not override explicit interface"))
        network = tcast.transfer_network("192.0.2.25", {"TV_SERVE_HOST": "192.0.2.23"}, route)
        self.assertEqual("192.0.2.23", network["control_source"])
        route.assert_not_called()

    def test_reverse_requires_opt_in(self):
        network = tcast.transfer_network("192.0.2.25", {"TV_USE_ADB_REVERSE": "1"}, lambda _: "192.0.2.23")
        self.assertTrue(network["use_adb_reverse"])
        self.assertEqual("127.0.0.1", network["bind_host"])
        self.assertEqual("127.0.0.1", network["download_host"])
        self.assertEqual("192.0.2.23", network["control_source"])

    def test_ambiguous_modes_invalid_flags_and_non_interface_hosts_are_rejected(self):
        for env in ({"TV_USE_ADB_REVERSE": "yes"}, {"TV_USE_ADB_REVERSE": "1", "TV_SERVE_HOST": "192.0.2.23"},
                    *({"TV_SERVE_HOST": h} for h in ("0.0.0.0", "127.0.0.1", "localhost", "::1", "224.0.0.1", "255.255.255.255"))):
            with self.subTest(env=env), self.assertRaises(ValueError):
                tcast.transfer_network("192.0.2.25", env, lambda _: "192.0.2.23")


class HttpTransferTest(unittest.TestCase):
    def test_completed_request_reports_exact_bytes_and_content(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "test.apk"
            content = b"APK transport fixture" * 100
            apk.write_bytes(content)
            sha = tcast.file_sha256(apk)
            complete = threading.Event()
            transfers = []

            def record(*args):
                transfers.append(args)
                complete.set()

            server = tcast.http.server.HTTPServer(("127.0.0.1", 0), tcast.make_apk_handler(apk, tcast.apk_route(sha), sha, record))
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                url = f"http://127.0.0.1:{server.server_port}{tcast.apk_route(sha)}"
                with urllib.request.urlopen(url, timeout=5) as response:
                    self.assertEqual(content, response.read())
                    self.assertEqual("no-store", response.headers["Cache-Control"])
                self.assertTrue(complete.wait(5))
                self.assertEqual(("127.0.0.1", len(content), len(content), True), transfers[-1])
                with self.assertRaises(urllib.error.HTTPError) as error:
                    urllib.request.urlopen(url + "?stale", timeout=5)
                self.assertEqual(404, error.exception.code)
                error.exception.close()
                apk.write_bytes(b"replaced by concurrent build")
                complete.clear()
                with self.assertRaises(urllib.error.HTTPError) as error:
                    urllib.request.urlopen(url, timeout=5)
                self.assertEqual(409, error.exception.code)
                error.exception.close()
                self.assertTrue(complete.wait(5))
                self.assertFalse(transfers[-1][-1])
            finally:
                server.shutdown()
                server.server_close()
                thread.join(5)


if __name__ == "__main__":
    unittest.main()
