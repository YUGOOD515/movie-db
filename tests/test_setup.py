"""首次使用引导：重定向、测试连接、保存 .env 与建库。"""

import os
import sqlite3
from contextlib import closing
from pathlib import Path
from unittest.mock import Mock, patch

import pytest
import requests

with patch.dict(os.environ, {"ALIST_AUTOSTART": "0", "MOVIEDB_AUTOSCAN_DISABLED": "1"}):
    import app as movie_app
from models import drive_store
from services import env_file, setup_wizard

HTML = {"Accept": "text/html,application/xhtml+xml,*/*;q=0.8"}
SAME_ORIGIN = {"Origin": "http://localhost"}
MANAGED = ("TMDB_TOKEN", "TMDB_PROXY", "TMDB_API_ORIGIN", "TMDB_IMAGE_ORIGIN",
           "LLM_BASE_URL", "LLM_API_KEY", "LLM_MODEL", "LLM_RPM", "LLM_API", "LLM_CONCURRENCY", "MDBLIST_APIKEY", "FLASK_SECRET_KEY", "FFPROBE_PATH")
TOKEN = "eyJ" + "a" * 120


@pytest.fixture(autouse=True)
def tmdb_state(monkeypatch):
    """TMDB 选线是进程内状态，内置密钥随安装包而定：每个用例从“无内置、按配置选线”开始。"""
    from connectors import tmdb
    monkeypatch.setattr(tmdb, "BUILTIN_TOKEN", "")
    monkeypatch.delenv("TMDB_API_ORIGIN", raising=False)
    monkeypatch.delenv("TMDB_IMAGE_ORIGIN", raising=False)
    tmdb.use_origin(None)
    tmdb.clear_cache()
    yield tmdb
    tmdb.use_origin(None)


@pytest.fixture
def setup_env(tmp_path, monkeypatch):
    for name in MANAGED:
        monkeypatch.delenv(name, raising=False)
    env_path = tmp_path / ".env"
    monkeypatch.setattr(setup_wizard, "ENV_PATH", env_path)
    monkeypatch.setattr(setup_wizard, "ffprobe_status", lambda: {"ok": False, "path": "", "bundled": False, "version": ""})
    database = tmp_path / "library.db"
    previous = {key: movie_app.app.config.get(key) for key in ("DATABASE", "TESTING", "READ_ONLY")}
    movie_app.app.config.update(DATABASE=database, TESTING=True, READ_ONLY=False)
    movie_app.app.config.pop("LIBRARY_READY", None)
    drive_store.save_drive("local", "local", {"root": str(tmp_path)}, True)
    yield {"env": env_path, "db": database, "client": movie_app.app.test_client(), "tmp": tmp_path}
    movie_app.app.config.update(previous)
    movie_app.app.config.pop("LIBRARY_READY", None)
    for name in MANAGED:  # save() 会写入 os.environ
        os.environ.pop(name, None)


def _form(**values):
    return {"TMDB_TOKEN": TOKEN, **values}


def test_first_run_redirects_pages_to_setup(setup_env):
    client = setup_env["client"]
    response = client.get("/", headers=HTML)
    assert response.status_code == 302 and response.headers["Location"].endswith("/setup")
    # 接口请求与静态文件不拦截
    assert client.get("/static/style.css", headers=HTML).status_code == 200
    assert client.get("/manager/discovery", headers={"Accept": "application/json"}).status_code != 302
    page = client.get("/setup", headers=HTML)
    assert page.status_code == 200 and "欢迎" in page.get_data(as_text=True)


def test_setup_renders_drive_type_options(setup_env):
    page = setup_env["client"].get("/setup", headers=HTML)
    text = page.get_data(as_text=True)
    assert page.status_code == 200 and 'id="setup-drive-kind"' in text
    for kind in ("local", "quark", "uc", "aliyun", "baidu", "pan123", "alist"):
        assert f'<option value="{kind}">' in text


def test_setup_reuses_existing_drive_and_resaves_same_mount(setup_env):
    """引导页不做重名拦截：同名再次保存按更新处理；已有网盘时给出“直接使用”入口。"""
    client = setup_env["client"]
    text = client.get("/setup", headers=HTML).get_data(as_text=True)
    assert "使用已添加的网盘继续" in text and "data-drive-use-existing" in text

    movies = setup_env["tmp"] / "movies"
    movies.mkdir()
    for _ in range(2):  # 引导页提交不带 create，重复保存同名应成功
        response = client.post("/manager/drives/save",
                               json={"mount": "local", "kind": "local", "config": {"root": str(movies)}},
                               headers=SAME_ORIGIN)
        assert response.status_code == 200 and response.get_json()["ok"]
    assert drive_store.get_drive("local")["config"]["root"] == str(movies)
    assert [row["mount"] for row in drive_store.list_drives()] == ["local"]
    assert client.post("/setup/save", json=_form(), headers=SAME_ORIGIN).get_json()["ok"]


