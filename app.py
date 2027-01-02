import importlib
import hashlib
import json
import logging
import os
import secrets
import sqlite3
from pathlib import Path
from urllib.parse import urlparse, urlsplit

from flask import abort, Flask, flash, g, jsonify, redirect, render_template, request, Response, send_from_directory, url_for

from services import paths

if paths.DATA_DIR != paths.APP_DIR:
    # 数据目录不在程序目录时以那里的 .env 为准（flask run 只会读取当前目录的 .env）
    from dotenv import load_dotenv

    load_dotenv(paths.ENV_PATH, override=True)

from models.database import get_db, init_app as init_database
from models.library import (
    install_primary_artwork,
    save_library_playback_progress,
    set_library_primary_artworks,
    toggle_library_collection_item,
    upgrade_library,
)
from queries.catalog import get_catalog_options, query_catalog
from queries.collection import query_collection
from queries.home import query_home
from queries.recommendations import get_library_credit_index, get_library_media_index, get_library_tv_index
from queries.showcase import get_showcase_titles
from queries.manager import get_media_paths, get_rating_title_ids, query_manager
from queries.association import query_associated_files
from queries.title import (
    get_playable_file,
    get_title,
    get_series_episode_rows,
    query_title,
)
from services.playback import is_effectively_completed, series_resume_source
from services.image_tones import load_tones
from services.thumbnails import get_card_image_path
from services import tv_recommendations
from viewmodels.catalog import (
    build_catalog_viewmodel,
    build_decade_cards,
    build_genre_cards,
    parse_catalog_filters,
)
from viewmodels.collection import build_collection_viewmodel
from viewmodels.home import build_home_viewmodel
from viewmodels.manager import build_manager_viewmodel
from viewmodels.association import build_associated_viewmodel
from viewmodels.recommendations import (
    build_awards_page_viewmodel,
    build_charts_page_viewmodel,
    build_detail_honors,
)
from viewmodels.showcase import build_showcase_viewmodel
from viewmodels.title import build_title_viewmodel

# 外部接口与写入服务（requests、Pillow、GuessIt 等）在首次使用时才导入，
# 使只读快照与云端渲染只依赖 Flask。


class _LazyModule:
    def __init__(self, name: str):
        self._name = name

    def __getattr__(self, attribute: str):
        return getattr(importlib.import_module(self._name), attribute)


def _lazy(module: str, name: str):
    def call(*args, **kwargs):
        return getattr(importlib.import_module(module), name)(*args, **kwargs)

    call.__name__ = name
    return call


requests = _LazyModule("requests")
media_source = _LazyModule("services.media_source")
_drives = _LazyModule("services.drives")
player = _LazyModule("connectors.player")
tmdb = _LazyModule("connectors.tmdb")
_media_import = _LazyModule("services.media_import")
_title_deletion = _LazyModule("services.title_deletion")

import_media_batch_service = _lazy("services.media_import", "import_media_batch")
normalize_batch_import_items = _lazy("services.media_import", "normalize_batch_import_items")
get_rating_refresh_status = _lazy("services.rating_sync", "get_rating_refresh_status")
start_rating_refresh = _lazy("services.rating_sync", "start_rating_refresh")
search_titles = _lazy("services.title_search", "search_titles")
select_title = _lazy("services.title_search", "select_title")
start_scan = _lazy("services.media_discovery", "start_scan")
cancel_scan = _lazy("services.media_discovery", "cancel_scan")
scan_status = _lazy("services.media_discovery", "scan_status")
set_ignored = _lazy("services.media_discovery", "set_ignored")
find_record = _lazy("services.media_discovery", "find_record")
discovery_path = _lazy("services.media_discovery", "canonical_path")
browse_alist = _lazy("services.media_discovery", "browse")
_local_store = _LazyModule("models.local_store")
_recognition = _LazyModule("services.recognition")
_setup = _LazyModule("services.setup_wizard")
_settings = _LazyModule("services.settings")
_cloud_account = _LazyModule("services.cloud_account")
_telemetry = _LazyModule("services.telemetry")
missing_by_title = _lazy("services.media_health", "missing_by_title")
title_metadata = _lazy("services.media_association", "title_metadata")
preview_title_deletion = _lazy("services.title_deletion", "preview_title_deletion")
execute_title_deletion = _lazy("services.title_deletion", "execute_title_deletion")
build_search_viewmodel = _lazy("viewmodels.title_search", "build_search_viewmodel")
build_selection_viewmodel = _lazy("viewmodels.title_search", "build_selection_viewmodel")
build_deletion_viewmodel = _lazy("viewmodels.deletion", "build_deletion_viewmodel")


BASE_DIR = paths.APP_DIR
DATABASE_PATH = paths.database_path()
IMAGE_ROOT = paths.IMAGE_ROOT
MAX_BATCH_JSON_BYTES = 1024 * 1024
READ_ONLY = os.environ.get("MOVIEDB_READ_ONLY", "").strip() == "1"
READ_ONLY_MESSAGE = "本地 MovieDB 未连接，当前为只读快照。"
# 只读模式下仍可访问的 GET 端点；其余端点会调用外部接口或修改数据。
READ_ONLY_ENDPOINTS = {
    "static",
    "index",
    "api_showcase",
    "genre_shelf",
    "decade_shelf",
    "discover_page",
    "tv_charts_page",
    "tv_awards_page",
    "api_tv_charts",
    "api_tv_preview",
    "api_person_preview",
    "catalog",
    "favorites_library",
    "collection_detail",
    "title_detail",
    "episode_panel",
    "media",
    "media_sources",
}

app = Flask(__name__)
app.config.update(
    DATABASE=DATABASE_PATH,
    IMAGE_ROOT=IMAGE_ROOT,
    THUMBNAIL_ROOT=paths.THUMBNAIL_ROOT,
    # 海报与缩略图所在的 static 目录（用户数据）；源码运行时就是程序的 static/
    MEDIA_ROOT=paths.MEDIA_ROOT,
    SECRET_KEY=os.environ.get("FLASK_SECRET_KEY") or secrets.token_hex(32),
    READ_ONLY=READ_ONLY,
    # 只读快照的元数据：同步时间与已生成的缩略图清单。
    SNAPSHOT_AT=os.environ.get("MOVIEDB_SNAPSHOT_AT", ""),
    THUMBNAIL_INDEX=None,
    # 只读快照的影像色调表 {local_path: [color, blurhash]}；本地模式读取 static/thumbnails/tones.json。
    IMAGE_TONES=None,
)
init_database(app)
if not READ_ONLY:
    from services import cloud_sync

    _local_store.upgrade(DATABASE_PATH)
    media_source.migrate_alist()
    try:
        upgrade_library(DATABASE_PATH)
    except Exception as error:  # 升级失败不影响启动；新功能的列缺失时只是读不到值
        logging.getLogger(__name__).warning("媒体库升级失败：%s", error)
    cloud_sync.init_app(app)
    if not os.environ.get("MOVIEDB_TONES_DISABLED"):
        from services.image_tones import start_backfill

        start_backfill(DATABASE_PATH, app.config["MEDIA_ROOT"])
    if not os.environ.get("MOVIEDB_AUTOSCAN_DISABLED"):
        from services.media_discovery import start_autoscan

        start_autoscan(DATABASE_PATH)
    if not os.environ.get("MOVIEDB_IMPORTS_DISABLED") and Path(DATABASE_PATH).is_file():
        from services.import_jobs import start as resume_imports
        resume_imports(DATABASE_PATH)
    from services import drive_keepalive

    drive_keepalive.start()  # MOVIEDB_KEEPALIVE_DISABLED=1 时不启动
    _cloud_account.configure(DATABASE_PATH)
    import sys as _sys
    if not os.environ.get("PYTEST_CURRENT_TEST") and "pytest" not in _sys.modules and _cloud_account.cloud_enabled():
        import threading as _threading

        def _cloud_boot():
            _cloud_account.refresh(DATABASE_PATH)
            _telemetry.record("app_start")

        _threading.Thread(target=_cloud_boot, name="moviedb-cloud-boot", daemon=True).start()


