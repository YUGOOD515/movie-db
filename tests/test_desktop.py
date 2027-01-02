"""桌面版：界面打开方式、单实例唤起接口、窗口位置与状态的纯函数。"""

import argparse
import os
from unittest.mock import Mock, patch

import pytest

with patch.dict(os.environ, {"ALIST_AUTOSTART": "0", "MOVIEDB_AUTOSCAN_DISABLED": "1"}):
    import app as movie_app
import desktop
import desktop_frame
import desktop_window

DESKTOP = {"X-MovieDB-Desktop": "1"}


def _args(**values):
    defaults = {"self_test": False, "no_browser": False, "browser": False}
    return argparse.Namespace(**{**defaults, **values})


def test_ui_mode_defaults_to_window_and_respects_options():
    assert desktop.ui_mode(_args(), {}) == desktop.UI_WINDOW
    assert desktop.ui_mode(_args(), {"MOVIEDB_UI": " Browser "}) == desktop.UI_BROWSER
    assert desktop.ui_mode(_args(browser=True), {}) == desktop.UI_BROWSER
    assert desktop.ui_mode(_args(no_browser=True), {"MOVIEDB_UI": "browser"}) == desktop.UI_NONE
    assert desktop.ui_mode(_args(self_test=True, no_browser=True), {}) == desktop.UI_WINDOW


@pytest.fixture
def client():
    previous = {key: movie_app.app.config.get(key) for key in ("READ_ONLY", "SHOW_WINDOW_HANDLER")}
    movie_app.app.config.update(READ_ONLY=False)
    movie_app.app.config.pop("SHOW_WINDOW_HANDLER", None)
    yield movie_app.app.test_client()
    movie_app.app.config.update(previous)


def test_show_window_endpoint_requires_desktop_header(client):
    calls = []
    movie_app.app.config["SHOW_WINDOW_HANDLER"] = lambda: calls.append(1) or True
    assert client.post("/desktop/show").status_code == 404
    assert client.post("/desktop/show", headers={**DESKTOP, "Cf-Connecting-Ip": "1.2.3.4"}).status_code == 404
    assert client.get("/desktop/show", headers=DESKTOP).status_code == 405
    assert not calls
    response = client.post("/desktop/show", headers=DESKTOP)
    assert response.get_json() == {"shown": True} and calls == [1]


def test_show_window_endpoint_without_window(client):
    assert client.post("/desktop/show", headers=DESKTOP).get_json() == {"shown": False}
    movie_app.app.config["READ_ONLY"] = True
    assert client.post("/desktop/show", headers=DESKTOP).status_code in (404, 503)


def test_window_actions_and_state_bridge(monkeypatch):
    shell = desktop_window.DesktopWindow("http://127.0.0.1:5055")
    window = shell.window = Mock()
    api = desktop_window.Api(shell)
    monkeypatch.setattr(desktop_window.sys, "platform", "win32")
    shell._maximized = False
    assert api.window_action("toggle")
    window.maximize.assert_called_once()
    shell._maximized = True
    assert api.window_action("toggle")
    window.restore.assert_called_once()
    assert api.window_action("minimize")
    window.minimize.assert_called_once()
    assert not api.window_action("quit")
    assert api.window_action("close")
    window.destroy.assert_called_once()
    shell._emit_chrome(True, False)
    shell._emit_chrome(True, False)
    window.run_js.assert_called_once()
    monkeypatch.setattr(desktop_window.sys, "platform", "darwin")
    shell._emit_chrome(True, True)
    window.native.contentView().evaluateJavaScript_completionHandler_.assert_called_once()
    window.run_js.assert_called_once()


def test_caption_buttons_leave_the_frame_and_blank_area_alone():
    hit = desktop_frame.caption_button
    assert hit(0, 0) == hit(1, -1) == hit(1, 56) == hit(135, 20) == 0
    assert hit(1, 0) == hit(50, 55) == desktop_frame.HTCLOSE
    assert hit(50.5, 24) == hit(92, 24) == desktop_frame.HTMAXBUTTON
    assert hit(93, 24) == hit(134, 24) == desktop_frame.HTMINBUTTON


def test_mac_drag_uses_the_original_event_once_and_keeps_system_buttons():
    kit, foundation, native = Mock(), Mock(), Mock()
    kit.NSWindowStyleMaskFullSizeContentView = 4
    kit.NSWindowStyleMaskFullScreen = 8
    native.styleMask.return_value = 3
    with patch.dict("sys.modules", {"AppKit": kit, "Foundation": foundation}):
        frame = desktop_frame.MacFrame(native)
        native.setStyleMask_.assert_called_once_with(7)
        monitor = kit.NSEvent.addLocalMonitorForEventsMatchingMask_handler_
        remember = monitor.call_args.args[1]
        event = Mock()
        kit.NSEvent.pressedMouseButtons.return_value = 1
        event.clickCount.return_value = 1
        remember(event)
        frame.drag()
        native.performWindowDragWithEvent_.assert_not_called()
        event.window.return_value = native
        assert remember(event) is event
        frame.drag()
        frame.drag()
        native.performWindowDragWithEvent_.assert_called_once_with(event)
        event.clickCount.return_value = 2
        prefs = foundation.NSUserDefaults.standardUserDefaults()
        for action in ("Minimize", "Maximize", "None"):
            prefs.stringForKey_.return_value = action
            remember(event)
            frame.drag()
        native.performMiniaturize_.assert_called_once_with(None)
        native.performZoom_.assert_called_once_with(None)
        frame.close()
        kit.NSEvent.removeMonitor_.assert_called_once_with(monitor.return_value)