def test_save_writes_env_creates_library_and_hides_secrets(setup_env):
    client = setup_env["client"]
    response = client.post("/setup/save", json=_form(TMDB_PROXY="http://127.0.0.1:7890"), headers=SAME_ORIGIN)
    assert response.status_code == 200, response.get_json()
    data = response.get_json()
    assert data["ok"] and data["library_created"] and data["next"] == "/"
    assert "secret_key" not in data

    text = setup_env["env"].read_text(encoding="utf-8")
    assert f"TMDB_TOKEN={TOKEN}" in text and "ALIST_PASSWORD" not in text
    assert "TMDB_PROXY=http://127.0.0.1:7890" in text and "FLASK_SECRET_KEY=" in text
    assert "LLM_API_KEY" not in text.replace("# LLM_API_KEY=", "")
    with closing(sqlite3.connect(setup_env["db"])) as db:
        assert db.execute("SELECT name FROM sqlite_master WHERE name='title_basic'").fetchone()

    # 已就绪：不再重定向；状态接口只说明密钥已保存，不回显
    assert client.get("/media", headers=HTML).status_code == 200
    status = client.get("/setup/status").get_json()
    assert status["saved"]["TMDB_TOKEN"] is True and status["library"]["ready"] is True
    assert status["drives"][0]["mount"] == "local" and TOKEN not in str(status)

    # 再次保存时留空密钥 = 保持不变；已有媒体库不会被重建
    again = client.post("/setup/save", json=_form(TMDB_TOKEN="", mdblist_enabled=True,
                                                  MDBLIST_APIKEY="mdb"), headers=SAME_ORIGIN).get_json()
    assert again["ok"] and not again["library_created"]
    text = setup_env["env"].read_text(encoding="utf-8")
    assert "MDBLIST_APIKEY=mdb" in text and text.count("FLASK_SECRET_KEY=") == 1


def test_setup_cloud_needs_no_personal_keys(setup_env, tmdb_state, monkeypatch):
    monkeypatch.setattr(tmdb_state, "using_cloud", lambda: True)
    response = setup_env["client"].post("/setup/save", json={"scan_roots": ["/local/电影"]},
                                        headers=SAME_ORIGIN)
    assert response.get_json()["ok"]
    assert not any(os.environ.get(key) for key in ("TMDB_TOKEN", "MDBLIST_APIKEY", "LLM_API_KEY"))


def test_setup_scan_roots(setup_env):
    from models import local_store
    client = setup_env["client"]
    for invalid in ("/local", ["/local/电影", "/"], ["/local/../其他"], [None]):
        response = client.post("/setup/save", json=_form(scan_roots=invalid), headers=SAME_ORIGIN)
        assert response.status_code == 400
        assert not setup_env["db"].exists()
    assert local_store.list_roots(setup_env["db"]) == []
    paths = ["/local/电影", "/local/电视剧"]
    for invalid in (True, ["/local/其他"], [1]):
        response = client.post("/setup/save", json=_form(scan_roots=paths, auto_import_roots=invalid), headers=SAME_ORIGIN)
        assert response.status_code == 400
        assert local_store.list_roots(setup_env["db"]) == []
    response = client.post("/setup/save", json=_form(scan_roots=paths + paths, auto_import_roots=paths[:1]), headers=SAME_ORIGIN)
    assert response.get_json()["ok"] and response.get_json()["next"] == "/"
    assert local_store.root_modes(setup_env["db"]) == {paths[0]: True, paths[1]: False}


def test_batch_roots_and_persistent_ignored(setup_env):
    from models import local_store
    from services.media_discovery import scan_status
    db = setup_env["db"]
    local_store.add_root(db, "/A/电影/经典")
    local_store.add_root(db, "/A/电影备份")
    def add(paths):
        return setup_env["client"].post("/manager/discovery/roots", headers=SAME_ORIGIN,
                                        json={"paths": paths, "auto_import": True})
    for bad in [[], ["/A/电影", "/B/../越界"], ["/"]]:
        assert add(bad).status_code == 400
    assert "/A/电影/经典" in local_store.list_roots(db)
    assert add(["/A/电影/经典", "/A/电影", "/B/电影"]).status_code == 200
    assert local_store.root_modes(db) == {"/A/电影": True, "/B/电影": True, "/A/电影备份": False}
    local_store.set_ignored(db, "/A/电影/预告", "预告", True)
    assert scan_status(db, prune=False)["ignored"] == [{"path": "/A/电影/预告", "name": "预告", "count": 0}]