def serve_static(filename: str):
    """/static/images 与 /static/thumbnails 来自数据目录，其余静态资源随程序发布。"""
    if not paths.is_media_path(filename):
        return app.send_static_file(filename)
    media_root = Path(app.config["MEDIA_ROOT"])
    try:
        return send_from_directory(media_root, filename, max_age=app.get_send_file_max_age(filename))
    except PermissionError:
        # 文件可能存在但当前用户不可读。缩略图失效时仍可使用原图。
        if filename.startswith("thumbnails/images/"):
            try:
                return send_from_directory(media_root, filename.removeprefix("thumbnails/"), max_age=0)
            except PermissionError:
                pass
        abort(404)


app.view_functions["static"] = serve_static


@app.route("/stream/<token>/<path:name>", methods=["GET", "HEAD"])
def stream(token, name):
    from services import media_stream
    return media_stream.response(token)


@app.context_processor
def inject_read_only():
    return {
        "read_only": app.config["READ_ONLY"],
        "snapshot_at": app.config["SNAPSHOT_AT"],
    }


LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1"}
SOURCE_MESSAGE = "请求来源不正确，请刷新页面后重试。"


def _host_allowed() -> bool:
    """本机地址，或登记在 MOVIEDB_ALLOWED_HOSTS 里的主机名（如 Tunnel 域名）。"""
    try:
        host = (urlsplit(f"//{request.host}").hostname or "").lower()
    except ValueError:
        return False
    if host in LOOPBACK_HOSTS or host.endswith(".localhost"):
        return True
    allowed = os.environ.get("MOVIEDB_ALLOWED_HOSTS", "").lower().split(",")
    return bool(host) and host in {item.strip() for item in allowed}


def _same_origin(*, required: bool = False) -> bool:
    """写请求必须来自本站页面；required=False 时放行不带来源的非浏览器客户端（桌面启动器、脚本）。"""
    if request.headers.get("Sec-Fetch-Site", "same-origin") not in ("same-origin", "none"):
        return False
    source = request.headers.get("Origin") or request.headers.get("Referer") or ""
    if not source:
        return not required
    try:
        # 只比较主机与端口：经 Tunnel 转发时页面是 https，本机收到的是 http。
        return urlsplit(source).netloc.lower() == request.host.lower()
    except ValueError:
        return False


def _source_denied(message: str = SOURCE_MESSAGE):
    return jsonify(ok=False, error=message, message=message), 403


@app.before_request
def guard_request_source():
    """拦截其他网站发起的写请求（CSRF）；登记了允许的主机名时，同时拒绝其余 Host（DNS 重绑定）。"""
    if app.config["READ_ONLY"]:
        return None
    if os.environ.get("MOVIEDB_ALLOWED_HOSTS", "").strip() and not _host_allowed():
        return _source_denied("请求的主机名不在允许范围内。")
    if request.method not in ("GET", "HEAD", "OPTIONS") and not _same_origin():
        return _source_denied()
    return None


@app.before_request
def remember_local_port():
    # /stream 地址要指向本进程实际监听的端口（见 media_source.remember_local_port）
    if not app.config["READ_ONLY"] and not app.config.get("TESTING"):
        from services import media_source
        media_source.remember_local_port(request.environ)
        from services import imdb_identity
        imdb_identity.start_scheduler(app.config["DATABASE"])


@app.before_request
def guard_read_only():
    if not app.config["READ_ONLY"]:
        return None
    if request.method in ("GET", "HEAD") and request.endpoint in READ_ONLY_ENDPOINTS:
        return None
    if request.endpoint is None:
        return None
    if request.accept_mimetypes.accept_html and not request.accept_mimetypes.accept_json:
        return render_template("read_only.html"), 503
    return jsonify(error=READ_ONLY_MESSAGE, read_only=True), 503


# 首次使用引导：媒体库还没建好时，页面请求先进入 /setup。
SETUP_ENDPOINTS = {"static", "setup_page", "setup_status", "setup_test", "setup_save", "setup_poster", "cloud_login_callback"}


def _library_ready() -> bool:
    ready = app.config.setdefault("LIBRARY_READY", set())
    key = str(app.config["DATABASE"])
    if key not in ready and _setup.library_ready(app.config["DATABASE"]):
        ready.add(key)  # 建好后不会再变回未就绪，只缓存“已就绪”
    return key in ready


@app.before_request
def guide_first_run():
    if app.config["READ_ONLY"] or request.method != "GET" or request.endpoint in SETUP_ENDPOINTS:
        return None
    # 只拦截浏览器的页面跳转（Accept 明确含 text/html），接口请求照常返回。
    if request.endpoint is None or "text/html" not in request.headers.get("Accept", ""):
        return None
    if not _library_ready():
        return redirect(url_for("setup_page"))
    return None


def _setup_guard():
    """设置会写入 .env：只读快照不提供；只接受本机地址，经 Cloudflare Tunnel 转发的请求不允许修改；写请求必须同源。"""
    if app.config["READ_ONLY"]:
        abort(404)
    if request.headers.get("Cf-Connecting-Ip") or not _host_allowed():
        return jsonify(ok=False, message="出于安全考虑，设置只能在运行 MovieDB 的电脑上修改。"), 403
    if request.method == "POST" and not _same_origin(required=True):
        return jsonify(ok=False, message=SOURCE_MESSAGE), 403
    return None


@app.get("/setup")
def setup_page():
    """首次使用引导；媒体库建好后改由设置页修改配置。"""
    if app.config["READ_ONLY"]:
        abort(404)
    if _library_ready():
        return redirect(url_for("settings_page"))
    from connectors.drives.alist_config import guess_path

    from viewmodels.setup import build_drive_picker

    drive_types = _drives.types()
    return render_template("setup.html", first_run=True, remote=bool(request.headers.get("Cf-Connecting-Ip")),
                           drive_types=drive_types, drive_brands=build_drive_picker(drive_types, _drives.logos()),
                           alist_path=guess_path())


@app.get("/setup/poster/<size>/<name>")
def setup_poster(size: str, name: str):
    """引导页海报墙：转发 TMDB 海报，沿用 TMDB 代理设置。"""
    if app.config["READ_ONLY"] or request.headers.get("Cf-Connecting-Ip"):
        abort(404)
    image = _setup.poster(size, name)
    if image is None:
        abort(404)
    response = Response(image[0], mimetype=image[1])
    response.cache_control.max_age = 86400
    response.cache_control.private = True
    return response


@app.get("/setup/status")
def setup_status():
    denied = _setup_guard()
    if denied:
        return denied
    return jsonify(_setup.current(app.config["DATABASE"]))


@app.post("/setup/test/<service>")
def setup_test(service: str):
    denied = _setup_guard()
    if denied:
        return denied
    try:
        return jsonify(_setup.run_test(service, request.get_json(silent=True) or {}))
    except _setup.SetupError as error:
        return jsonify(ok=False, message=str(error))


@app.post("/setup/save")
def setup_save():
    denied = _setup_guard()
    if denied:
        return denied
    try:
        result = _setup.save(request.get_json(silent=True) or {}, app.config["DATABASE"])
    except _setup.SetupError as error:
        return jsonify(ok=False, message=str(error)), 400
    except OSError as error:
        return jsonify(ok=False, message=f"写入配置失败：{error.strerror or error}"), 500
    secret_key = result.pop("secret_key", None)
    if secret_key:
        app.secret_key = secret_key
    app.config.get("LIBRARY_READY", set()).discard(str(app.config["DATABASE"]))
    _local_store.mark_guide_pending(app.config["DATABASE"])
    has_roots = bool(_local_store.list_roots(app.config["DATABASE"]))
    if has_roots and not app.config.get("TESTING") and not os.environ.get("MOVIEDB_AUTOSCAN_DISABLED"):
        from services.media_discovery import start_scan

        start_scan(app.config["DATABASE"])
    result["next"] = url_for("index")
    return jsonify(result)


# ---------------------------------------------------------------- 设置页


@app.get("/settings")
def settings_page():
    if app.config["READ_ONLY"]:
        abort(404)
    from connectors.drives.alist_config import guess_path

    return render_template(
        "settings.html",
        sections=_settings.SECTIONS,
        remote=bool(request.headers.get("Cf-Connecting-Ip")),
        drive_types=_drives.types(),
        drives=_drives.listing(),
        alist_path=guess_path(),
    )