def test_initial_geometry_uses_saved_size_or_default():
    default = {"width": 1440, "height": 900, "x": None, "y": None}
    assert desktop_window.initial_geometry({}) == default
    for width, height in [(479, 400), (480, 399)]:
        assert desktop_window.initial_geometry({"width": width, "height": height}, "win32") == default
    for width, height in [(480, 400), (768, 720), (960, 600)]:
        saved = {"width": width, "height": height, "x": 1, "y": 2}
        assert desktop_window.initial_geometry(saved, "win32") == saved
    assert desktop_window.initial_geometry({"width": True, "height": 900}) == default
    saved = {"width": 1200.0, "height": 800, "x": -20, "y": 40}
    assert desktop_window.initial_geometry(saved, "win32") == {"width": 1200, "height": 800, "x": -20, "y": 40}
    # macOS 的位置交给 AppKit 的窗口自动保存
    assert desktop_window.initial_geometry(saved, "darwin") == default


def test_same_origin_path_keeps_only_in_app_pages():
    origin = "http://127.0.0.1:5000"
    assert desktop_window.same_origin_path(origin + "/manager?q=a", origin) == "/manager?q=a"
    assert desktop_window.same_origin_path(origin + "/settings#port", origin) == "/settings"
    assert desktop_window.same_origin_path("https://www.themoviedb.org/movie/1", origin) is None
    assert desktop_window.same_origin_path("about:blank", origin) is None
    assert desktop_window.same_origin_path(None, origin) is None


def test_choose_port_falls_back_only_for_default_port():
    states = {5000: False, 5050: False, 5051: None}  # False：被其他程序占用；None：没有程序在监听
    probe = lambda url: states.get(int(url.rsplit(":", 1)[1]))  # noqa: E731
    free = lambda port: states.get(port, None) is None  # noqa: E731
    assert desktop.choose_port(5000, False, probe, free) == (5051, "free")
    assert desktop.choose_port(5000, True, probe, free) == (5000, "busy")
    states[5050] = True  # 之前换到 5050 的 MovieDB 仍在运行
    assert desktop.choose_port(5000, False, probe, free) == (5050, "running")
    assert desktop.choose_port(5000, False, lambda url: None, lambda port: True) == (5000, "free")
    assert desktop.choose_port(5000, False, lambda url: False, lambda port: False) == (5000, "busy")


def test_port_busy_message_mentions_airplay_on_mac(monkeypatch):
    monkeypatch.setattr(desktop.sys, "platform", "darwin")
    assert "隔空播放接收器" in desktop._port_busy_message(5000)
    assert "隔空播放接收器" not in desktop._port_busy_message(5123)
    monkeypatch.setattr(desktop.sys, "platform", "win32")
    assert "隔空播放接收器" not in desktop._port_busy_message(5000)


def test_fit_to_screens_moves_lost_or_oversized_windows():
    main, side = (0, 0, 1920, 1080), (1920, 0, 2560, 1440)
    assert desktop_window.fit_to_screens((100, 100, 1440, 900), [main, side]) is None
    assert desktop_window.fit_to_screens((2000, 100, 1440, 900), [main, side]) is None
    # 外接显示器拔掉后，窗口回到主屏幕中间
    assert desktop_window.fit_to_screens((2000, 100, 1440, 900), [main]) == (240, 90, 1440, 900)
    # 比屏幕还大时缩小到屏幕的九成
    assert desktop_window.fit_to_screens((0, 0, 2400, 1300), [main]) == (96, 54, 1728, 972)
    assert desktop_window.fit_to_screens((0, 0, 100, 100), []) is None


def test_window_state_round_trip(tmp_path):
    path = tmp_path / "window.json"
    assert desktop_window.load_state(path) == {}
    desktop_window.save_state({"width": 1200, "theme": "light"}, path)
    assert desktop_window.load_state(path) == {"width": 1200, "theme": "light"}
    path.write_text("[1, 2]", encoding="utf-8")
    assert desktop_window.load_state(path) == {}


def test_open_external_url_prefers_os_handler_and_validates_scheme(monkeypatch):
    assert desktop_window.open_external_url("javascript:alert(1)") is False
    assert desktop_window.open_external_url("file:///C:/Windows/win.ini") is False
    assert desktop_window.open_external_url(123) is False  # type: ignore[arg-type]

    called = []
    monkeypatch.setattr(desktop_window.os, "name", "nt")
    monkeypatch.setattr(desktop_window.os, "startfile", lambda url: called.append(("startfile", url)), raising=False)
    monkeypatch.setattr(desktop_window.webbrowser, "open", lambda url: called.append(("webbrowser", url)) or True)
    assert desktop_window.open_external_url("https://example.com/?a=1&b=2") is True
    assert called == [("startfile", "https://example.com/?a=1&b=2")]

    called.clear()
    monkeypatch.setattr(desktop_window.os, "name", "posix")
    monkeypatch.setattr(desktop_window.sys, "platform", "darwin")
    monkeypatch.setattr(desktop_window.subprocess, "Popen", lambda args: called.append(("popen", args)))
    assert desktop_window.open_external_url("https://example.com/mac") is True
    assert called == [("popen", ["open", "https://example.com/mac"])]

    # 系统命令失败时回退 webbrowser.open
    called.clear()
    monkeypatch.setattr(desktop_window.subprocess, "Popen", lambda args: (_ for _ in ()).throw(OSError("no open")))
    assert desktop_window.open_external_url("https://example.com/fallback") is True
    assert called == [("webbrowser", "https://example.com/fallback")]