def test_root_mode_upgrade_and_explicit_switch(setup_env, monkeypatch):
    from models import local_store
    old_db = setup_env["tmp"] / "legacy.db"
    monkeypatch.setenv("MOVIEDB_LOCAL_DATABASE", str(old_db))
    with closing(sqlite3.connect(old_db)) as db, db:
        db.execute("CREATE TABLE scan_root (path TEXT PRIMARY KEY, added_at REAL NOT NULL)")
        db.execute("INSERT INTO scan_root VALUES ('/local/电影', 1)")
    def update(**fields):
        return setup_env["client"].post("/manager/discovery/roots", json=fields, headers=SAME_ORIGIN)
    path = "/local/电影"
    assert local_store.root_modes(setup_env["db"]) == {path: False}
    assert update(path=path, action="add", auto_import=True).json["auto_import_roots"] == []
    assert update(path=path, action="mode", auto_import="false").status_code == 400
    assert update(path=path, action="mode", auto_import=True).json["auto_import_roots"] == [path]
    assert update(path=path, action="mode", auto_import=False).json["auto_import_roots"] == []
    assert update(path=path, action="remove").json["roots"] == []
    assert update(path=path, action="mode", auto_import=True).status_code == 400


def test_save_validates_required_and_ai_fields(setup_env):
    client = setup_env["client"]
    drive_store.delete_drive("local")
    missing = client.post("/setup/save", json=_form(), headers=SAME_ORIGIN)
    assert missing.status_code == 400 and "至少" in missing.get_json()["message"]
    drive_store.save_drive("local", "local", {"root": str(setup_env["tmp"])}, True)
    # 没有内置密钥的版本（源码运行）仍需要自己的 TMDB 密钥
    no_token = client.post("/setup/save", json=_form(TMDB_TOKEN=""), headers=SAME_ORIGIN)
    assert no_token.status_code == 400 and "TMDB" in no_token.get_json()["message"]
    ai = client.post("/setup/save", json=_form(ai_enabled=True, LLM_BASE_URL="https://x.test/v1"), headers=SAME_ORIGIN)
    assert ai.status_code == 400
    assert not setup_env["env"].exists() and not setup_env["db"].exists()


def test_save_with_builtin_token_needs_no_tmdb_key(setup_env, tmdb_state, monkeypatch):
    monkeypatch.setattr(tmdb_state, "BUILTIN_TOKEN", TOKEN)
    monkeypatch.setenv("LLM_API_KEY", "keep-me")
    tmdb_state.use_origin("https://api.tmdb.org/3")  # 检测时发现主域名连不上
    response = setup_env["client"].post("/setup/save", json=_form(TMDB_TOKEN="", image_proxy=True), headers=SAME_ORIGIN)
    assert response.status_code == 200, response.get_json()
    from dotenv import dotenv_values
    values = dotenv_values(setup_env["env"])
    assert "TMDB_TOKEN" not in values and TOKEN not in setup_env["env"].read_text(encoding="utf-8")
    assert values["TMDB_API_ORIGIN"] == "https://api.tmdb.org/3"
    assert values["TMDB_IMAGE_ORIGIN"] == tmdb_state.WSRV_IMAGE_ORIGIN
    # 引导不再包含 AI 与评分步骤：表单没带开关时不动已有配置
    assert os.environ["LLM_API_KEY"] == "keep-me"


def test_setup_rejects_cross_site_and_tunnel_requests(setup_env):
    client = setup_env["client"]
    assert client.post("/setup/save", json=_form(), headers={"Origin": "https://evil.test"}).status_code == 403
    assert client.post("/setup/save", json=_form()).status_code == 403
    tunneled = client.post("/setup/test/tmdb", json=_form(), headers={**SAME_ORIGIN, "Cf-Connecting-Ip": "1.2.3.4"})
    assert tunneled.status_code == 403
    assert client.get("/setup/status", headers={"Cf-Connecting-Ip": "1.2.3.4"}).status_code == 403
    assert not setup_env["env"].exists()


def test_read_only_snapshot_has_no_setup(setup_env):
    movie_app.app.config["READ_ONLY"] = True
    client = setup_env["client"]
    assert client.get("/setup", headers=HTML).status_code in (404, 503)
    assert client.post("/setup/save", json=_form(), headers=SAME_ORIGIN).status_code in (404, 503)


def test_existing_invalid_database_is_not_overwritten(setup_env):
    setup_env["db"].write_bytes(b"not a database")
    response = setup_env["client"].post("/setup/save", json=_form(), headers=SAME_ORIGIN)
    assert response.status_code == 400 and "备份" in response.get_json()["message"]
    assert setup_env["db"].read_bytes() == b"not a database"


