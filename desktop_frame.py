"""系统窗口保留尺寸、边框和命令处理，标题栏内容与海报一起绘制。"""

import logging

logger = logging.getLogger("moviedb.window")

HTMINBUTTON, HTMAXBUTTON, HTCLOSE = 8, 9, 20


def caption_button(right, y):
    """与 style.css 的 .window-controls 一致，距客户区右上角的逻辑像素。"""
    if not (0 <= y < 56 and 0 < right <= 134):
        return 0
    return HTCLOSE if right <= 50 else HTMAXBUTTON if right <= 92 else HTMINBUTTON


def install_windows_frame(form):
    """在 WinForms UI 线程安装，返回值须保留到窗口销毁。"""
    import ctypes as c
    from ctypes import wintypes as w

    hwnd = form.Handle.ToInt64()
    view = form.browser.webview
    user = c.WinDLL("user32", use_last_error=True)
    controls = c.WinDLL("comctl32", use_last_error=True)
    callback = c.WINFUNCTYPE(c.c_ssize_t, w.HWND, w.UINT, w.WPARAM, w.LPARAM, c.c_size_t, c.c_size_t)
    default = controls.DefSubclassProc
    default.argtypes = (w.HWND, w.UINT, w.WPARAM, w.LPARAM)
    default.restype = c.c_ssize_t
    controls.SetWindowSubclass.argtypes = (w.HWND, callback, c.c_size_t, c.c_size_t)
    controls.RemoveWindowSubclass.argtypes = (w.HWND, callback, c.c_size_t)
    user.SetWindowPos.argtypes = (w.HWND, w.HWND, c.c_int, c.c_int, c.c_int, c.c_int, w.UINT)
    user.IsZoomed.argtypes = user.IsIconic.argtypes = user.GetDpiForWindow.argtypes = (w.HWND,)
    user.ScreenToClient.argtypes = (w.HWND, c.POINTER(w.POINT))
    user.GetClientRect.argtypes = (w.HWND, c.POINTER(w.RECT))
    user.FindWindowExW.argtypes = (w.HWND, w.HWND, w.LPCWSTR, w.LPCWSTR)
    user.FindWindowExW.restype = w.HWND
    user.SetCapture.argtypes = (w.HWND,)
    user.PostMessageW.argtypes = default.argtypes

    class Position(c.Structure):
        _fields_ = [("hwnd", w.HWND), ("after", w.HWND), ("x", c.c_int), ("y", c.c_int),
                    ("cx", c.c_int), ("cy", c.c_int), ("flags", w.UINT)]

    class TrackMouse(c.Structure):
        _fields_ = [("size", w.DWORD), ("flags", w.DWORD), ("hwnd", w.HWND), ("time", w.DWORD)]

    def button(lp, *, client=False):
        point = w.POINT(c.c_short(lp).value, c.c_short(lp >> 16).value)
        if not client:
            user.ScreenToClient(hwnd, c.byref(point))
        rect = w.RECT()
        user.GetClientRect(hwnd, c.byref(rect))
        scale = (user.GetDpiForWindow(hwnd) or 96) / 96
        return caption_button((rect.right - point.x) / scale, point.y / scale)

    restoring = False
    pressed = hovered = 0
    names = {HTMINBUTTON: "minimize", HTMAXBUTTON: "toggle", HTCLOSE: "close"}

    def hover(hit):
        nonlocal hovered
        if hit == hovered:
            return
        hovered = hit
        try:
            view.ExecuteScriptAsync(
                f"document.documentElement.dataset.captionHover='{names.get(hit, '')}'")
        except Exception as error:
            logger.debug("更新标题栏悬停状态失败：%s", error)

    @callback
    def frame(handle, msg, wp, lp, subclass, _):
        nonlocal restoring, pressed
        if msg == 0x0082:  # WM_NCDESTROY
            controls.RemoveWindowSubclass(handle, frame, subclass)
        elif handle != hwnd:
            # WebView2 根据 app-region 创建、拆分和重建拖动区。只接管其中的窗口按钮。
            if msg == 0x0210 and wp & 0xffff == 1:  # WM_PARENTNOTIFY / WM_CREATE
                controls.SetWindowSubclass(lp, frame, 1, 0)
            elif msg == 0x0084:  # WM_NCHITTEST，Windows 11 据此显示分屏菜单
                hit = default(handle, msg, wp, lp)
                return (button(lp) or hit) if hit == 2 else hit  # HTCAPTION
            elif msg == 0x00A0:  # WM_NCMOUSEMOVE
                if wp in names:
                    track = TrackMouse(c.sizeof(TrackMouse), 0x12, handle, 0)  # LEAVE | NONCLIENT
                    user.TrackMouseEvent(c.byref(track))
                    hover(wp)
                    return 0
                hover(0)
            elif msg == 0x02A2:  # WM_NCMOUSELEAVE
                hover(0)
            elif msg in (0x00A1, 0x00A3) and wp in names:  # WM_NCLBUTTONDOWN / DBLCLK
                pressed = wp
                user.SetCapture(hwnd)
                return 0
        elif msg == 0x0083 and wp:  # WM_NCCALCSIZE
            rect = w.RECT.from_address(lp)
            top = rect.top
            default(handle, msg, wp, lp)
            # 左右和底部保留系统边框，最大化时上边框在工作区外。
            dpi = user.GetDpiForWindow(handle)
            border = user.GetSystemMetricsForDpi(33, dpi) + user.GetSystemMetricsForDpi(92, dpi)
            rect.top = top + (border if user.IsZoomed(handle) else 1)
            return 0
        elif msg == 0x0084 and (hit := button(lp)):
            return hit
        elif msg == 0x0202 and pressed:  # WM_LBUTTONUP，拖出按钮松手时取消
            hit = pressed
            user.ReleaseCapture()
            if button(lp, client=True) == hit:
                command = {HTMINBUTTON: 0xF020, HTMAXBUTTON: 0xF120 if user.IsZoomed(hwnd) else 0xF030,
                           HTCLOSE: 0xF060}[hit]
                user.PostMessageW(hwnd, 0x0112, command, 0)  # WM_SYSCOMMAND
            return 0
        elif msg == 0x0215:  # WM_CAPTURECHANGED
            pressed = 0
            hover(0)
        elif msg == 0x0047 and not restoring and Position.from_address(lp).flags & 0x8000:
            # WM_WINDOWPOSCHANGED / SWP_STATECHANGED。还原时系统已经恢复外框尺寸，
            # WinForms 在同一消息内会用客户区再算一次，重复加上已隐藏的标题栏。
            if not user.IsZoomed(hwnd) and not user.IsIconic(hwnd):
                restoring = True
                try:
                    return default(handle, msg, wp, lp)
                finally:
                    restoring = False
        elif msg == 0x0046 and restoring:  # WM_WINDOWPOSCHANGING
            pos = Position.from_address(lp)
            if pos.flags & 2:  # SWP_NOMOVE
                pos.flags |= 1  # SWP_NOSIZE
        return default(handle, msg, wp, lp)

    def enable_drag(sender, args):
        if args.IsSuccess:
            sender.CoreWebView2.Settings.IsNonClientRegionSupportEnabled = True

    def attach(*_):
        host = user.FindWindowExW(view.Handle.ToInt64(), None, "Chrome_WidgetWin_0", None)
        if not host or not controls.SetWindowSubclass(host, frame, 1, 0):
            return
        child = None
        while child := user.FindWindowExW(host, child, "Chrome_WidgetWin_0", None):
            controls.SetWindowSubclass(child, frame, 1, 0)
        view.ExecuteScriptAsync("document.documentElement.dataset.nativeCaption='true'")

    if not controls.SetWindowSubclass(hwnd, frame, 1, 0):
        raise c.WinError(c.get_last_error())
    user.SetWindowPos(hwnd, None, 0, 0, 0, 0, 0x0037)  # SWP_FRAMECHANGED
    view.CoreWebView2InitializationCompleted += enable_drag
    view.NavigationCompleted += attach
    return frame


