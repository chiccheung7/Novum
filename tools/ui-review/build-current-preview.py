"""Build the current Compose screenshot gallery; never uses the old A/B assets."""
from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
APP = "app/build/reports/ui-preview/"
HOME = "feature/home/build/reports/ui-preview/"
DETAIL = "feature/detail/build/reports/ui-preview/"
PLAYER = "feature/player/build/reports/ui-preview/"

GROUPS = [
    ("home", "首页", [("home", "推荐影片", HOME + "home-feature.png"),
                              ("home-nav", "顶部导航", HOME + "home-navigation.png"),
                              ("home-indicator", "轮播焦点切换", HOME + "home-indicator.png"),
                              ("home-transition", "页面下移过渡", HOME + "home-scroll-transition.png"),
                              ("home-resume", "继续观看焦点", HOME + "home-resume-focused.png"),
                              ("home-return", "返回主视觉", HOME + "home-returned-to-feature.png")]),
    ("libraries", "媒体库", [("libraries", "媒体库列表", APP + "current-libraries.png")]),
    ("grid", "分类列表", [("grid", "分类作品", APP + "current-grid.png")]),
    ("favorites", "收藏", [("favorites", "收藏作品", APP + "current-favorites.png")]),
    ("calendar", "日历", [("calendar", "更新日历", APP + "current-calendar.png")]),
    ("watchparty", "同播", [("watchparty", "加入房间", APP + "current-watchparty-lobby.png"),
                                      ("watchparty-room", "已加入房间", APP + "current-watchparty-room.png"),
                                      ("watchparty-host", "房主管理", APP + "current-watchparty-host.png")]),
    ("search", "搜索", [("search", "空白搜索", APP + "search-empty.png"),
                                ("search-history", "搜索历史", APP + "search-history.png"),
                                ("search-voice", "语音入口可用", APP + "search-voice.png"),
                                ("search-results", "搜索结果", APP + "current-search-results.png"),
                                ("search-category", "搜索范围弹窗", APP + "current-search-category.png")]),
    ("detail", "作品详情", [("detail", "详情首屏", DETAIL + "detail-content-template.png"),
                                     ("detail-cast", "演职员", DETAIL + "detail-cast-template.png"),
                                     ("detail-return", "返回原演员卡", DETAIL + "detail-cast-restored.png"),
                                     ("detail-series", "剧集首屏", DETAIL + "detail-series-information-template.png"),
                                     ("detail-episodes", "选集信息与横卡", DETAIL + "detail-series-episodes-100.png"),
                                     ("detail-episodes-large", "150% 界面选集", DETAIL + "detail-series-episodes-150.png")]),
    ("person", "演职员作品", [("person", "作品列表", APP + "current-person.png")]),
    ("player", "播放器", [("player", "日常 OSD", PLAYER + "player-osd-960.png"),
                                  *[("player-" + key, label, PLAYER + "player-current-" + key + ".png")
                                    for key, label in [("episodes", "独立设置 · 选集"), ("versions", "独立设置 · 版本"),
                                                       ("overview", "独立设置 · 简介"), ("audio", "独立设置 · 音轨"),
                                                       ("subtitles", "独立设置 · 字幕"), ("danmaku", "独立设置 · 弹幕"),
                                                       ("information", "独立设置 · 播放信息"), ("playback", "独立设置 · 播放设置")]],
                                  ("player-exit", "退出提醒", PLAYER + "player-exit-with-title.png")]),
    ("settings", "设置", [("settings" if key == "account" else "settings-" + key, label, APP + "current-settings-" + key + ".png")
                                  for key, label in [("account", "账户信息"), ("appearance", "首页与外观"),
                                                     ("home-order", "首页栏目排序"),
                                                     ("playback", "播放设置"), ("subtitles", "字幕"),
                                                     ("danmaku", "弹幕"), ("network", "网络与测速"),
                                                     ("network-readings", "测速结果"),
                                                     ("about", "关于"), ("uhd-account", "UHD 账户")]]),
    ("team", "团队管理", [("team" if key == "overview" else "team-" + key, label, APP + "current-team-" + key + ".png")
                                    for key, label in [("overview", "团队概览"), ("actions", "团队操作"),
                                                       ("credentials", "独立连接"),
                                                       ("members-filters", "搜索与筛选"), ("members", "成员列表"),
                                                       ("member", "成员详情"), ("create", "新增成员"),
                                                       ("edit", "编辑成员"), ("password", "修改密码"),
                                                       ("traffic", "流量"), ("settings", "统一设置"),
                                                       ("covers", "封面")]]),
    ("login", "登录", [("login", "选择服务", APP + "login-providers.png"),
                               ("login-methods", "登录方式", APP + "login-methods.png"),
                               ("login-server", "服务器配置", APP + "login-server-setup.png"),
                               ("login-code", "输入登录码", APP + "login-code.png"),
                               ("login-password", "账号密码登录", APP + "login-password.png")]),
]