def test_env_file_update_keeps_comments_and_order(tmp_path):
    path = tmp_path / ".env"
    path.write_text("# 注释\nA=1\nB=2\n# 说明\nB=3\nC=old\n", encoding="utf-8")
    env_file.update(path, {"B": "new value", "C": None, "D": "x#y"})
    assert path.read_text(encoding="utf-8") == "# 注释\nA=1\nB='new value'\n# 说明\n\nD='x#y'\n"
    from dotenv import dotenv_values
    assert dotenv_values(path) == {"A": "1", "B": "new value", "D": "x#y"}


def test_env_file_quotes_round_trip(tmp_path):
    from dotenv import dotenv_values
    path = tmp_path / ".env"
    values = {"S": "a'b\"c", "T": "with space", "U": "back\\slash"}
    env_file.update(path, values)
    assert dotenv_values(path) == values


def _response(status=200, payload=None):
    response = Mock(status_code=status)
    response.json.return_value = payload if payload is not None else {}
    return response


def test_local_drive_is_ready_for_scanning(setup_env):
    from services import media_source
    (setup_env["tmp"] / "movie.mkv").write_bytes(b"video")
    assert media_source.list_directory("/")[0]["name"] == "local"
    entries = media_source.list_directory("/local")
    assert ("movie.mkv", False) in [(entry["name"], entry["is_dir"]) for entry in entries]


def _image(status=200, kind="image/jpeg"):
    response = _response(status)
    response.headers = {"Content-Type": kind}
    return response


def test_tmdb_check(setup_env):
    v3 = "0123456789abcdef0123456789abcdef"
    with patch.object(requests, "get", return_value=_response(401)) as get:
        result = setup_wizard.test_tmdb({"TMDB_TOKEN": v3})
    assert not result["ok"] and "无效" in result["message"]
    # 32 位 API Key 按 v3 方式放在查询参数里，不发 Bearer
    assert get.call_args.kwargs["params"] == {"api_key": v3} and "Authorization" not in get.call_args.kwargs["headers"]
    with patch.object(requests, "get", side_effect=requests.ConnectTimeout()) as get:
        result = setup_wizard.test_tmdb({"TMDB_TOKEN": TOKEN})
        assert result["network"] and "代理" in result["message"]
        # 两个官方域名都试过
        assert [call.args[0] for call in get.call_args_list] == [
            "https://api.themoviedb.org/3/authentication", "https://api.tmdb.org/3/authentication"]
    with patch.object(requests, "get", side_effect=[_response(200), _response(200, {}), _response(200, {})]) as get:
        result = setup_wizard.test_tmdb({"TMDB_TOKEN": TOKEN, "TMDB_PROXY": "http://127.0.0.1:7890"})
        assert result["ok"] and result["source"] == "user" and result["image_ok"]
        assert get.call_args.kwargs["proxies"]["https"] == "http://127.0.0.1:7890"
        assert get.call_args_list[0].kwargs["headers"]["Authorization"] == f"Bearer {TOKEN}"


def test_tmdb_check_without_key_uses_builtin_or_asks(setup_env, tmdb_state, monkeypatch):
    result = setup_wizard.test_tmdb({})
    assert not result["ok"] and result["need_token"]
    monkeypatch.setattr(tmdb_state, "BUILTIN_TOKEN", TOKEN)
    with patch.object(requests, "get", return_value=_response(401)):
        result = setup_wizard.test_tmdb({})
    assert result["need_token"] and "内置" in result["message"]


def test_tmdb_check_falls_back_to_alternate_domain(setup_env, tmdb_state, monkeypatch):
    monkeypatch.setattr(tmdb_state, "BUILTIN_TOKEN", TOKEN)
    trending = {"results": [{"poster_path": "/AbCdEf1.jpg"}]}
    with patch.object(requests, "get", side_effect=[requests.ConnectionError(), _response(200), _response(200, trending),
                                                    _image(200, "text/html")]):
        result = setup_wizard.test_tmdb({"image_proxy": False})
    assert result["ok"] and result["source"] == "builtin" and result["origin"] == "https://api.tmdb.org/3"
    assert tmdb_state.api_origin() == "https://api.tmdb.org/3"
    # 图片加载失败：提示开启公共图片加速
    assert result["image_ok"] is False and result["warnings"]
    with patch.object(requests, "get", side_effect=[_response(200), _response(200, trending), _image()]) as get:
        result = setup_wizard.test_tmdb({"image_proxy": True})
    assert result["image_ok"] and get.call_args.args[0].startswith("https://wsrv.nl/?url=https://image.tmdb.org/t/p/w185/")


