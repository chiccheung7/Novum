#!/usr/bin/env python3
"""通过 TCL 多屏互动推送 APK，并核对电视实际安装的 APK 内容。

使用：tcast_push.py <电视 IP> [APK 路径]。默认通过局域网下载 APK。
TV_SERVE_HOST 可指定本机 IPv4 接口；TV_USE_ADB_REVERSE=1 才使用反向端口。
省略 APK 路径时使用 TV_ABI，或读取已连接电视的 ABI 来选择现有分包。
无法确定架构时须明确传入 APK 路径或 TV_ABI，不猜测 ARM64。
TV_AUTO_CONFIRM=0 禁用自动确认。最终 SHA 核对使用 ADB 只读命令。
脚本不卸载应用、不调整系统校验设置；安装和数据保留行为由电视系统决定。
"""
import hashlib
import http.server
import ipaddress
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
PRODUCTION_ABIS = ("armeabi-v7a", "arm64-v8a")


def file_sha256(path):
    with Path(path).open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def apk_route(sha256):
    return f"/Novum-{sha256}.apk"


def lan_ipv4(value):
    address = ipaddress.IPv4Address(value)
    if address.is_unspecified or address.is_loopback or address.is_multicast or address == ipaddress.IPv4Address("255.255.255.255"):
        raise ValueError("TV_SERVE_HOST 必须是电视可访问的本机 IPv4 接口地址")
    return str(address)


def discover_lan_host(tv):
    # Routing to the actual TV selects its interface without requiring Internet or ADB.
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as route_socket:
        route_socket.connect((tv, 6553))
        return route_socket.getsockname()[0]


def transfer_network(tv, env, discover_host=None):
    """Select transport without performing ADB calls or starting a server."""
    reverse = env.get("TV_USE_ADB_REVERSE", "0")
    if reverse not in ("0", "1"):
        raise ValueError("TV_USE_ADB_REVERSE 只能为 0 或 1")
    explicit = env.get("TV_SERVE_HOST")
    if reverse == "1" and explicit:
        raise ValueError("TV_SERVE_HOST 用于局域网模式，不能与 TV_USE_ADB_REVERSE=1 同时设置")
    discover_host = discover_host or discover_lan_host
    source = lan_ipv4(explicit if explicit else discover_host(tv))
    host = "127.0.0.1" if reverse == "1" else source
    return {"mode": "adb-reverse" if reverse == "1" else "lan",
            "use_adb_reverse": reverse == "1", "bind_host": host,
            "download_host": host, "control_source": source}


def make_apk_handler(apk, route, expected_sha, on_transfer):
    """Serve only this content URL and record actual transfer completion and bytes."""
    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path != route:
                self.send_error(404)
                return
            sent = 0
            digest = hashlib.sha256()
            expected_size = 0
            complete = False
            try:
                with apk.open("rb") as source:
                    if hashlib.file_digest(source, "sha256").hexdigest() != expected_sha:
                        self.send_error(409, "APK changed during installation")
                        return
                    source.seek(0)
                    expected_size = os.fstat(source.fileno()).st_size
                    self.send_response(200)
                    self.send_header("Content-Type", "application/vnd.android.package-archive")
                    self.send_header("Content-Length", str(expected_size))
                    self.send_header("Cache-Control", "no-store")
                    self.end_headers()
                    while chunk := source.read(1024 * 1024):
                        self.wfile.write(chunk)
                        digest.update(chunk)
                        sent += len(chunk)
                    complete = sent == expected_size and digest.hexdigest() == expected_sha
            except (OSError, BrokenPipeError, ConnectionResetError):
                pass
            finally:
                on_transfer(self.client_address[0], sent, expected_size, complete)

        def log_message(self, *unused):
            pass
    return Handler