@app.get("/settings/state")
def settings_state():
    denied = _setup_guard()
    if denied:
        return denied
    from services import data_reset

    state = _settings.state(restart_supported=callable(app.config.get("RESTART_HANDLER")))
    state["data"] = data_reset.describe(app)
    return jsonify(state)


@app.post("/settings/save")
def settings_save():
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    ai_enabled = payload.get("ai_enabled")
    try:
        result = _settings.save(payload.get("values") or {},
                                ai_enabled if isinstance(ai_enabled, bool) else None)
    except _settings.SettingsInvalid as error:
        return jsonify(ok=False, message="有设置需要修改。", errors=error.errors), 400
    except OSError as error:
        return jsonify(ok=False, message=f"写入配置失败：{error.strerror or error}"), 500
    result["applied"] = _settings.apply(result["changed"], app)
    result["status"] = _settings.statuses()
    return jsonify(result)


@app.route("/settings/imdb-episodes", methods=["GET", "POST"])
def settings_imdb_episodes():
    denied = _setup_guard()
    if denied:
        return denied
    from services import imdb_identity
    started = imdb_identity.start_update(app.config["DATABASE"]) if request.method == "POST" else False
    index = imdb_identity.status()
    response = jsonify(ok=True, started=started, index=index, status=_settings.imdb_status(index))
    response.set_etag(hashlib.sha256(response.get_data()).hexdigest())
    response.cache_control.private = True
    response.cache_control.no_cache = True
    return (response, 202 if started else 200) if request.method == "POST" else response.make_conditional(request)


@app.post("/settings/clear")
def settings_clear():
    """彻底删除所选的本机数据（不备份）；清除媒体库或连接设置后回到首次使用引导。"""
    from services import data_reset

    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    if str(payload.get("confirm") or "").strip() != data_reset.CONFIRM_WORD:
        return jsonify(ok=False, message=f"请输入“{data_reset.CONFIRM_WORD}”确认。"), 400
    try:
        result = data_reset.clear(app, payload.get("parts") or [])
    except data_reset.ResetError as error:
        return jsonify(ok=False, message=str(error)), 409
    if result["failed"]:
        result["message"] = f"部分文件正被占用，未能删除：{'、'.join(result['failed'])}。请重启 MovieDB 后再试。"
    return jsonify(result)


@app.post("/settings/test/<service>")
def settings_test(service: str):
    return setup_test(service)


@app.post("/settings/restart")
def settings_restart():
    denied = _setup_guard()
    if denied:
        return denied
    handler = app.config.get("RESTART_HANDLER")
    if not callable(handler):
        return jsonify(ok=False, manual=True, message="当前不是通过桌面版启动，请手动重启 MovieDB。")
    return jsonify(ok=True, url=handler())


# ---------------------------------------------------------------- 云服务账号与诊断日志（本机限定）


@app.get("/cloud/status")
def cloud_status():
    denied = _setup_guard()
    if denied:
        return denied
    _cloud_account.configure(app.config["DATABASE"])
    if request.args.get("refresh") == "1":
        info = _cloud_account.refresh(app.config["DATABASE"], force=True)
    else:
        info = _cloud_account.status(app.config["DATABASE"])
    return jsonify(ok=True, **info)


@app.post("/cloud/login/start")
def cloud_login_start():
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    callback = str(payload.get("callback") or "").strip()
    if callback and callback != _cloud_account.ANDROID_CALLBACK:
        return jsonify(ok=False, message="不支持此登录回调地址。"), 400
    if not callback:
        host = (urlsplit(f"//{request.host}").hostname or "").lower()
        if host in LOOPBACK_HOSTS:
            callback = f"{request.url_root.rstrip('/')}/cloud/callback"
    return jsonify(ok=True, **_cloud_account.begin_login(callback or None, database=app.config["DATABASE"]))


@app.post("/cloud/login/resume")
def cloud_login_resume():
    denied = _setup_guard()
    if denied:
        return denied
    if not app.config.get("ANDROID_APP"):
        abort(404)
    try:
        info = _cloud_account.resume_android_login(app.config["DATABASE"])
    except _cloud_account.CloudError as error:
        return jsonify(ok=False, code=error.code, message=str(error)), error.status or 400
    return jsonify(ok=True, completed=info is not None)


@app.post("/cloud/login/finish")
def cloud_login_finish():
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    _cloud_account.configure(app.config["DATABASE"])
    try:
        info = _cloud_account.finish_callback(
            payload.get("code", ""), payload.get("state", ""), database=app.config["DATABASE"], android=True,
        )
    except _cloud_account.CloudError as error:
        return jsonify(ok=False, code=error.code, message=str(error)), error.status or 400
    return jsonify(ok=True, cloud=info)


@app.get("/cloud/callback")
def cloud_login_callback():
    denied = _setup_guard()
    if denied:
        return denied
    code = request.args.get("code", "")
    state = request.args.get("state", "")
    _cloud_account.configure(app.config["DATABASE"])
    error_message = None
    try:
        _cloud_account.finish_callback(code, state, database=app.config["DATABASE"])
    except _cloud_account.CloudError as error:
        error_message = str(error)
    target = url_for("settings_page") + "#cloud" if _setup.library_ready(app.config["DATABASE"]) else url_for("setup_page")
    show_window = app.config.get("SHOW_WINDOW_HANDLER")
    if callable(show_window):
        if error_message is None:
            try:
                show_window()
            except Exception:  # noqa: BLE001
                pass
        from markupsafe import escape
        title = "登录未能完成" if error_message else "MovieDB 云服务登录成功"
        desc = escape(error_message) if error_message else "已自动同步到 MovieDB 桌面窗口，现在可以关闭此浏览器标签页。"
        html = (
            "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
            f"<title>{title}</title><meta name='viewport' content='width=device-width,initial-scale=1'>"
            "<style>body{margin:0;min-height:100vh;display:grid;place-items:center;"
            "font-family:system-ui,-apple-system,sans-serif;background:#111317;color:#f4f5f7;padding:24px}"
            ".card{max-width:420px;width:100%;background:#1b1f26;border:1px solid #2b313c;"
            "border-radius:16px;padding:28px;text-align:center}h1{font-size:20px;margin:0 0 10px}"
            "p{color:#adb5bd;font-size:14px;line-height:1.6;margin:0 0 18px}"
            "a{color:#fff;font-size:13px;opacity:.85}</style></head><body><div class='card'>"
            f"<h1>{title}</h1><p>{desc}</p>"
            f"<a href='{escape(target)}'>在浏览器中打开 MovieDB</a></div></body></html>"
        )
        return Response(html, mimetype="text/html")
    if error_message:
        flash(error_message, "danger")
    else:
        flash("MovieDB 云服务登录成功。", "success")
    return redirect(target)


@app.post("/cloud/pair")
def cloud_pair():
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    _cloud_account.configure(app.config["DATABASE"])
    try:
        info = _cloud_account.exchange_code(
            payload.get("code", ""),
            database=app.config["DATABASE"],
            device_name=payload.get("device_name"),
        )
    except _cloud_account.CloudError as error:
        return jsonify(ok=False, code=error.code, message=str(error)), error.status or 400
    return jsonify(ok=True, cloud=info, status=_settings.statuses())


@app.post("/cloud/redeem")
def cloud_redeem():
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    _cloud_account.configure(app.config["DATABASE"])
    try:
        result = _cloud_account.redeem(payload.get("code", ""), database=app.config["DATABASE"])
    except _cloud_account.CloudError as error:
        return jsonify(ok=False, code=error.code, message=str(error)), error.status or 400
    return jsonify(ok=True, applied=result["applied"], cloud=result["status"], status=_settings.statuses())


@app.post("/cloud/logout")
def cloud_logout():
    denied = _setup_guard()
    if denied:
        return denied
    _cloud_account.configure(app.config["DATABASE"])
    info = _cloud_account.logout(app.config["DATABASE"])
    return jsonify(ok=True, cloud=info, status=_settings.statuses())