def test_tmdb_check_returns_trending_posters_for_onboarding(setup_env):
    trending = {"results": [{"poster_path": "/AbCdEf1.jpg"}, {"poster_path": None}, {"poster_path": "/../bad.jpg"},
                            {"poster_path": "/AbCdEf1.jpg"}, {"poster_path": "/XyZ_-99.png"}]}
    with patch.object(requests, "get", side_effect=[_response(200), _response(200, trending), _response(200, {}), _image()]) as get:
        result = setup_wizard.test_tmdb({"TMDB_TOKEN": TOKEN, "with_posters": True})
    assert result["ok"] and result["posters"] == ["AbCdEf1.jpg", "XyZ_-99.png"]
    assert get.call_args_list[1].args[0].endswith("/trending/all/week")
    with patch.object(requests, "get", return_value=_response(200)):
        assert "posters" not in setup_wizard.test_tmdb({"TMDB_TOKEN": TOKEN})


def test_tmdb_auth_and_domain_fallback(tmdb_state, monkeypatch):
    v3 = "0123456789abcdef0123456789abcdef"
    assert tmdb_state.auth(v3) == ({}, {"api_key": v3})
    assert tmdb_state.auth(TOKEN) == ({"Authorization": f"Bearer {TOKEN}"}, {})
    monkeypatch.setattr(tmdb_state.throttle, "call", lambda service, send, **kwargs: send())
    session = Mock()
    session.get.side_effect = [requests.ConnectionError(), _response(200, {"id": 1})]
    assert tmdb_state._get(session, "/movie/1", {}) == {"id": 1}
    assert session.get.call_args.args[0] == "https://api.tmdb.org/3/movie/1"
    assert tmdb_state.api_origin() == "https://api.tmdb.org/3"
    # 域名回退后继续复用响应缓存，不再请求；调用方修改结果也不会污染缓存。
    tmdb_state._get(session, "/movie/1", {})["id"] = 99
    assert tmdb_state._get(session, "/movie/1", {}) == {"id": 1}
    assert session.get.call_count == 2
    # 自定义镜像不切换，直接报错
    monkeypatch.setenv("TMDB_API_ORIGIN", "https://tmdb.mirror.test/3")
    session.get.side_effect = requests.ConnectionError()
    with pytest.raises(requests.ConnectionError):
        tmdb_state._get(session, "/movie/1", {})


def test_tmdb_builtin_token_is_fallback_and_images_skip_key(tmdb_state, monkeypatch, tmp_path):
    monkeypatch.delenv("TMDB_TOKEN", raising=False)
    monkeypatch.setattr(tmdb_state.paths, "ENV_PATH", tmp_path / ".env")
    assert tmdb_state.token_source() == ""
    with pytest.raises(RuntimeError):
        tmdb_state._session()
    v3 = "0123456789abcdef0123456789abcdef"
    monkeypatch.setattr(tmdb_state, "BUILTIN_TOKEN", v3)
    assert tmdb_state.token_source() == "builtin"
    session = tmdb_state._session()
    assert session.params == {"api_key": v3} and "Authorization" not in session.headers
    monkeypatch.setenv("TMDB_TOKEN", TOKEN)
    assert tmdb_state.token_source() == "user" and tmdb_state._session().headers["Authorization"] == f"Bearer {TOKEN}"

    # 图片可能来自第三方 CDN：下载时去掉密钥
    response = Mock(status_code=200, headers={"Content-Type": "image/jpeg"})
    response.__enter__ = Mock(return_value=response)
    response.__exit__ = Mock(return_value=False)
    response.iter_content.return_value = [b"jpeg"]
    session = Mock()
    session.get.return_value = response
    tmdb_state._download_image(session, "https://wsrv.nl/?url=https://image.tmdb.org/t/p/w185/a.jpg", tmp_path / "a.jpg")
    assert (tmp_path / "a.jpg").read_bytes() == b"jpeg"
    assert session.get.call_args.kwargs["headers"] == {"Authorization": None}
    assert session.get.call_args.kwargs["params"] == {"api_key": None}


def test_builtin_token_written_only_when_secret_present(tmp_path, monkeypatch):
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "packaging"))
    import build_windows

    monkeypatch.delenv("TMDB_BUILTIN_TOKEN", raising=False)
    assert build_windows.write_builtin_token(tmp_path) == 0
    assert not (tmp_path / "connectors" / "tmdb_builtin.py").exists()
    (tmp_path / "connectors").mkdir()
    monkeypatch.setenv("TMDB_BUILTIN_TOKEN", " abc'\"def ")
    assert build_windows.write_builtin_token(tmp_path) == 1
    namespace: dict = {}
    exec((tmp_path / "connectors" / "tmdb_builtin.py").read_text(encoding="utf-8"), namespace)
    assert namespace["TOKEN"] == "abc'\"def"


