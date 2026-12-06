#!/usr/bin/env python3
"""通过 TCL 多屏互动推送 APK，并核对电视实际安装的 APK 内容。

使用：tcast_push.py [电视 IP] [APK 路径]。TV_AUTO_CONFIRM=0 禁用自动确认。
脚本不卸载应用、不调整系统校验设置；安装和数据保留行为由电视系统决定。
"""
import hashlib
import http.server
import os
from pathlib import Path
import re
import socket
import struct
import subprocess
import sys
import threading
import time
import uuid
import xml.etree.ElementTree as ET

TCAST_PACKAGE = "com.tcl.MultiScreenInteraction_TV"
POSITIVE_ID = TCAST_PACKAGE + ":id/btn_positive"


def file_sha256(path):
    with Path(path).open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def apk_route(sha256):
    return f"/Novum-{sha256}.apk"


def agree_position(xml, label):
    """Only the expected app's enabled T-Cast consent button may be tapped."""
    try:
        nodes = list(ET.fromstring(xml).iter("node"))
    except ET.ParseError:
        return None
    owned = [n.attrib for n in nodes if n.get("package") == TCAST_PACKAGE]
    if not any(label in (n.get("text", "") + n.get("content-desc", "")) for n in owned):
        return None
    buttons = [n for n in owned if n.get("resource-id") == POSITIVE_ID
               and n.get("text") == "同意" and n.get("enabled") == "true"
               and n.get("clickable") == "true"]
    if len(buttons) != 1:
        return None
    bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", buttons[0].get("bounds", ""))
    if not bounds:
        return None
    left, top, right, bottom = map(int, bounds.groups())
    if right <= left or bottom <= top:
        return None
    return (left + right) // 2, (top + bottom) // 2


def fresh_ui_dump(adb, path):
    """A failed dump can leave an old file behind: clear and verify this request's file."""
    try:
        removed = adb(["shell", "rm", "-f", path])
        if removed.returncode:
            return None
        dump = adb(["shell", "uiautomator", "dump", path], timeout=25)
        if dump.returncode or f"dumped to: {path}" not in dump.stdout + dump.stderr:
            return None
        result = adb(["shell", "cat", path])
        return result.stdout if result.returncode == 0 else None
    finally:
        adb(["shell", "rm", "-f", path])


def install_event(message, package, request_id):
    """Ignore other installs and stale responses sharing the same socket."""
    fields = message.split(">>")
    if len(fields) < 6 or fields[0] != "223" or fields[2] != package or fields[-1] != request_id:
        return None
    if fields[1] == "INSTALL":
        return {"confirm_pending": "confirm", "denied": "denied"}.get(fields[4])
    if fields[1] == "PROGRESS":
        return {"1": "download", "2": "failed", "3": "installing", "4": "failed", "5": "reported_success"}.get(fields[4])
    return None


def verify_installed(adb, package, expected_sha):
    """A progress message alone cannot establish that this APK is installed."""
    result = adb(["shell", "pm", "path", package])
    if result.returncode:
        return False, "无法读取已安装包路径"
    paths = [line.removeprefix("package:").strip() for line in result.stdout.splitlines()
             if line.startswith("package:")]
    bases = [p for p in paths if p.endswith("/base.apk")]
    if len(bases) != 1 or not re.fullmatch(r"/[A-Za-z0-9_./=+~\-]+\.apk", bases[0]):
        return False, "未找到唯一的已安装 base.apk"
    result = adb(["shell", "sha256sum", bases[0]])
    if result.returncode:
        return False, "无法核对已安装 APK 的 SHA-256"
    actual = result.stdout.split(maxsplit=1)[0] if result.stdout.strip() else ""
    if actual.lower() != expected_sha:
        return False, "已安装 APK 与本次推送内容不一致"
    return True, "电视 base.apk 的 SHA-256 与本次 APK 一致"


def send(sock, message):
    data = message.encode("utf-8")
    sock.sendall(struct.pack(">i", len(data)) + data)