@app.get("/settings/diagnostics/preview")
def diagnostics_preview():
    denied = _setup_guard()
    if denied:
        return denied
    return jsonify(ok=True, **_telemetry.preview_diagnostics())


@app.post("/settings/diagnostics/upload")
def diagnostics_upload():
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    samples = payload.get("samples")
    if isinstance(samples, str):
        samples = [line.strip() for line in samples.splitlines() if line.strip()]
    try:
        result = _telemetry.upload_diagnostics(
            note=str(payload.get("note") or ""),
            samples=samples if isinstance(samples, list) else [],
            include_log=payload.get("include_log", True) is not False,
        )
    except _cloud_account.CloudError as error:
        return jsonify(ok=False, code=error.code, message=str(error)), error.status or 400
    return jsonify(result)


@app.post("/desktop/show")
def desktop_show():
    """再次打开 MovieDB 时由新启动的进程调用：把已运行实例的窗口带到前台。

    只接受本机桌面启动器的请求（自定义请求头使网页无法跨站直接调用）。
    """
    if app.config["READ_ONLY"] or request.headers.get("Cf-Connecting-Ip") \
            or request.headers.get("X-MovieDB-Desktop") != "1":
        abort(404)
    handler = app.config.get("SHOW_WINDOW_HANDLER")
    return jsonify(shown=bool(handler()) if callable(handler) else False)


@app.after_request
def mark_origin(response):
    # 云端 Worker 根据该标记区分本地应用响应与 Tunnel 离线错误。
    response.headers["X-MovieDB-Origin"] = "snapshot" if app.config["READ_ONLY"] else "local"
    return response


@app.template_filter("card_image")
def card_image(path: str | None) -> str | None:
    cache = g.setdefault("card_image_paths", {})
    if path not in cache:
        options = {"static_root": app.config["MEDIA_ROOT"]}
        if app.config["THUMBNAIL_INDEX"] is not None:
            options["thumbnail_index"] = app.config["THUMBNAIL_INDEX"]
        cache[path] = get_card_image_path(path, **options)
    return cache[path]


@app.template_filter("image_size")
def image_size(path: str | None) -> tuple[int, int] | None:
    """图片固有宽高：模板写进 <img width height>，加载前就按比例占好位置。"""
    from services.thumbnails import image_size as read_size
    return read_size(path, app.config["MEDIA_ROOT"], paths.APP_STATIC)


@app.template_filter("image_tone")
def image_tone(path: str | None) -> dict | None:
    """海报 / 背景图的环境色与 BlurHash；尚未生成时返回 None。"""
    if not path:
        return None
    if app.config["IMAGE_TONES"] is not None:
        value = app.config["IMAGE_TONES"].get(path)
        return {"color": value[0], "blurhash": value[1]} if value else None
    tones = g.get("image_tones")
    if tones is None:
        tones = g.image_tones = load_tones(app.config["MEDIA_ROOT"])
    return tones.get(path)


def _empty_state_kind() -> str:
    if app.config["READ_ONLY"]:
        return "empty_scan"
    try:
        if not _drives.listing():
            return "no_drive"
        if not _local_store.list_roots(app.config["DATABASE"]):
            return "no_root"
        from services import import_jobs, media_discovery
        scan = media_discovery.scan_summary(app.config["DATABASE"])
        if scan.get("status") in ("running", "recognizing") or import_jobs.busy(app.config["DATABASE"]):
            return "importing"
        return "empty_scan"
    except Exception:
        return "no_drive"


def _should_show_guide(empty_library: bool) -> bool:
    if app.config["READ_ONLY"]:
        return False
    try:
        state = _local_store.get_state(app.config["DATABASE"], "guide_state")
    except Exception:
        return False
    if state == "done":
        return False
    if state == "pending":
        return True
    return empty_library


@app.get("/")
def index():
    db = get_db()
    raw = query_home(db)
    is_empty = not raw["recent_added"] and not raw["recent_watch"] and not raw["collections"]
    show_guide = _should_show_guide(is_empty)
    page = build_home_viewmodel(
        raw,
        empty_state_kind=_empty_state_kind() if is_empty else "",
        show_guide=show_guide,
    )
    return render_template("index.html", page=page, first_run=show_guide)


@app.post("/guide/complete")
def complete_guide():
    if app.config["READ_ONLY"]:
        abort(404)
    _local_store.set_state(app.config["DATABASE"], "guide_state", "done")
    raw = query_home(get_db())
    is_empty = not raw["recent_added"] and not raw["recent_watch"] and not raw["collections"]
    return jsonify({"ok": True, "empty_library": is_empty})


@app.get("/api/showcase")
def api_showcase():
    rows = get_showcase_titles(get_db())
    items = build_showcase_viewmodel(rows, static_urls=True)
    return jsonify({"items": items, "total": len(items)})


@app.get("/discover")
def discover_page():
    tab = (request.args.get("tab") or "").strip().lower()
    if tab == "awards":
        return tv_awards_page()
    if tab == "picks" and not app.config["READ_ONLY"]:
        return tv_picks_page()
    return tv_charts_page()


def tv_charts_view(*, force_refresh=False):
    """网页、JSON 和 Android 进程内浏览共用同一条查询路径。"""
    read_only = bool(app.config["READ_ONLY"])
    chart = tv_recommendations.get_chart(
        app.config["DATABASE"], period=request.args.get("period"),
        genre=request.args.get("genre", 0, type=int), country=request.args.get("country"),
        page=request.args.get("page", 1, type=int), revision=request.args.get("rev", ""),
        read_only=read_only, force_refresh=force_refresh and not read_only,
    )
    return build_charts_page_viewmodel(
        chart, tv_recommendations.get_awards_archive(), get_library_tv_index(get_db()), read_only=read_only,
    )


@app.get("/tv/charts")
def tv_charts_page():
    return render_template("tv_charts.html", page=tv_charts_view())


def tv_picks_page():
    return render_template("tv_picks.html")


@app.get("/api/discover/picks")
def api_discover_picks():
    from viewmodels.recommendations import build_picks

    awards, sources = tv_recommendations.pick_sources(app.config["DATABASE"])
    response = jsonify(items=build_picks(get_library_media_index(get_db()), awards, sources))
    response.cache_control.no_store = True
    return response


@app.get("/tv/awards")
def tv_awards_page():
    read_only = bool(app.config["READ_ONLY"])
    award_id = (request.args.get("award") or "emmy").strip().lower()
    edition = (request.args.get("edition") or "2026").strip()
    awards_archive = tv_recommendations.get_awards_archive()
    library_index = get_library_media_index(get_db())
    page = build_awards_page_viewmodel(
        awards_archive,
        library_index,
        award_id=award_id,
        edition_key=edition,
        read_only=read_only,
    )
    return render_template("tv_awards.html", page=page)


@app.get("/api/tv/charts")
def api_tv_charts():
    page = tv_charts_view(force_refresh=request.args.get("refresh") == "1")
    return jsonify(source=page["source"], period=page["period"], chart=page["chart"],
                   all_url=page["all_url"], next_url=page["next_url"])


@app.get("/api/tv/preview")
def api_tv_preview():
    read_only = bool(app.config["READ_ONLY"])
    tmdb_id = request.args.get("tmdb_id", type=int)
    imdb_id = (request.args.get("imdb_id") or "").strip() or None
    douban_id = (request.args.get("douban_id") or "").strip() or None
    media_type = (request.args.get("media_type") or "tv").strip().lower()
    if media_type not in ("tv", "movie"):
        return jsonify(error="媒体类型无效。"), 400
    if tmdb_id is None and not imdb_id and not douban_id:
        return jsonify(error="缺少电影标识参数。" if media_type == "movie" else "缺少剧集标识参数。"), 400
    item = tv_recommendations.get_tv_preview(
        app.config["DATABASE"],
        tmdb_id=tmdb_id,
        imdb_id=imdb_id,
        douban_id=douban_id,
        read_only=read_only,
        media_type=media_type,
    )
    if item is None:
        return jsonify(error="未找到对应的电影信息。" if media_type == "movie" else "未找到对应的剧集信息。"), 404
    awards_archive = tv_recommendations.get_awards_archive()
    library_index = get_library_media_index(get_db())
    from viewmodels.recommendations import _build_honors_map, _build_tv_card

    honors_by_imdb, honors_by_tmdb = _build_honors_map(awards_archive)
    card = _build_tv_card(
        item, library_index, honors_by_imdb, honors_by_tmdb, read_only=read_only
    )
    return jsonify(preview=card["preview"])