def test_android_builtin_priority_and_reset(tmp_path, monkeypatch):
    from android import build_builtin

    monkeypatch.setattr(build_builtin, "SETTINGS", tmp_path / "local.properties")
    monkeypatch.setenv("TMDB_TOKEN", "personal")
    output = tmp_path / "build"
    module = output / "connectors/tmdb_builtin.py"
    desktop = tmp_path / "tmdb_builtin.py"
    desktop.write_text('TOKEN = "desktop"\nraise RuntimeError()\n', encoding="utf-8")
    properties = tmp_path / "local.properties"
    escaped_path = desktop.as_posix().replace(":", r"\:")
    properties.write_text(f"moviedb.tmdbBuiltinModule={escaped_path}\n", encoding="utf-8")
    monkeypatch.setenv("TMDB_BUILTIN_TOKEN", "distribution")
    build_builtin.main(output)
    assert "distribution" in module.read_text(encoding="utf-8")
    monkeypatch.delenv("TMDB_BUILTIN_TOKEN")
    build_builtin.main(output)
    assert "desktop" in module.read_text(encoding="utf-8")
    monkeypatch.delenv("TMDB_BUILTIN_TOKEN")
    properties.write_text("", encoding="utf-8")
    build_builtin.main(output)
    assert module.read_text(encoding="utf-8").strip() == 'TOKEN = ""'


def test_zhipu_disables_thinking(monkeypatch):
    from connectors import llm
    for name in ("LLM_THINKING", "LLM_API"):
        monkeypatch.delenv(name, raising=False)
    settings = llm._settings({"LLM_BASE_URL": "https://open.bigmodel.cn/api/paas/v4", "LLM_MODEL": "glm-4.7-flash"})
    assert settings["provider"] == "zhipu" and settings["api"] == "chat"
    assert llm._chat_body(settings, "s", "u", None)["thinking"] == {"type": "disabled"}
    generic = llm._settings({"LLM_BASE_URL": "https://api.siliconflow.cn/v1", "LLM_MODEL": "m"})
    assert "thinking" not in llm._chat_body(generic, "s", "u", None)


def test_tmdb_session_uses_proxy_only_when_configured(monkeypatch):
    from connectors import tmdb
    monkeypatch.setenv("TMDB_TOKEN", TOKEN)
    monkeypatch.delenv("TMDB_PROXY", raising=False)
    assert not tmdb._session().proxies
    monkeypatch.setenv("TMDB_PROXY", "http://127.0.0.1:7890")
    assert tmdb._session().proxies["https"] == "http://127.0.0.1:7890"


def test_llm_check_flags_unknown_model(setup_env):
    payload = {"data": [{"id": "glm-4-flash"}, {"id": "glm-4-plus"}]}
    form = {"LLM_BASE_URL": "https://open.bigmodel.cn/api/paas/v4", "LLM_API_KEY": "k", "LLM_MODEL": "glm-4-flash"}
    answer = {"choices": [{"message": {"content": '{"ok": true}'}}], "usage": {"prompt_tokens": 20, "completion_tokens": 5}}
    with patch.object(requests, "get", return_value=_response(200, payload)), \
         patch.object(requests, "post", return_value=_response(200, answer)) as post:
        result = setup_wizard.test_llm(form)
        assert result["ok"] and not result["warnings"]
        assert result["details"][0].startswith("Chat Completions")
        assert post.call_args.args[0] == "https://open.bigmodel.cn/api/paas/v4/chat/completions"
        assert setup_wizard.test_llm({**form, "LLM_MODEL": "GLM-4"})["warnings"]
    with patch.object(requests, "get", return_value=_response(401)):
        assert not setup_wizard.test_llm(form)["ok"]


def test_llm_check_deepseek_uses_responses_without_thinking(setup_env):
    form = {"LLM_BASE_URL": "https://api.deepseek.com/v1", "LLM_API_KEY": "k", "LLM_MODEL": "deepseek-flash"}
    answer = {"status": "completed", "output_text": '{"ok": true}', "usage": {"input_tokens": 20, "output_tokens": 5}}
    with patch.object(requests, "get", return_value=_response(200, {"data": [{"id": "deepseek-flash"}]})), \
         patch.object(requests, "post", return_value=_response(200, answer)) as post:
        result = setup_wizard.test_llm(form)
    assert result["ok"] and "已关闭思考模式，按并发限流" in result["details"]
    assert post.call_args.args[0] == "https://api.deepseek.com/responses"
    body = post.call_args.kwargs["json"]
    assert body["reasoning"] == {"effort": "none"} and body["text"] == {"format": {"type": "json_object"}}
    with patch.object(requests, "get", return_value=_response(200, {"data": []})), \
         patch.object(requests, "post", return_value=_response(402, {"error": {"message": "Insufficient Balance"}})):
        result = setup_wizard.test_llm(form)
    assert not result["ok"] and "余额不足" in result["message"]


