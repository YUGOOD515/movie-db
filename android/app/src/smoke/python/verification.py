"""Offline smoke build only. Both HTTP peers run on the Android device."""
import os
from contextlib import closing
from threading import Thread, Event

import requests
from flask import Flask, Response, abort, request, send_file
from werkzeug.serving import make_server

SAMPLES = {1080: "Test-1080p.mkv", 2160: "Test-2160p.mkv"}
_hold = Event()
_probing = Event()


def configure(root):
    source = Flask("fixture", static_folder=None)
    files = list(SAMPLES.values())
    for name in SAMPLES.values():
        subtitle = (root / name).with_suffix(".zh.srt")
        subtitle.write_text("1\n00:00:00,100 --> 00:02:29,000\nMovieDB · 字幕测试\n", encoding="utf-8")
        files.append(subtitle.name)

    @source.get("/find/<imdb>")
    def find(imdb):
        return {"movie_results": [{"id": int(imdb[-4:])}]}

    @source.get("/movie/<int:height>")
    def detail(height):
        return {"id": height, "title": f"安卓播放测试 · {height}p", "release_date": "2026-01-01",
                "overview": "HEVC Main 10 · HDR10 / PQ · E-AC-3 5.1\n合成测试信号，媒体由设备内的 WebDAV 测试服务提供。"}

    @source.before_request
    def check_auth():
        if request.path.startswith("/dav/"):
            auth = request.authorization
            if not auth or auth.username != "demo" or auth.password != "demo":
                abort(401)

    @source.route("/dav/", methods=["PROPFIND"])
    def listing():
        rows = "".join(
            f"<response><href>/dav/{name}</href><propstat><prop><resourcetype/>"
            f"<getcontentlength>{(root / name).stat().st_size}</getcontentlength>"
            "</prop></propstat></response>" for name in files
        )
        return Response(f'<multistatus xmlns="DAV:">{rows}</multistatus>', 207, mimetype="application/xml")

    @source.get("/dav/<name>")
    def video(name):
        if name not in files:
            abort(404)
        return send_file(root / name, conditional=True)

    @source.route("/resume/", methods=["PROPFIND"])
    def resume_files():
        if not request.authorization or request.authorization.password != "demo":
            abort(401)
        if _hold.is_set() and request.headers.get("Depth") == "1":
            print("MovieDB HOLD scan", flush=True)
            Event().wait(18)
        rows = "".join(
            f"<response><href>/resume/{letter}.mkv</href><propstat><prop><resourcetype/>"
            f"<getcontentlength>{(root / SAMPLES[1080]).stat().st_size}</getcontentlength>"
            "</prop></propstat></response>" for letter in "AB"
        )
        return Response(f'<multistatus xmlns="DAV:">{rows}</multistatus>', 207, mimetype="application/xml")

    @source.get("/resume/<name>")
    def resume_video(name):
        if name not in ("A.mkv", "B.mkv"):
            abort(404)
        if _hold.is_set() and name == "B.mkv":
            _probing.set()
            print("MovieDB HOLD probe", flush=True)
            Event().wait(18)
        return send_file(root / SAMPLES[1080], conditional=True)

    server = make_server("127.0.0.1", 0, source, threaded=True)
    Thread(target=server.serve_forever, daemon=True).start()
    os.environ.update(TMDB_API_ORIGIN=f"http://127.0.0.1:{server.server_port}",
                      TMDB_TOKEN="fixture", DOUBAN_ENABLED="0", MOVIEDB_AUTOSCAN_DISABLED="1")