@app.get("/recommendations/person")
def api_person_preview():
    read_only = bool(app.config["READ_ONLY"])
    person_id = request.args.get("id", type=int)
    if person_id is None:
        return jsonify(error="缺少人物标识参数。"), 400
    from services import tv_people
    from viewmodels.people import build_person_preview

    payload = tv_people.get_person_preview(
        app.config["DATABASE"], person_id, read_only=read_only
    )
    if payload is None:
        return jsonify(error="未找到对应的人物信息。"), 404
    person = build_person_preview(
        payload, get_library_credit_index(get_db()), read_only=read_only
    )
    return jsonify(person=person)


@app.get("/recommendations/image")
def recommendation_image():
    if app.config["READ_ONLY"]:
        abort(404)
    from connectors import tv_charts

    source = (request.args.get("source") or "").strip().lower()
    ref = (request.args.get("ref") or "").strip()
    size = (request.args.get("size") or "w500").strip()
    result = tv_charts.fetch_proxy_image(source, ref, size=size)
    if result is None:
        abort(404)
    data, content_type = result
    response = Response(data, mimetype=content_type)
    response.cache_control.public = True
    response.cache_control.max_age = 86400
    return response


@app.get("/shelves/genre")
def genre_shelf():
    rows = query_catalog(get_db())
    return render_template("genres.html", cards=build_genre_cards(rows), page_title="类型", empty_message="暂无可用类型。", card_param="genre")


@app.get("/shelves/decade")
def decade_shelf():
    rows = query_catalog(get_db())
    return render_template("genres.html", cards=build_decade_cards(rows), page_title="发行年代", empty_message="暂无可用发行年代。", card_param="decade")


@app.get("/catalog")
def catalog():
    filters = parse_catalog_filters(request.args)
    raw = query_catalog(get_db(), filters)
    options = get_catalog_options(get_db())
    page = build_catalog_viewmodel(raw, options, filters)
    return render_template("genre_page.html", page=page)


@app.get("/favorites")
def favorites_library():
    raw = query_collection(get_db())
    page = build_collection_viewmodel(raw)
    return render_template("favorites_page.html", page=page)


@app.get("/collection/<int:collection_id>")
def collection_detail(collection_id: int):
    raw = query_collection(get_db(), collection_id)
    if raw is None:
        abort(404)
    page = build_collection_viewmodel(raw)
    return render_template("favorites_page.html", page=page)


@app.post("/collection/<int:collection_id>/<title_id>/toggle")
def toggle_collection_item(collection_id: int, title_id: str):
    try:
        added = toggle_library_collection_item(
            app.config["DATABASE"], collection_id, title_id
        )
    except ValueError:
        abort(404)
    flash("已加入收藏。" if added else "已取消收藏。", "success")
    return redirect(_safe_return_url())


@app.get("/title/<title_id>")
def title_detail(title_id: str):
    raw = query_title(
        get_db(),
        title_id,
        season_number=request.args.get("season", type=int),
        episode_number=request.args.get("episode", type=int),
    )
    if raw is None:
        abort(404)
    media = build_title_viewmodel(
        raw,
        return_to=request.full_path,
        select_resume=request.args.get("resume") == "1",
    )
    honors = tv_recommendations.get_title_awards(
        title_id, raw["root"].get("tmdb_id")
    )
    media["honors"] = build_detail_honors(honors, series=media["media_type"] == "tv")
    return render_template("detail.html", media=media)


@app.get("/title/<title_id>/episode-panel")
def episode_panel(title_id: str):
    raw = query_title(get_db(), title_id)
    if raw is None or raw["requested"]["title_type"] != "episode":
        abort(404)
    media = build_title_viewmodel(raw)
    return render_template(
        "episode_panel.html",
        episode=media["selected_episode"],
        genres=media["genres"],
    )


@app.post("/title/<title_id>/resume")
def resume_title(title_id: str):
    title = get_title(get_db(), title_id)
    if title is None or title["title_type"] != "series":
        abort(404)
    source = series_resume_source(get_series_episode_rows(get_db(), title_id))
    if not source:
        abort(404)
    return redirect(
        url_for("play_media_file", file_id=source["file_id"]),
        code=307,
    )


def _after_reroute(result):
    """网盘操作让某些路径换了来源：旧的扫描结果与签名不再可信，立即在后台重新扫描。
    还没有任何扫描目录时（首次引导刚加完网盘）不扫：扫了只会报“还没有选择扫描目录”，这个错误会一直留到源数据页。"""
    if result.get("ok") and result.get("rerouted") and not app.config.get("TESTING"):
        from services.media_discovery import has_scan_scope, start_scan
        if has_scan_scope(app.config["DATABASE"]):
            start_scan(app.config["DATABASE"], refresh=True)
    return result


@app.post("/manager/drives/save")
def save_drive():
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    try:
        result = _drives.save(
            payload.get("mount"), payload.get("kind"), payload.get("config") or {},
            enabled=payload.get("enabled"), create=payload.get("create") is True,
        )
    except (RuntimeError, ValueError) as error:
        return jsonify(ok=False, message=str(error)), 400
    return jsonify(_after_reroute(result))


@app.post("/manager/drives/<mount>/test")
def test_drive(mount):
    denied = _setup_guard()
    if denied:
        return denied
    return jsonify(_drives.test(mount))


@app.post("/manager/drives/<mount>/toggle")
def toggle_drive(mount):
    denied = _setup_guard()
    if denied:
        return denied
    return jsonify(_after_reroute(_drives.toggle(mount)))


@app.post("/manager/drives/<mount>/delegate")
def delegate_drive(mount):
    denied = _setup_guard()
    if denied:
        return denied
    return jsonify(_after_reroute(_drives.delegate(mount, True)))


@app.post("/manager/drives/<mount>/reclaim")
def reclaim_drive(mount):
    denied = _setup_guard()
    if denied:
        return denied
    return jsonify(_after_reroute(_drives.delegate(mount, False)))


@app.post("/manager/drives/<mount>/delete")
def delete_drive(mount):
    denied = _setup_guard()
    if denied:
        return denied
    return jsonify(_after_reroute(_drives.delete(mount)))


@app.post("/manager/drives/qr-login")
def drive_qr_login():
    """扫码登录：action=start 返回二维码，poll 查询是否已确认；确认后直接保存挂载。"""
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    try:
        if payload.get("action") == "poll":
            return jsonify(_after_reroute(_drives.qr_poll(payload.get("login_id"))))
        return jsonify(_drives.qr_start(payload.get("kind"), payload.get("mount"), payload.get("create") is True))
    except (RuntimeError, ValueError) as error:
        return jsonify(ok=False, message=str(error)), 400


@app.post("/manager/drives/oauth")
def drive_oauth():
    """网页授权完成：url 为授权结束后的网址（或其中 # 后的部分），解码出令牌后保存挂载。"""
    denied = _setup_guard()
    if denied:
        return denied
    payload = request.get_json(silent=True) or {}
    try:
        return jsonify(_after_reroute(_drives.oauth_finish(
            payload.get("kind"), payload.get("mount"), payload.get("url"), payload.get("create") is True)))
    except (RuntimeError, ValueError) as error:
        return jsonify(ok=False, message=str(error)), 400


@app.post("/manager/drives/import-alist")
def import_alist_drives():
    """读取本机 AList / OpenList 的 data.db 或备份 JSON：action=preview 只列出处理方式，apply 导入所选挂载。"""
    denied = _setup_guard()
    if denied:
        return denied
    from services import alist_import

    payload = request.get_json(silent=True) or {}
    try:
        if payload.get("action") == "apply":
            return jsonify(_after_reroute(alist_import.apply(payload.get("path"), payload.get("mounts"))))
        return jsonify(alist_import.preview(payload.get("path")))
    except ValueError as error:
        return jsonify(ok=False, message=str(error)), 400