@pytest.mark.parametrize("api,thinking,endpoint,effort", [
    ("responses", "high", "/responses", "high"),
    ("", "", "/responses", "none"),
    ("chat", "", "/chat/completions", "none"),
])
def test_llm_check_uses_unsaved_protocol_and_thinking(setup_env, monkeypatch, api, thinking, endpoint, effort):
    monkeypatch.setenv("LLM_API", "chat" if api != "chat" else "responses")
    monkeypatch.setenv("LLM_THINKING", "max")
    form = {"LLM_BASE_URL": "https://api.deepseek.com", "LLM_API_KEY": "k",
            "LLM_MODEL": "test", "LLM_API": api, "LLM_THINKING": thinking}
    answer = {"output_text": '{"ok": true}', "choices": [{"message": {"content": '{"ok": true}'}}]}
    with patch.object(requests, "get", return_value=_response(200, {"data": []})), \
         patch.object(requests, "post", return_value=_response(200, answer)) as post:
        result = setup_wizard.test_llm(form)
    assert result["ok"]
    assert post.call_args.args[0].endswith(endpoint)
    body = post.call_args.kwargs["json"]
    if endpoint == "/responses":
        assert body["reasoning"]["effort"] == effort
        if effort != "none":
            assert "max_output_tokens" not in body
    else:
        assert body["thinking"] == {"type": "disabled"}
    assert os.environ["LLM_THINKING"] == "max"


def test_unknown_test_service(setup_env):
    response = setup_env["client"].post("/setup/test/nope", json={}, headers=SAME_ORIGIN)
    assert response.get_json() == {"ok": False, "message": "未知的测试项。"}


def test_desktop_launcher_helpers(tmp_path):
    import socket
    import desktop

    icon = desktop.make_icon(64)
    assert icon.size == (64, 64) and icon.getpixel((32, 32))[3] == 255
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        free_port = probe.getsockname()[1]
    assert desktop._running_instance(f"http://127.0.0.1:{free_port}") is None


def test_uninstall_list_keeps_user_data(tmp_path):
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "packaging"))
    import build_windows

    app = tmp_path / "app"
    (app / "services").mkdir(parents=True)
    (app / "app.py").write_text("")
    (app / "services" / "x.py").write_text("")
    text = build_windows.write_uninstall_list(app, tmp_path / "list.nsh").read_text(encoding="utf-8")
    assert 'Delete "$INSTDIR\\app\\services\\x.py"' in text and 'RMDir "$INSTDIR\\app\\services"' in text
    assert "/r \"$INSTDIR\\app\\services\"" not in text and "library.db" not in text


def test_setup_drive_picker_groups_brands_with_qr_first(setup_env):
    """网盘网格中同一家的扫码与 Cookie 合成一项，影视资料按需加入进度。"""
    text = setup_env["client"].get("/setup", headers=HTML).get_data(as_text=True)
    order = [text.index(f'data-brand="{brand}"') for brand in ("quark", "baidu", "aliyun", "local", "alist")]
    assert order == sorted(order)
    assert 'data-kinds="quark_tv quark"' in text and 'data-alt-label="改用 Cookie 登录"' in text
    assert 'data-drive-fields="quark_tv" data-login="qr"' in text and "使用夸克 App 扫码确认" in text
    assert text.count("data-progress-step=") == 4
    assert 'data-progress-step="tmdb" hidden' in text
    for step in ("welcome", "drive", "tmdb", "folders"):
        assert f'data-progress-step="{step}"' in text
    for step in ("ai", "mdblist", "finale"):
        assert f'data-scene="{step}"' not in text
    assert "data-qr-ring" in text and "data-methods" in text and "data-setup-dialog" not in text
    assert 'name="MDBLIST_APIKEY"' in text and 'name="TMDB_TOKEN"' in text
    assert "setup-folders.js" in text and "data-tray" in text and "data-scan" in text
    assert "ai-presets.js" not in text


def test_setup_metadata_source_shared_by_clients(setup_env, tmdb_state, monkeypatch):
    import json
    from android.app.src.main.python import native_library
    from services import cloud_account

    def check(source):
        assert setup_env["client"].get("/setup/status").get_json()["metadata_source"] == source
        assert json.loads(native_library.management("/setup"))["metadata_source"] == source

    check("")
    tmdb_state.BUILTIN_TOKEN = "builtin"
    check("builtin")
    with patch.object(cloud_account, "status", return_value={"active_channels": {"tmdb": True}}):
        check("cloud")
        monkeypatch.setenv("TMDB_PROXY", "http://localhost:1234")
        check("builtin")
        monkeypatch.setenv("TMDB_TOKEN", TOKEN)
        check("user")