# These pairs show different scroll positions of the same screen. Keep scrolling
# in the gallery toolbar so read-only labels never become fake app controls.
SCROLL_PAIRS = [("home", "home-resume"), ("detail-series", "detail-episodes"),
                ("settings-network", "settings-network-readings"),
                ("team", "team-actions"), ("team-members-filters", "team-members")]

NAV = {"首页": "home", "媒体库": "libraries", "收藏": "favorites", "日历": "calendar",
       "同播": "watchparty", "搜索": "search", "设置": "settings"}
SECTIONS = {"账户信息": "settings", "首页与外观": "settings-appearance",
            "播放设置": "settings-playback", "字幕与弹幕": "settings-subtitles",
            "网络与测速": "settings-network", "关于": "settings-about", "团队管理": "team"}
# OSD tools link to the corresponding captured panels. Only the full drawer
# exposes tabs such as 播放, which must never match the play/pause action.
TRACK_TOOLS = {"字幕": "player-subtitles", "音轨": "player-audio", "弹幕": "player-danmaku", "版本": "player-versions"}
OSD_TOOLS = {**TRACK_TOOLS, "更多": "player-playback"}
DRAWER_TABS = {**TRACK_TOOLS, "选集": "player-episodes", "简介": "player-overview",
               "信息": "player-information", "画质": "player-information", "播放": "player-playback"}


def target_for(state: str, label: str, previous: str | None, navigation: bool = False) -> str | None:
    label = label.strip()
    primary = label.split(" · ", 1)[0]
    if navigation and label in NAV:
        return NAV[label]
    if primary in ("返回", "关闭", "取消"):
        return previous
    if state.startswith("settings") or state.startswith("team"):
        if primary in SECTIONS:
            return SECTIONS[primary]
        if state in ("team", "team-actions"):
            return {"成员列表": "team-members-filters", "新增成员": "team-create",
                    "团队统一设置": "team-settings", "集合封面": "team-covers",
                    "更新管理凭证": "team-credentials"}.get(primary)
        if state.startswith("team-members") and "preview" in label.lower():
            return "team-member"
        if state == "team-member":
            if "密码" in label: return "team-password"
            if "流量" in label: return "team-traffic"
            if "编辑" in label: return "team-edit"
    if state == "player":
        return OSD_TOOLS.get(primary)
    if state.startswith("player-"):
        if state == "player-exit" and primary == "退出": return "detail"
        if label in DRAWER_TABS: return DRAWER_TABS[label]
        if label in ("继续播放", "取消退出"): return "player"
        if label in ("退出播放", "确认退出"): return "detail"
    if state == "libraries": return "grid"
    if state.startswith("search"):
        if "范围" in label or "全部类型" in label: return "search-category"
        if "语音" in label: return "search-voice"
        if state == "search-category": return "search-results"
        if primary == "关键词" or primary in ("清空", "清除"): return None
        if state == "search-results": return "detail"
        if state in ("search-history", "search-voice") and label: return "search-results"
    if state in ("grid", "favorites", "person"):
        if any(word in label for word in ("排序", "年份", "评分", "片名", "筛选", "升序", "降序")): return None
        return "detail"
    if state.startswith("detail"):
        if "播放" in label: return "player"
        if any(role in label for role in (" · 饰 ", " · 导演", " · 编剧")):
            return "detail-cast" if state == "detail" else "person"
    if state == "home" or state.startswith("home-"):
        if "播放" in label: return "player"
        if primary == "查看全部": return "grid"
        if label.startswith("推荐第 "): return None
        if label not in ("加入收藏", "取消收藏"): return "detail"
    if state.startswith("watchparty"):
        if "进入同播播放" in label: return "player"
        if primary in ("退出同播房间", "结束所有人的同播"): return "watchparty"
    if state == "login":
        if label == "UHDNow": return "login-methods"
        if label in ("Emby", "Jellyfin"): return "login-server"
    if state == "login-methods":
        if "登录码" in label: return "login-server"
        if "密码" in label: return "login-password"
    if state in ("login-code", "login-password") and "更换服务器" in label: return "login-server"
    if state == "login-server" and ("继续" in label or "保存" in label): return "login-code"
    return None