def run(origin, token):
    from models.database import connect_database
    from queries.title import get_playable_file
    from services import paths, media_source, setup_wizard, media_import
    from guessit import guessit
    from PIL import Image

    def check(condition, message):
        if not condition:
            raise RuntimeError(message)

    db = paths.database_path()
    setup_wizard.ensure_library(db)
    check(guessit("Demo.2026.1080p.mkv")["year"] == 2026, "GuessIt")
    Image.new("RGB", (4, 4)).save(paths.DATA_DIR / "check.jpg")
    check(requests.get(origin + "/", timeout=10).status_code == 403, "本机访问鉴权")
    session = requests.Session()
    session.cookies.set("moviedb", token)
    for route in ("/settings/state", "/manager/tasks", "/manager/discovery"):
        response = session.get(origin + route, timeout=15)
        response.raise_for_status()
        check(isinstance(response.json(), dict), route)
    print("MovieDB CHECK backend OK", flush=True)
    mount = "测试网盘"
    endpoint = origin + "/manager/drives/save"
    payload = {"mount": mount, "kind": "webdav", "config": {
        "url": os.environ["TMDB_API_ORIGIN"] + "/dav", "username": "demo", "password": "invalid"
    }}
    check(session.post(endpoint, json=payload, headers={"Origin": origin}, timeout=15).status_code == 400,
          "WebDAV 应拒绝错误密码")
    payload["config"]["password"] = "demo"
    session.post(endpoint, json=payload, headers={"Origin": origin}, timeout=15).raise_for_status()
    print("MovieDB CHECK WebDAV login OK", flush=True)
    from models import drive_store
    if drive_store.get_drive("恢复测试"):
        drive_store.save_drive("恢复测试", "webdav", recovery_drive(), True)
        media_source.forget("恢复测试")
    names = {row["name"] for row in media_source.list_directory("/" + mount)}
    check(names.issuperset(SAMPLES.values()), "WebDAV 列目录")
    for height, name in SAMPLES.items():
        path = f"/{mount}/{name}"
        item = {"path": path, "title_id": f"tt900{height}"}
        result = media_import.import_media_batch(
            library_database=db, image_root=paths.IMAGE_ROOT, items=[item], link_resolver=media_source.get_file)
        check(not result["failures"], str(result["failures"]))
        with closing(connect_database(db)) as connection:
            row = get_playable_file(connection, result["successes"][0]["file_id"])
        for key, value in {
            "video_height": height, "video_width": height * 16 // 9, "video_codec": "hevc",
            "video_pixel_format": "yuv420p10le", "audio_codec": "eac3", "audio_channels": 6,
            "video_dynamic_range": "HDR10 / PQ", "file_size_bytes": (paths.DATA_DIR.parent / name).stat().st_size,
        }.items():
            check(row[key] == value, f"{key}={row[key]}, expected {value}")
        check(abs(row["duration_ms"] - (150000 if height == 1080 else 24000)) < 100, "片长")
        if height == 2160:
            check(row["bit_rate"] >= 15_000_000, "4K 码率不足")
        stream = media_source.stream_url(path)
        data = requests.get(stream, headers={"Range": "bytes=4096-8191"}, timeout=10)
        with (paths.DATA_DIR.parent / name).open("rb") as file:
            file.seek(4096)
            check(data.status_code == 206 and data.content == file.read(4096), "Range")
        print(f"MovieDB CHECK {height}p WebDAV/probe/SQLite/Range OK, "
              f"bps={row['bit_rate']}, progress={row['position_ms']}", flush=True)
    import json
    import native_library

    catalog = json.loads(native_library.browse("/catalog?type=movie"))
    ids = {item["title_id"] for item in catalog["items"]}
    for height in SAMPLES:
        title = f"tt900{height}"
        check(title in ids, "原生分类")
        detail = json.loads(native_library.browse(f"/title/{title}"))
        check(detail["versions"] and detail["play_url"].startswith("/play/"), "原生详情")
    check(json.loads(native_library.management("/media/sources"))["drives"], "原生片源")
    print("MovieDB CHECK native catalog/detail/sources OK", flush=True)
    return "/"


def recovery_drive():
    return {"url": os.environ["TMDB_API_ORIGIN"] + "/resume", "username": "demo", "password": "demo"}


def interruptible_work():
    """Opt-in emulator exercise. Block one of two probes while a rescan is pending."""
    from models import drive_store, local_store, import_store
    from services import paths, import_jobs, media_discovery, media_source
    from time import monotonic, sleep
    db = paths.database_path()
    if any(row["title_id"] == "tt9001440" for row in import_store.status(db)["jobs"]):
        print("MovieDB 恢复测试已运行，请在新的验证库中复测", flush=True)
        return
    drive_store.save_drive("恢复测试", "webdav", recovery_drive(), True)
    media_source.forget("恢复测试")
    local_store.add_root(db, "/恢复测试")
    media_discovery.start_scan(db, refresh=True)
    limit = monotonic() + 12
    while media_discovery.scan_summary(db)["status"] in ("running", "recognizing") and monotonic() < limit:
        sleep(.1)
    items = [{"path": f"/恢复测试/{letter}.mkv"} for letter in "AB"]
    _hold.set()
    import_jobs.submit(db, paths.IMAGE_ROOT, [{"title_id": "tt9001440", "items": items}])
    # Wait for the read of B before invalidating the in-memory discovery result.
    while not _probing.wait(.1):
        if monotonic() >= limit:
            raise TimeoutError("验证任务未进入探测阶段，请使用新的验证库")
    media_discovery.start_scan(db, refresh=True)