def test_onboarding_keeps_optional_service_settings(setup_env, monkeypatch):
    monkeypatch.setenv("LLM_API_KEY", "existing")
    monkeypatch.setenv("MDBLIST_APIKEY", "existing")
    client = setup_env["client"]
    with patch("connectors.tmdb.using_cloud", return_value=True):
        assert client.post("/setup/save", json={"TMDB_PROXY": "http://localhost:1234"}, headers=SAME_ORIGIN).status_code == 400
        assert client.post("/setup/save", json={}, headers=SAME_ORIGIN).get_json()["next"] == "/"
    assert os.environ["LLM_API_KEY"] == os.environ["MDBLIST_APIKEY"] == "existing"
    assert client.get("/", headers=HTML).status_code == 200


def test_android_setup_groups_alternate_logins(setup_env):
    import json
    from android.app.src.main.python import native_library

    types = {item["kind"]: item for item in json.loads(native_library.management("/setup"))["types"]}
    for primary, other in (("quark_tv", "quark"), ("uc_tv", "uc"), ("pan123_web", "pan123")):
        assert other not in types
        assert types[primary]["alternate"]["kind"] == other
        assert types[primary]["alternate_label"]
    for primary in ("quark_tv", "uc_tv"):
        assert types[primary]["alternate_label"] == "Cookie 登录"
        assert any(field["name"] == "cookie" and field["kind"] == "secret"
                   for field in types[primary]["alternate"]["fields"])
        assert any(field["name"] == "refresh_token" for field in types[primary]["fields"])


def test_build_drive_picker_hides_brands_whose_default_kind_is_unavailable():
    from viewmodels.setup import build_drive_picker

    types = [{"kind": kind, "creatable": kind != "alist"} for kind in ("quark_tv", "quark", "baidu", "alist")]
    brands = build_drive_picker(types, {"baidu"})
    assert [brand["id"] for brand in brands] == ["quark", "baidu"]
    assert brands[0]["alt"] == "改用 Cookie 登录" and brands[0]["logo"] == ""
    assert brands[1]["logo"] == "icons/drives/baidu.svg" and brands[1]["alt"] == ""


def test_pick_model_prefers_latest_matching_version():
    presets = {preset["id"]: preset for preset in setup_wizard.LLM_PRESETS}
    names = ["glm-4.5-flash", "glm-4.7-flash", "glm-5-flash", "glm-5-air", "glm-5.1-flashx"]
    assert setup_wizard.pick_model(presets["zhipu"], names) == "glm-5-flash"
    assert setup_wizard.pick_model(presets["zhipu"], []) == "glm-4.7-flash"
    assert setup_wizard.pick_model(presets["openai"], ["gpt-5-mini", "gpt-5.4-mini", "gpt-5.4-mini-2026-03-01"]) == "gpt-5.4-mini"
    # DeepSeek 固定 deepseek-flash；OpenRouter 没有免费 DeepSeek 时退到最新的免费 Gemma
    assert setup_wizard.pick_model(presets["deepseek"], ["deepseek-chat", "deepseek-v4-pro"]) == "deepseek-flash"
    assert setup_wizard.pick_model(presets["openrouter"], ["google/gemma-3-27b-it:free", "google/gemma-4-31b-it:free", "openai/gpt-5-mini"]) == "google/gemma-4-31b-it:free"


def test_llm_models_lists_models_and_falls_back_without_list(setup_env, monkeypatch):
    from connectors import llm

    client = setup_env["client"]
    form = {"LLM_BASE_URL": "https://open.bigmodel.cn/api/paas/v4", "LLM_API_KEY": "k"}
    monkeypatch.setattr(llm, "list_models", lambda base, key: ["glm-4.7-flash", "glm-5-flash"])
    data = client.post("/setup/test/llm-models", json=form, headers=SAME_ORIGIN).get_json()
    assert data == {"ok": True, "models": ["glm-4.7-flash", "glm-5-flash"], "default": "glm-5-flash"}

    def denied(base, key):
        raise llm.LlmError("API Key 无效或没有权限。", status=401, fatal=True)

    monkeypatch.setattr(llm, "list_models", denied)
    data = client.post("/settings/test/llm-models", json=form, headers=SAME_ORIGIN).get_json()
    assert data["ok"] is False and data["default"] == "glm-4.7-flash" and "API Key" in data["message"]


def test_list_models_strips_gemini_prefix(monkeypatch):
    from connectors import llm

    response = Mock(status_code=200)
    response.json.return_value = {"data": [{"id": "models/gemini-3.8-flash"}, {"id": "models/gemini-2.5-flash"}, {"id": ""}]}
    calls = []
    monkeypatch.setattr(llm.requests, "get", lambda url, headers, timeout: calls.append((url, headers)) or response)
    assert llm.list_models("https://generativelanguage.googleapis.com/v1beta/openai", "k") == ["gemini-2.5-flash", "gemini-3.8-flash"]
    assert calls == [("https://generativelanguage.googleapis.com/v1beta/openai/models", {"Authorization": "Bearer k"})]