def load_states() -> tuple[dict, list]:
    data = {"groups": []}
    sources = []
    for group_id, label, entries in GROUPS:
        group = {"id": group_id, "label": label, "states": []}
        for state_id, state_label, source in entries:
            file = ROOT / source
            if not file.is_file():
                raise FileNotFoundError(f"Generate the production preview first: {source}")
            with Image.open(file) as image:
                width, height = image.size
            metadata_file = file.with_suffix(".hotspots.json")
            metadata = json.loads(metadata_file.read_text(encoding="utf-8")) if metadata_file.exists() else {}
            state = {"id": state_id, "label": state_label, "image": source, "width": width,
                     "height": height, "hotspots": []}
            previous = {"person": "detail-return", "grid": "libraries", "player-exit": "player",
                        "search-category": "search-results", "team": "settings"}.get(state_id)
            if state_id.startswith("team-"):
                previous = ("team-members" if state_id in ("team-member", "team-create")
                            else "team-member" if state_id in ("team-edit", "team-password", "team-traffic")
                            else "team")
            for item in metadata.get("hotspots", []):
                if item.get("enabled") is False: continue
                x = float(item.get("x", item.get("left", 0)))
                y = float(item.get("y", item.get("top", 0)))
                w = float(item.get("width", item.get("right", x) - x))
                h = float(item.get("height", item.get("bottom", y) - y))
                root_page = group_id in ("home", "libraries", "favorites", "calendar", "watchparty", "search", "settings", "team")
                navigation = root_page and y < 0.1 * height and item.get("label") in NAV
                target = target_for(state_id, item.get("label", ""), previous, navigation)
                if not target or target == state_id: continue
                if w > 0 and h > 0:
                    state["hotspots"].append({"label": item.get("label", target), "x": round(x, 2),
                                             "y": round(y, 2), "width": round(w, 2),
                                             "height": round(h, 2), "target": target})
            group["states"].append(state)
            sources.append({"state": state_id, "source": source,
                            "sha256": hashlib.sha256(file.read_bytes()).hexdigest(),
                            "metadata": metadata_file.relative_to(ROOT).as_posix() if metadata else None,
                            "width": width, "height": height})
        data["groups"].append(group)
    states = {state["id"]: state for group in data["groups"] for state in group["states"]}
    for top, bottom in SCROLL_PAIRS:
        states[top]["alternate"] = bottom
        states[bottom]["alternate"] = top
    for state in states.values():
        assert all(spot["target"] in states for spot in state["hotspots"])
    return data, sources


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--inline", type=Path, default=ROOT / "docs/ui-preview-current/index.html")
    args = parser.parse_args()
    folder = ROOT / "docs/ui-preview-current"
    template = (folder / "gallery-template.html").read_text(encoding="utf-8")
    assert template.count("__NOVUM_DATA__") == 1
    data, sources = load_states()
    # Keep full-resolution captures and their checksums with the test reports.
    report = ROOT / "build/reports/ui-preview/sources.json"
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(json.dumps(sources, ensure_ascii=False, indent=2), encoding="utf-8")
    max_width, quality = 960, 88
    for group in data["groups"]:
        for state in group["states"]:
            with Image.open(ROOT / state["image"]) as image:
                image.thumbnail((max_width, max_width * state["height"] // state["width"]))
                buffer = io.BytesIO()
                image.convert("RGB").save(buffer, format="WEBP", quality=quality, method=6)
            state["image"] = "data:image/webp;base64," + base64.b64encode(buffer.getvalue()).decode("ascii")
    payload = json.dumps(data, ensure_ascii=False, separators=(",", ":")).replace("<", chr(92) + "u003c")
    fragment = template.replace("__NOVUM_DATA__", payload)
    args.inline.parent.mkdir(parents=True, exist_ok=True)
    args.inline.write_bytes(fragment.encode("utf-8"))
    print(json.dumps({"groups": len(data["groups"]), "states": len(sources), "bytes": len(fragment.encode("utf-8")),
                      "inline_width": max_width, "quality": quality, "output": str(args.inline)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