class MacFrame:
    """保留 NSWindow 的标题栏、红黄绿按钮、全屏与缩放行为。"""

    def __init__(self, native):
        import AppKit

        self.window = native
        self.mouse_down = None
        native.setStyleMask_(native.styleMask() | AppKit.NSWindowStyleMaskFullSizeContentView)
        native.setTitleVisibility_(AppKit.NSWindowTitleHidden)
        native.setTitlebarAppearsTransparent_(True)
        if hasattr(native, "setTitlebarSeparatorStyle_"):
            native.setTitlebarSeparatorStyle_(AppKit.NSTitlebarSeparatorStyleNone)

        # WKWebView 异步确认点在空白区时，currentEvent 可能已是 mouseDragged。
        def remember(event):
            self.mouse_down = event if event.window() == native else None
            return event

        self.monitor = AppKit.NSEvent.addLocalMonitorForEventsMatchingMask_handler_(
            AppKit.NSEventMaskLeftMouseDown, remember)

    def drag(self):
        import AppKit
        from Foundation import NSUserDefaults

        event, self.mouse_down = self.mouse_down, None
        if event is None or self.window.styleMask() & AppKit.NSWindowStyleMaskFullScreen:
            return
        if event.clickCount() == 2:
            action = NSUserDefaults.standardUserDefaults().stringForKey_("AppleActionOnDoubleClick")
            if action == "Minimize":
                self.window.performMiniaturize_(None)
            elif action == "Fill" and hasattr(self.window, "zoomToFit_"):
                self.window.zoomToFit_(None)
            elif action != "None":
                self.window.performZoom_(None)
        elif AppKit.NSEvent.pressedMouseButtons() & 1:
            self.window.performWindowDragWithEvent_(event)

    def close(self):
        import AppKit

        AppKit.NSEvent.removeMonitor_(self.monitor)
