"""Android process entry point. The desktop launcher is never imported."""
import ctypes
import json
import os
from pathlib import Path
import secrets
import sys
from threading import Thread
import zipfile

_bridge = None
_lib = None


def probe_version():
    version = _lib.avformat_version()
    return f"{version >> 16}.{version >> 8 & 255}.{version & 255}"


def probe(url):
    from connectors.media_probe import ProbeError, explain_failure

    if not url.startswith(_origin + "/stream/"):
        raise ProbeError("只能探测 MovieDB 本机媒体流。")
    output = ctypes.create_string_buffer(2048)
    timeout = int(os.environ.get("FFPROBE_TIMEOUT", "60"))
    result = _lib.movie_probe(url.encode(), timeout, output, len(output))
    if result < 0:
        message, code = explain_failure(output.value.decode("utf-8", "replace"), url)
        raise ProbeError(message, code=code, retryable=code == "busy")
    return json.loads(output.value)


def play(url, start_ms, callback, subtitles):
    if not url.startswith(_origin + "/stream/"):
        raise OSError("播放地址无效")
    _bridge.openMedia(url, int(start_ms), callback, json.dumps(subtitles))


def start(bridge, files, bundle, token, smoke, native=False):
    global _lib, _origin, _bridge
    _bridge = bridge
    _lib = ctypes.CDLL("libmovieprobe.so")
    _lib.movie_probe.argtypes = [ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_size_t]
    root = Path(files)
    with zipfile.ZipFile(bundle) as archive:
        archive.extractall(root / "backend")
    sys.path.insert(0, str(root / "backend"))
    os.environ["MOVIEDB_DATA_DIR"] = str(root / "library")
    (root / "library").mkdir(exist_ok=True)
    # The desktop boot path may start workers before the random port is known.
    os.environ.update(IMDB_EPISODES_UPDATE="manual", MOVIEDB_ANDROID="1",
                      MOVIEDB_AUTOSCAN_DISABLED="1", MOVIEDB_IMPORTS_DISABLED="1",
                      MOVIEDB_SYNC_DISABLED="1")
    if smoke:
        import verification
        verification.configure(root)

    from app import app, _setup_guard
    app.config["ANDROID_APP"] = True
    app.jinja_env.globals["native_navigation"] = native
    # Compose reads local artwork directly. Keep the authenticated portrait endpoint for clients.
    from android_posters import register_posters
    register_posters(app, root.parent / "cache" / "portraits")
    # Keep the selected theme across process restarts and application upgrades.
    theme_file = root / "theme"
    saved_theme = theme_file.read_text(encoding="utf-8").strip() if theme_file.is_file() else "system"
    app.jinja_env.globals["android_theme"] = saved_theme if saved_theme in ("system", "light", "dark") else "system"
    if not smoke:
        os.environ.pop("MOVIEDB_AUTOSCAN_DISABLED", None)
    os.environ.pop("MOVIEDB_IMPORTS_DISABLED", None)
    from flask import request, abort
    from werkzeug.serving import make_server, WSGIRequestHandler

    class QuietHandler(WSGIRequestHandler):
        def log_request(self, *args, **kwargs):
            pass  # Signed media paths must not appear in logcat.

    @app.before_request
    def authenticate():
        # Other Android apps can also reach loopback. Native readers use signed paths.
        if request.host_url.rstrip("/") != _origin:
            abort(403)
        if request.endpoint != "stream" and not secrets.compare_digest(
                request.cookies.get("moviedb", "").encode(), token.encode()):
            abort(403)

    @app.post("/android/theme")
    def save_theme():
        denied = _setup_guard()
        if denied is not None:
            return denied
        theme = request.form.get("theme")
        if theme not in ("system", "light", "dark"):
            abort(400)
        theme_file.write_text(theme, encoding="utf-8")
        app.jinja_env.globals["android_theme"] = theme
        return "", 204

    @app.post("/android/login/qr")
    def save_login_image():
        denied = _setup_guard()
        if denied is not None:
            return denied
        from services.drives import active_qr
        from connectors.login_image import encoded_image
        body = request.get_json(silent=True)
        try:
            login_id = body.get("login_id") if isinstance(body, dict) else None
            encoded = encoded_image(active_qr(login_id))
            active_qr(login_id)
            error = bridge.saveLoginImage(encoded)
        except ValueError as exc:
            return {"ok": False, "message": str(exc)}, 400
        if error:
            return {"ok": False, "message": error}, 400
        return {"ok": True, "message": "请在网盘 App 中从相册扫码，确认后返回。用完请删除相册中的登录码。"}

    server = make_server("127.0.0.1", 0, app, threaded=True, request_handler=QuietHandler)
    _origin = f"http://127.0.0.1:{server.server_port}"
    os.environ["MOVIEDB_PORT"] = str(server.server_port)
    Thread(target=server.serve_forever, daemon=True).start()
    print(f"MovieDB Python {sys.version.split()[0]} / libavformat {probe_version()}", flush=True)
    from services import background
    from models import import_store
    background.schedule = bridge.scheduleRecovery
    landing = verification.run(_origin, token) if smoke else "/"
    database = app.config["DATABASE"]
    if database.is_file() and import_store.pending(database):
        import_store.requeue_interrupted(database)
    return _origin + landing


_restored = False
_foreground = False
_deferred_scan = None


def resume(online, foreground, smoke):
    """Called serially, both at Activity launch and from Android's JobService."""
    global _restored, _foreground, _deferred_scan
    from models import import_store, recovery_store
    from services import background, paths, media_discovery
    database = paths.database_path()
    if not database.is_file():
        return False
    if not online:
        if background.pending(database):
            background.schedule()
            return True
        return False
    restored = {}
    if not _restored:
        restored = background.recover(database)
        _restored = True
        _deferred_scan = restored.get("scan")
    if _deferred_scan is not None and not import_store.pending(database):
        if "scan" in recovery_store.tasks(database) and media_discovery.scan_summary(database)["status"] not in ("running", "recognizing"):
            media_discovery.start_scan(database, refresh=_deferred_scan.get("refresh", False))
        _deferred_scan = None
    if foreground and not _foreground and not smoke:
        _foreground = True
        if "scan" not in restored and not background.pending(database):
            media_discovery.start_autoscan(database)
    return background.pending(database)