@app.get("/media")
def media():
    """个性化：已入库作品的海报、评分与失效文件。"""
    title_type = request.args.get("type", "all")
    if title_type == "tv":
        title_type = "series"
    if title_type not in ("all", "movie", "series"):
        title_type = "all"
    raw = query_manager(
        get_db(),
        query=(request.args.get("q") or "").strip() or None,
        title_type=title_type,
    )
    missing = {} if app.config["READ_ONLY"] else missing_by_title(app.config["DATABASE"])
    health = "missing" if request.args.get("health") == "missing" and missing else ""
    if health:
        raw = {**raw, "titles": [title for title in raw["titles"] if title["title_id"] in missing]}
    page = build_manager_viewmodel(
        raw,
        active_tab="overview",
        return_to=request.full_path,
        missing=missing,
    )
    return render_template(
        "media.html",
        active_tab="overview",
        overview=page,
        artwork_allowed=not app.config["READ_ONLY"] and _cloud_account.can_use_remote_artwork(app.config["DATABASE"]),
        artwork_message=_cloud_account.ARTWORK_PLUS_MESSAGE,
        missing_total=sum(missing.values()),
        health=health,
    )


@app.get("/media/sources")
def media_sources():
    """源数据：网盘来源、扫描目录与文件关联。"""
    if app.config["READ_ONLY"]:
        return render_template("media.html", active_tab="associate")
    from connectors.drives.alist_config import guess_path

    media_paths = get_media_paths(get_db()) if _setup.library_ready(app.config["DATABASE"]) else []
    return render_template(
        "media.html",
        active_tab="associate",
        drive_types=_drives.types(),
        drives=_drives.listing(),
        missing_mounts=_drives.missing_mounts(media_paths) if media_paths else [],
        alist_path=guess_path(),
        empty_library=not media_paths,
    )


@app.get("/manager/association/linked")
def linked_association_files():
    rows = query_associated_files(get_db()) if _setup.library_ready(app.config["DATABASE"]) else []
    response = jsonify(build_associated_viewmodel(rows))
    response.set_etag(hashlib.sha256(response.get_data()).hexdigest())
    response.cache_control.private = True
    response.cache_control.no_cache = True
    return response.make_conditional(request)


@app.get("/manager/titles/search")
def search_import_titles():
    media_type = request.args.get("type", "movie")
    try:
        payload = search_titles(
            request.args.get("q", ""), media_type, request.args.get("page", "1")
        )
    except requests.RequestException:
        return jsonify(error="TMDB 暂时无法访问，请稍后重试或手动填写 IMDb ID。"), 502
    except RuntimeError:
        return jsonify(error="TMDB 尚未配置，请手动填写 IMDb ID。"), 503
    except ValueError as error:
        return jsonify(error=str(error)), 400
    return jsonify(build_search_viewmodel(payload, media_type))


@app.get("/manager/titles/select")
def select_import_title():
    try:
        title = select_title(
            request.args.get("type", "movie"),
            request.args.get("tmdb_id", ""),
        )
    except requests.RequestException:
        return jsonify(error="无法获取 IMDb 映射，请稍后重试。"), 502
    except RuntimeError:
        return jsonify(error="TMDB 尚未配置，请手动填写 IMDb ID。"), 503
    except ValueError as error:
        return jsonify(error=str(error)), 400
    selection = build_selection_viewmodel(title)
    return jsonify({**selection, "tmdb_id": selection["tmdb_id"] or int(request.args["tmdb_id"])})


@app.get("/manager/titles/poster")
def import_title_poster():
    media_type = request.args.get("type", "")
    tmdb_id = request.args.get("tmdb_id", "")
    if media_type not in ("movie", "tv") or not tmdb_id.isdigit() or not 1 <= len(tmdb_id) <= 10:
        abort(400)
    try:
        path = tmdb.chinese_search_poster(media_type, int(tmdb_id))
    except (requests.RequestException, RuntimeError, ValueError):
        abort(502)
    if not path:
        abort(404)
    response = redirect(f"{tmdb.image_origin()}/w185{path}")
    response.cache_control.max_age = 600
    return response


@app.route("/manager/discovery", methods=["GET", "POST"])
def discover_import_media():
    if request.method == "POST":
        payload = request.get_json(silent=True) or {}
        if (isinstance(payload, dict) and payload.get("action") == "cancel") or request.args.get("action") == "cancel":
            cancel_scan(app.config["DATABASE"])
        else:
            start_scan(app.config["DATABASE"], refresh=request.args.get("refresh") == "1")
        return jsonify(scan_status(app.config["DATABASE"]))
    # 扫描期间页面每隔一两秒轮询：内容没变时回 304，省去传输与整表重绘。
    response = jsonify(scan_status(app.config["DATABASE"]))
    response.set_etag(hashlib.sha256(response.get_data()).hexdigest())
    response.cache_control.private = True
    response.cache_control.no_cache = True
    return response.make_conditional(request)


def _discovery_payload():
    payload = request.get_json(silent=True)
    if not isinstance(payload, dict):
        raise ValueError("请求数据必须是 JSON 对象。")
    path = payload.get("path")
    if path != "/":
        path = discovery_path(path)
    return payload, path


@app.post("/manager/discovery/roots")
def update_discovery_roots():
    try:
        payload = request.get_json(silent=True)
        if not isinstance(payload, dict):
            raise ValueError("请求数据必须是 JSON 对象。")
        action = payload.get("action", "add")
        batch = "paths" in payload
        if batch:
            paths = payload["paths"]
            if action != "add" or not isinstance(paths, list) or not 1 <= len(paths) <= 500:
                raise ValueError("请选择 1 至 500 个目录。")
            paths = [discovery_path(value) for value in paths]
        else:
            _, path = _discovery_payload()
        automatic = payload.get("auto_import", False)
        if not isinstance(automatic, bool):
            raise ValueError("自动导入选项无效。")
        if batch:
            _local_store.merge_roots(app.config["DATABASE"], paths, automatic)
        elif action == "remove":
            _local_store.remove_root(app.config["DATABASE"], path)
        elif path == "/":
            raise ValueError("请选择具体的目录。")
        elif action == "mode" and "auto_import" in payload:
            _local_store.set_root_mode(app.config["DATABASE"], path, automatic)
        elif action == "add":
            _local_store.add_root(app.config["DATABASE"], path, auto_import=automatic)
        else:
            raise ValueError("扫描目录操作无效。")
    except ValueError as error:
        return jsonify(error=str(error)), 400
    cancel_scan(app.config["DATABASE"])
    modes = _local_store.root_modes(app.config["DATABASE"])
    return jsonify(roots=list(modes), auto_import_roots=[path for path, enabled in modes.items() if enabled])


@app.get("/manager/discovery/browse")
def browse_discovery_folders():
    try:
        return jsonify(browse_alist(request.args.get("path") or "/"))
    except ValueError as error:
        return jsonify(error=str(error)), 400
    except (RuntimeError, requests.RequestException):
        return jsonify(error="无法读取网盘，请检查挂载配置。"), 503


@app.post("/manager/discovery/ignore")
def ignore_discovery_record():
    try:
        payload, path = _discovery_payload()
        set_ignored(app.config["DATABASE"], path, str(payload.get("name") or path)[:300],
                    payload.get("ignored", True) is not False)
    except ValueError as error:
        return jsonify(error=str(error)), 400
    return jsonify(ok=True)


@app.post("/manager/discovery/recognize")
def recognize_discovery_record():
    try:
        _, path = _discovery_payload()
        record = find_record(app.config["DATABASE"], path)
        if record is None:
            raise ValueError("该内容不在本次扫描结果中，请刷新。")
        result = _recognition.recognize(app.config["DATABASE"], record)
    except ValueError as error:
        return jsonify(error=str(error)), 400
    except requests.RequestException:
        return jsonify(error="TMDB 或 AI 服务暂时无法访问，请稍后重试。"), 502
    except RuntimeError:
        return jsonify(error="TMDB 尚未配置。"), 503
    _local_store.save_recognition(app.config["DATABASE"], path,
                                      _recognition.signature(record, ai=_recognition.ai_used(result)), result)
    if result.get("status") == "ready" and (app.config.get("ANDROID_APP") or
            any(_local_store.root_modes(app.config["DATABASE"]).values())):
        from services import import_jobs
        try:
            jobs = import_jobs.submit_ready(app.config["DATABASE"], only=path, image_root=app.config["IMAGE_ROOT"],
                                             directory_policy=not app.config.get("ANDROID_APP"))
        except (ValueError, OSError, RuntimeError, sqlite3.Error):
            app.logger.exception("重新识别后自动入库失败")
            jobs = []
        result = {**result, "auto_submitted": bool(jobs)}
    return jsonify(result)