def main(argv=None):
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    args = list(sys.argv[1:] if argv is None else argv)
    tv = args[0] if args else "192.168.5.25"
    apk = Path(args[1]) if len(args) > 1 else Path(__file__).resolve().parents[2] / (
        f"app/build/outputs/apk/release/app-{os.environ.get('TV_ABI', 'arm64-v8a')}-release.apk")
    if not apk.is_file():
        print(f"[x] 找不到 APK: {apk}", flush=True)
        return 2
    serial = os.environ.get("TV_SERIAL", f"{tv}:5555")
    package = os.environ.get("TV_PKG", "com.novum.tv")
    label = os.environ.get("TV_LABEL", "Novum")
    adb_path = os.environ.get("ADB_PATH", "D:/Novum-sdk/platform-tools/adb.exe")
    port = int(os.environ.get("TV_SERVE_PORT", "8765"))
    expected_sha = file_sha256(apk)
    route = apk_route(expected_sha)
    stop = threading.Event()
    consent_thread = None
    reverse = False
    server = None
    sock = None

    def adb(command, timeout=30):
        return subprocess.run([adb_path, *([] if command[0] in ("connect", "devices") else ["-s", serial]),
                               *command], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)

    def confirm():
        path = f"/sdcard/novum-tcast-{uuid.uuid4().hex}.xml"
        for attempt in range(3):
            if stop.wait(2):
                return
            try:
                xml = fresh_ui_dump(adb, path)
                position = agree_position(xml, label) if xml else None
                if position and not stop.is_set():
                    # Check ownership immediately before tapping; another app may have opened meanwhile.
                    focused = adb(["shell", "dumpsys", "window", "windows"])
                    current = [line for line in focused.stdout.splitlines() if "mCurrentFocus=" in line]
                    if focused.returncode or not any(TCAST_PACKAGE + "/" in line for line in current):
                        continue
                    if stop.is_set():
                        return
                    result = adb(["shell", "input", "tap", *map(str, position)])
                    if result.returncode == 0:
                        print(f"[auto] 已确认本次 {label} 的 T-Cast 安装提示", flush=True)
                        return
            except (OSError, subprocess.TimeoutExpired) as error:
                print(f"[auto] 界面确认第 {attempt + 1} 次失败: {error}", flush=True)
        if not stop.is_set():
            print(f"[手动] 未识别到当前 {label} 的 T-Cast 确认框，请在电视核对后确认。", flush=True)

    def request_confirmation():
        nonlocal consent_thread
        if consent_thread is not None:
            return
        if os.environ.get("TV_AUTO_CONFIRM", "1") == "0":
            print(f"[手动] 自动确认已禁用，请在电视核对 {label} 的安装提示。", flush=True)
            consent_thread = False
        else:
            consent_thread = threading.Thread(target=confirm, daemon=True)
            consent_thread.start()

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path != route:
                self.send_error(404)
                return
            # A concurrent build must never replace the file being served under this content URL.
            if file_sha256(apk) != expected_sha:
                self.send_error(409, "APK changed during installation")
                return
            with apk.open("rb") as source:
                self.send_response(200)
                self.send_header("Content-Type", "application/vnd.android.package-archive")
                self.send_header("Content-Length", str(os.fstat(source.fileno()).st_size))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                try:
                    while chunk := source.read(1024 * 1024):
                        self.wfile.write(chunk)
                except (BrokenPipeError, ConnectionResetError):
                    pass

        def log_message(self, *unused):
            pass

    try:
        for _ in range(4):
            adb(["connect", serial])
            devices = adb(["devices"])
            if f"{serial}\tdevice" in devices.stdout:
                reverse = adb(["reverse", f"tcp:{port}", f"tcp:{port}"]).returncode == 0
                if reverse:
                    break
            time.sleep(1.5)
        host = "127.0.0.1"
        if not reverse:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as route_socket:
                route_socket.connect((tv, 6553))
                host = route_socket.getsockname()[0]
            print(f"[!] 使用局域网地址 {host}，需电视可访问 {port} 端口", flush=True)
        server = http.server.HTTPServer(("0.0.0.0", port), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        url = f"http://{host}:{port}{route}"
        request_id = hashlib.md5(url.encode()).hexdigest()
        size_mb = max(1, (apk.stat().st_size + 1024 * 1024 - 1) // (1024 * 1024))
        print(f"[*] APK {size_mb} MB; SHA-256 {expected_sha}", flush=True)
        sock = socket.create_connection((tv, 6553), timeout=5)
        sock.settimeout(1)
        send(sock, "159>>1>>0")
        time.sleep(0.5)
        send(sock, ">>".join(["223", "INSTALL", package, label, url, "2", "1", str(size_mb), "", "", "", request_id]))
        print(f"[*] 已下发 INSTALL 指令 -> {tv}:6553", flush=True)
        buffer = b""
        last_beat = time.monotonic()
        deadline = last_beat + int(os.environ.get("TV_INSTALL_TIMEOUT", "360"))
        while time.monotonic() < deadline:
            if time.monotonic() - last_beat > 4:
                send(sock, "150>>")
                last_beat = time.monotonic()
            try:
                chunk = sock.recv(4096)
            except socket.timeout:
                continue
            if not chunk:
                raise RuntimeError("电视断开连接，安装结果未确认")
            buffer += chunk
            while len(buffer) >= 4:
                length = struct.unpack(">i", buffer[:4])[0]
                if not 0 <= length <= 1024 * 1024:
                    raise RuntimeError("无效的 T-Cast 消息长度")
                if len(buffer) < 4 + length:
                    break
                message = buffer[4:4 + length].decode("utf-8", "replace")
                buffer = buffer[4 + length:]
                event = install_event(message, package, request_id)
                if event == "confirm":
                    request_confirmation()
                elif event == "denied":
                    raise RuntimeError("电视拒绝了本次安装")
                elif event == "failed":
                    raise RuntimeError(f"T-Cast 报告安装失败: {message}")
                elif event == "download":
                    print("[..] 电视正在下载 APK", flush=True)
                elif event == "installing":
                    print("[..] 电视正在安装", flush=True)
                    request_confirmation()
                elif event == "reported_success":
                    stop.set()
                    reason = "安装内容尚未确认"
                    for _ in range(5):
                        verified, reason = verify_installed(adb, package, expected_sha)
                        if verified:
                            print(f"[ok] 安装已核实：{reason}", flush=True)
                            return 0
                        time.sleep(1)
                    raise RuntimeError(reason)
        raise RuntimeError("超时未收到可核实的安装成功结果")
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(f"[x] {error}", flush=True)
        return 1
    finally:
        stop.set()
        if isinstance(consent_thread, threading.Thread):
            consent_thread.join(timeout=1)
        if sock:
            sock.close()
        if server:
            server.shutdown()
            server.server_close()
        if reverse:
            try:
                adb(["reverse", "--remove", f"tcp:{port}"])
            except (OSError, subprocess.TimeoutExpired):
                pass


if __name__ == "__main__":
    sys.exit(main())