def agree_position(xml, label):
    """Only the expected app's enabled T-Cast consent button may be tapped."""
    try:
        nodes = list(ET.fromstring(xml).iter("node"))
    except ET.ParseError:
        return None
    owned = [n.attrib for n in nodes if n.get("package") == TCAST_PACKAGE]
    prompt = " ".join(n.get("text", "") + " " + n.get("content-desc", "") for n in owned)
    generic_push = "正在发起应用推送" in prompt and "同意后将接收应用并进行安装" in prompt
    if label not in prompt and not generic_push:
        return None
    buttons = [n for n in owned if n.get("resource-id") == POSITIVE_ID
               and "".join(n.get("text", "").split()) == "同意" and n.get("enabled") == "true"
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


def tcast_has_focus(output):
    match = re.search(r"mCurrentFocus=Window\{[^}\r\n]*?\bu\d+\s+([^\s}]+)", output)
    return bool(match and match.group(1).split("/", 1)[0] == TCAST_PACKAGE)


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


def default_apk(repo, env, adb):
    """Choose an existing compatible split; explicit input never requires ADB."""
    release = repo / "app/build/outputs/apk/release"
    if "TV_ABI" in env:
        abi = env["TV_ABI"]
        if abi not in PRODUCTION_ABIS:
            raise ValueError("TV_ABI 仅支持 armeabi-v7a 或 arm64-v8a；也可显式传入 APK 路径")
        apk = release / f"app-{abi}-release.apk"
        if not apk.is_file():
            raise FileNotFoundError(f"找不到 TV_ABI={abi} 的分包：{apk}；请先构建或显式传入 APK 路径")
        return apk
    try:
        result = adb(["shell", "getprop", "ro.product.cpu.abilist"], timeout=8)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise ValueError("无法读取已连接电视的 ABI；请显式传入 APK 路径或设置 TV_ABI") from error
    if result.returncode:
        raise ValueError("无法读取已连接电视的 ABI；请显式传入 APK 路径或设置 TV_ABI")
    abis = [abi.strip() for abi in result.stdout.strip().split(",") if abi.strip()]
    supported = [abi for abi in abis if abi in PRODUCTION_ABIS]
    if not supported:
        raise ValueError("未识别到受支持的电视 ABI；请显式传入 APK 路径或设置 TV_ABI")
    # Respect the device's preferred ABI, falling back only to another ABI it
    # explicitly supports when that release split is the one already built.
    for abi in supported:
        apk = release / f"app-{abi}-release.apk"
        if apk.is_file():
            return apk
    raise FileNotFoundError(f"找不到与电视 ABI ({', '.join(supported)}) 匹配的 Release 分包；"
                            "请先构建、显式传入 APK 路径或设置 TV_ABI")


def send(sock, message):
    data = message.encode("utf-8")
    sock.sendall(struct.pack(">i", len(data)) + data)


def main(argv=None):
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    args = list(sys.argv[1:] if argv is None else argv)
    if not args or not args[0].strip():
        print("用法: tcast_push.py <电视 IP> [APK 路径]", file=sys.stderr)
        return 2
    tv = args[0]
    serial = os.environ.get("TV_SERIAL", f"{tv}:5555")
    package = os.environ.get("TV_PKG", "com.novum.tv")
    label = os.environ.get("TV_LABEL", "Novum")
    adb_path = os.environ.get("ADB_PATH", "adb")

    def adb(command, timeout=30):
        return subprocess.run([adb_path, *([] if command[0] in ("connect", "devices") else ["-s", serial]),
                               *command], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)

    try:
        apk = Path(args[1]) if len(args) > 1 else default_apk(Path(__file__).resolve().parents[2], os.environ, adb)
        if not apk.is_file():
            raise FileNotFoundError(f"找不到 APK: {apk}")
    except (OSError, ValueError) as error:
        print(f"[x] {error}", flush=True)
        return 2
    if len(args) <= 1:
        print(f"[*] 按电视 ABI/TV_ABI 选择 APK: {apk}", flush=True)
    port = int(os.environ.get("TV_SERVE_PORT", "8765"))
    expected_sha = file_sha256(apk)
    route = apk_route(expected_sha)
    stop = threading.Event()
    consent_thread = None
    reverse = False
    server = None
    sock = None
    network = None
    transfer_lock = threading.Lock()
    transfer_count = 0
    completed_transfers = 0
    transferred_bytes = 0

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
                    focused = adb(["shell", "dumpsys", "window"])
                    if focused.returncode or not tcast_has_focus(focused.stdout):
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

    def record_transfer(client, sent, expected_size, complete):
        nonlocal transfer_count, completed_transfers, transferred_bytes
        with transfer_lock:
            transfer_count += 1
            completed_transfers += int(complete)
            transferred_bytes += sent
        print(f"[HTTP] client={client} bytes={sent}/{expected_size} complete={str(complete).lower()}", flush=True)

    try:
        network = transfer_network(tv, os.environ)
        if network["use_adb_reverse"]:
            adb(["connect", serial])
            devices = adb(["devices"])
            if devices.returncode or f"{serial}\tdevice" not in devices.stdout:
                raise RuntimeError("已选择 ADB reverse，但电视 ADB 不可用；可取消 TV_USE_ADB_REVERSE 使用局域网")
            result = adb(["reverse", f"tcp:{port}", f"tcp:{port}"])
            if result.returncode:
                raise RuntimeError("已选择 ADB reverse，但反向端口建立失败")
            reverse = True
        print(f"[*] network={network['mode']}; HTTP bind={network['bind_host']}:{port}; "
              f"TCast source={network['control_source']}", flush=True)
        server = http.server.HTTPServer((network["bind_host"], port), make_apk_handler(apk, route, expected_sha, record_transfer))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        url = f"http://{network['download_host']}:{port}{route}"
        request_id = hashlib.md5(url.encode()).hexdigest()
        size_mb = max(1, (apk.stat().st_size + 1024 * 1024 - 1) // (1024 * 1024))
        print(f"[*] APK {size_mb} MB; SHA-256 {expected_sha}", flush=True)
        print(f"[*] download={url}", flush=True)
        sock = socket.create_connection((tv, 6553), timeout=5, source_address=(network["control_source"], 0))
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
                    raise RuntimeError("T-Cast 报告安装失败")
                elif event == "download":
                    print("[..] 电视正在下载 APK", flush=True)
                elif event == "installing":
                    print("[..] 电视正在安装", flush=True)
                    request_confirmation()
                elif event == "reported_success":
                    stop.set()
                    print("[*] T-Cast 已报告安装成功，正在只读核对已安装内容", flush=True)
                    reason = "安装内容尚未确认"
                    for _ in range(5):
                        try:
                            verified, reason = verify_installed(adb, package, expected_sha)
                        except (OSError, subprocess.TimeoutExpired) as error:
                            raise RuntimeError(f"T-Cast 已报告安装成功，但 ADB 内容核验不可用：{error}") from error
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
            with transfer_lock:
                print(f"[*] HTTP summary: requests={transfer_count}; completed={completed_transfers}; "
                      f"sent_bytes={transferred_bytes}; expected_apk_bytes={apk.stat().st_size}", flush=True)
        if reverse:
            try:
                adb(["reverse", "--remove", f"tcp:{port}"])
            except (OSError, subprocess.TimeoutExpired):
                pass


if __name__ == "__main__":
    sys.exit(main())