@app.get("/manager/titles/episodes")
def import_title_metadata():
    try:
        return jsonify(title_metadata(app.config["DATABASE"], request.args.get("title_id", "")))
    except ValueError as error:
        return jsonify(error=str(error)), 400
    except requests.RequestException:
        return jsonify(error="TMDB 暂时无法访问，请稍后重试。"), 502
    except RuntimeError:
        return jsonify(error="TMDB 尚未配置。"), 503


@app.get("/manager/tasks")
def background_tasks():
    from services.task_status import snapshot
    from services import ai_import_advisor

    data = snapshot(app.config["DATABASE"])
    data["pending_issues"] = ai_import_advisor.pending_issue_count(app.config["DATABASE"])
    response = jsonify(data)
    response.set_etag(hashlib.sha256(response.get_data()).hexdigest())
    response.cache_control.private = True
    response.cache_control.no_cache = True
    return response.make_conditional(request)


@app.get("/manager/tasks/detail")
def background_task_detail():
    from services.task_status import detail
    result = detail(app.config["DATABASE"], request.args.get("id"),
                    title_url=lambda title_id: url_for("title_detail", title_id=title_id))
    if result is None:
        return jsonify(error="任务已结束或已移除。"), 404
    response = jsonify(result)
    response.set_etag(hashlib.sha256(response.get_data()).hexdigest())
    response.cache_control.private = True
    response.cache_control.no_cache = True
    return response.make_conditional(request)


@app.get("/api/ai-import/overview")
def ai_import_overview():
    denied = _setup_guard()
    if denied:
        return denied
    from services import ai_import_advisor
    return jsonify(ai_import_advisor.build_overview(app.config["DATABASE"]))


@app.post("/api/ai-import/advise")
def ai_import_advise():
    denied = _setup_guard()
    if denied:
        return denied
    from services import ai_import_advisor
    payload = request.get_json(silent=True) or {}
    issue_id = str(payload.get("issue_id") or "").strip()
    hint = str(payload.get("hint") or "").strip()
    if not issue_id:
        return jsonify(ok=False, error="缺少待处理项编号。"), 400
    try:
        card = ai_import_advisor.advise_issue(app.config["DATABASE"], issue_id, user_hint=hint)
    except ValueError as error:
        return jsonify(ok=False, error=str(error)), 400
    return jsonify(ok=True, issue=card)


@app.post("/api/ai-import/apply")
def ai_import_apply():
    denied = _setup_guard()
    if denied:
        return denied
    from services import ai_import_advisor
    payload = request.get_json(silent=True) or {}
    issue_id = str(payload.get("issue_id") or "").strip()
    option_id = str(payload.get("option_id") or "").strip()
    action = payload.get("action") if isinstance(payload.get("action"), dict) else None
    if not issue_id and not action:
        return jsonify(ok=False, error="请选择要执行的方案。"), 400
    try:
        result = ai_import_advisor.apply_option(
            app.config["DATABASE"],
            app.config["IMAGE_ROOT"],
            issue_id=issue_id,
            option_id=option_id,
            action=action,
        )
    except ValueError as error:
        return jsonify(ok=False, error=str(error), message=str(error)), 400
    return jsonify(result)


@app.post("/api/ai-import/chat")
def ai_import_chat():
    denied = _setup_guard()
    if denied:
        return denied
    from services import ai_import_advisor
    payload = request.get_json(silent=True) or {}
    message = str(payload.get("message") or "").strip()
    issue_id = str(payload.get("issue_id") or "").strip() or None
    try:
        result = ai_import_advisor.handle_chat(
            app.config["DATABASE"],
            app.config["IMAGE_ROOT"],
            message,
            issue_id=issue_id,
        )
    except ValueError as error:
        return jsonify(ok=False, error=str(error)), 400
    return jsonify(result)


@app.route("/manager/association/jobs", methods=["GET", "POST"])
def association_jobs():
    from services import import_jobs

    if request.content_length and request.content_length > MAX_BATCH_JSON_BYTES:
        return jsonify(error="关联数据过大。"), 413
    try:
        if request.method == "POST":
            payload = request.get_json(silent=True)
            if not isinstance(payload, dict):
                raise ValueError("请求数据必须是 JSON 对象。")
            if payload.get("action") == "cancel":
                result = import_jobs.cancel(app.config["DATABASE"], payload.get("ids"))
            elif payload.get("action") == "retry":
                from models import import_store
                with import_jobs.runtime.write_lock:
                    result = import_store.retry(app.config["DATABASE"], payload.get("ids"), payload.get("indexes"))
                import_jobs.start(app.config["DATABASE"], wake=True)
            else:
                result = import_jobs.submit(app.config["DATABASE"], app.config["IMAGE_ROOT"], payload.get("selections"))
        else:
            ids = request.args.get("ids")
            result = import_jobs.status(app.config["DATABASE"], ids.split(",") if ids else None)
            import_jobs.start(app.config["DATABASE"])
    except ValueError as error:
        return jsonify(error=str(error)), 400
    except (OSError, RuntimeError, sqlite3.Error):
        return jsonify(error="无法读取关联任务，请稍后重试。"), 503
    response = jsonify(result)
    response.cache_control.no_store = True
    return response, 202 if request.method == "POST" else 200


@app.post("/manager/import/batch")
def import_media_batch():
    """按 IMDb ID 批量录入。页面上已没有入口，只保留给开发测试（造数据、回归测试），不要删除。"""
    try:
        items = _read_batch_import_items()
        result = import_media_batch_service(
            library_database=app.config["DATABASE"],
            image_root=app.config["IMAGE_ROOT"],
            items=items,
        )
    except _media_import.MediaImportError as error:
        flash(str(error), "danger")
        return redirect(url_for("media_sources"))

    failures = result["failures"]
    if failures:
        failure = failures[0]
        title_id = failure["title_id"] or "未填写 Title ID"
        location = (
            f"第 {failure['index']} 条（{title_id}）"
            if failure["index"]
            else "写入阶段"
        )
        flash(
            f"批量录入失败，全部内容均未写入。{location}：{failure['message']}",
            "danger",
        )
    else:
        flash(f"批量录入完成：成功 {len(result['successes'])} 条。", "success")
    return redirect(url_for("media_sources"))


def _read_batch_import_items() -> list[dict]:
    upload = request.files.get("json_file")
    if upload is not None and upload.filename:
        raw = upload.stream.read(MAX_BATCH_JSON_BYTES + 1)
        if len(raw) > MAX_BATCH_JSON_BYTES:
            raise _media_import.MediaImportError("JSON 文件不能超过 1 MiB。")
        try:
            payload = json.loads(raw.decode("utf-8-sig"))
        except (UnicodeDecodeError, json.JSONDecodeError) as error:
            raise _media_import.MediaImportError("JSON 文件不是有效的 UTF-8 JSON 数据。") from error
        return normalize_batch_import_items(payload)

    fields = ("title_id", "season_number", "episode_number", "alist_url")
    values = {field: request.form.getlist(field) for field in fields}
    counts = {len(entries) for entries in values.values()}
    if len(counts) != 1:
        raise _media_import.MediaImportError("批量表单字段数量不一致，请刷新页面后重试。")
    row_count = counts.pop() if counts else 0
    payload = {
        "items": [
            {field: values[field][index] for field in fields}
            for index in range(row_count)
        ]
    }
    return normalize_batch_import_items(payload)


@app.post("/manager/ratings/refresh")
def refresh_manager_ratings():
    title_ids = get_rating_title_ids(get_db())
    return jsonify(
        start_rating_refresh(app.config["DATABASE"], title_ids)
    )


@app.get("/manager/ratings/refresh")
def manager_rating_refresh_status():
    return jsonify(get_rating_refresh_status())


def _require_artwork_plus(view):
    from functools import wraps

    @wraps(view)
    def guarded(*args, **kwargs):
        if app.config["READ_ONLY"]:
            abort(404)
        if not _cloud_account.can_use_remote_artwork(app.config["DATABASE"]):
            return jsonify(ok=False, code="plus_required", message=_cloud_account.ARTWORK_PLUS_MESSAGE), 403
        return view(*args, **kwargs)

    return guarded


@app.post("/manager/<title_id>/artwork")
@_require_artwork_plus
def select_media_artwork(title_id: str):
    artwork_type = request.form.get("artwork_type", "")
    position = request.form.get("position", type=int)
    selections = []
    if artwork_type and position is not None:
        selections.append((artwork_type, position))
    else:
        for field, mapped_type in (
            ("poster_position", "poster"),
            ("backdrop_position", "landscape_poster"),
            ("logo_position", "logo"),
        ):
            selected_position = request.form.get(field, type=int)
            if selected_position is not None:
                selections.append((mapped_type, selected_position))
    if not selections:
        abort(400)
    try:
        set_library_primary_artworks(
            app.config["DATABASE"],
            title_id,
            selections,
        )
    except ValueError:
        abort(404)
    flash("主图片已更新。", "success")
    return redirect(_safe_return_url(default_endpoint="media"))


@app.get("/manager/<title_id>/artwork/remote")
@_require_artwork_plus
def list_remote_artwork(title_id: str):
    title = get_title(get_db(), title_id)
    if title is None or not title.get("tmdb_id"):
        return jsonify(ok=False, code="not_found", message="该作品缺少 TMDB 编号，暂不支持在线图库。"), 404
    media_type = "movie" if title.get("title_type") == "movie" else "tv"
    _cloud_account.configure(app.config["DATABASE"])
    try:
        payload = tmdb.fetch_remote_artwork(media_type, int(title["tmdb_id"]))
    except _cloud_account.CloudError as error:
        return jsonify(ok=False, code=error.code, message=str(error)), error.status or 400
    return jsonify(ok=True, title_id=title_id, **{k: payload.get(k, []) for k in ("posters", "backdrops", "logos")})


@app.get("/manager/artwork/remote-thumb")
@_require_artwork_plus
def remote_artwork_thumb():
    size = request.args.get("size", "w342")
    file_path = request.args.get("path", "")
    _cloud_account.configure(app.config["DATABASE"])
    result = tmdb.fetch_remote_artwork_thumb(size, file_path)
    if result is None:
        abort(404)
    content, content_type = result
    response = Response(content, mimetype=content_type)
    response.cache_control.private = True
    response.cache_control.max_age = 3600
    return response


@app.post("/manager/<title_id>/artwork/remote")
@_require_artwork_plus
def apply_remote_artwork(title_id: str):
    _cloud_account.configure(app.config["DATABASE"])
    payload = request.get_json(silent=True) or {}
    artwork_type = str(payload.get("artwork_type") or "").strip()
    file_path = str(payload.get("file_path") or "").strip()
    try:
        remote_path, local_path = tmdb.download_custom_artwork(
            title_id, artwork_type, file_path, app.config["IMAGE_ROOT"]
        )
        install_primary_artwork(app.config["DATABASE"], title_id, artwork_type, remote_path, local_path)
    except ValueError as error:
        return jsonify(ok=False, code="invalid_request", message=str(error)), 400
    except requests.RequestException:
        return jsonify(ok=False, code="download_failed", message="下载在线图片失败，请稍后重试。"), 502
    _telemetry.record("artwork_pick", service="remote", status_code=200)
    card_path = get_card_image_path(local_path, static_root=app.config["MEDIA_ROOT"])
    return jsonify(
        ok=True,
        title_id=title_id,
        artwork_type=artwork_type,
        local_path=local_path,
        src=url_for("static", filename=card_path),
        original=url_for("static", filename=local_path),
    )


@app.get("/title/<title_id>/deletion")
def preview_title_removal(title_id: str):
    try:
        plan = preview_title_deletion(
            app.config["DATABASE"], app.config["IMAGE_ROOT"], title_id, app.secret_key
        )
        preview = build_deletion_viewmodel(plan)
        response = jsonify(title_id=preview["title_id"], name=preview["name"], token=preview["token"],
                           confirm_label=preview["confirm_label"],
                           html=render_template("_title_deletion_content.html", preview=preview))
        response.headers["Cache-Control"] = "no-store"
        return response
    except ValueError as error:
        return jsonify(error=str(error)), 404
    except (OSError, sqlite3.Error):
        app.logger.exception("Title deletion preview failed")
        return jsonify(error="无法完成删除前检查，请稍后重试。"), 503


@app.post("/title/<title_id>/deletion")
def remove_title(title_id: str):
    payload = request.get_json(silent=True) or {}
    if not isinstance(payload, dict):
        return jsonify(error="删除请求无效。"), 400
    try:
        plan, warnings = execute_title_deletion(
            app.config["DATABASE"], app.config["IMAGE_ROOT"], title_id,
            payload.get("token"), app.secret_key
        )
    except _title_deletion.DeletionChanged as error:
        return jsonify(error=str(error)), 409
    except ValueError as error:
        return jsonify(error=str(error)), 404
    except (OSError, sqlite3.Error):
        app.logger.exception("Title deletion failed")
        return jsonify(error="删除未完成，请重新检查作品状态并重试。"), 503
    message = f"已删除《{plan['title']['display_title']}》及相关记录。"
    if warnings:
        message += "部分图片暂存文件未能清理。"
    flash(message, "warning" if warnings else "success")
    return jsonify(redirect_url=url_for("media"))


@app.post("/play/<int:file_id>")
def play_media_file(file_id: int):
    source = get_playable_file(get_db(), file_id)
    if source is None:
        abort(404)

    progress = max(int(source.get("position_ms") or 0), 0)
    duration = max(int(source.get("duration_ms") or 0), 0)
    start_position = (
        0 if is_effectively_completed(progress, duration) else progress
    )
    database_path = app.config["DATABASE"]
    playback_session = {"playback_id": None}

    def save_progress(position_ms: int, _duration_ms: int):
        playback_session["playback_id"] = save_library_playback_progress(
            database_path,
            file_id,
            position_ms,
            playback_id=playback_session["playback_id"],
        )

    try:
        kind, _path = player.resolve_player()
    except player.PlayerNotFound as error:
        flash(str(error), "warning")
        return redirect(_referrer_url())
    video_url = media_source.stream_url(source["alist_path"])
    subtitles = []
    if kind in ("mpc-hc", "mpv", "iina", "vlc"):
        try:
            subtitles = media_source.prepare_subtitles(source["alist_path"])
        except Exception:
            app.logger.warning("Failed to prepare external subtitles for file_id=%s", file_id, exc_info=True)
    try:
        player.play_video(
            video_url,
            start_position_ms=start_position,
            progress_callback=save_progress,
            subtitles=subtitles,
        )
    except OSError:
        app.logger.exception("Player launch failed: %s", kind)
        flash(f"无法启动{player.label(kind)}，请在设置 → 播放器中检查程序路径。", "warning")
        return redirect(_referrer_url())
    return "", 204


def _referrer_url() -> str:
    referrer = urlparse(request.referrer or "")
    if referrer.netloc == request.host and referrer.path.startswith("/"):
        return referrer.path + (f"?{referrer.query}" if referrer.query else "")
    return url_for("index")


def _safe_return_url(default_endpoint: str = "title_detail") -> str:
    return_to = request.form.get("return_to", "")
    if return_to.startswith("/") and not return_to.startswith("//"):
        return return_to
    if default_endpoint == "media":
        return url_for("media")
    title_id = request.view_args.get("title_id") if request.view_args else None
    return url_for("title_detail", title_id=title_id) if title_id else url_for("index")


if __name__ == "__main__":
    app.run(debug=True)
