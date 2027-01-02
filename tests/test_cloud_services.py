"""云账号会话、三大 Connector 云模式/BYOK 优先级、在线海报与隐私遥测单元测试。"""

from __future__ import annotations

import json
import sqlite3
import time
from pathlib import Path
from unittest.mock import MagicMock

import pytest
import requests

from connectors import cloud_http, llm, mdblist, throttle, tmdb
from connectors.throttle import _policies as production_policies
from models import api_usage, library, local_store
from services import cloud_account, setup_wizard, telemetry


def _fake_response(status_code: int = 200, json_data=None, content: bytes = b"", headers: dict | None = None):
    resp = MagicMock(spec=requests.Response)
    resp.status_code = status_code
    resp.headers = dict(headers or {})
    if json_data is not None:
        resp.json.return_value = json_data
        resp.text = json.dumps(json_data, ensure_ascii=False)
        resp.headers.setdefault("Content-Type", "application/json")
    else:
        resp.text = content.decode("utf-8", errors="replace")
        resp.content = content
        resp.iter_content.return_value = [content]
    resp.__enter__.return_value = resp
    resp.__exit__.return_value = False

    def raise_for_status():
        if status_code >= 400:
            raise requests.HTTPError(f"HTTP {status_code}", response=resp)

    resp.raise_for_status.side_effect = raise_for_status
    return resp


@pytest.fixture()
def isolated_cloud(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    lib_db = tmp_path / "library.db"
    setup_wizard.ensure_library(lib_db)
    monkeypatch.setenv("MOVIEDB_DATABASE", str(lib_db))
    monkeypatch.setenv("MOVIEDB_LOCAL_DATABASE", str(tmp_path / "local.db"))
    monkeypatch.setattr(mdblist, "ENV_PATH", tmp_path / ".env")
    monkeypatch.setattr(tmdb.paths, "ENV_PATH", tmp_path / ".env")
    monkeypatch.setenv("MOVIEDB_CLOUD_GATEWAY_URL", "https://cloud.example.test")
    monkeypatch.setenv("MOVIEDB_CLOUD_PORTAL_URL", "https://portal.example.test")
    for var in (
        "TMDB_TOKEN", "TMDB_PROXY", "TMDB_API_ORIGIN", "TMDB_IMAGE_ORIGIN",
        "LLM_BASE_URL", "LLM_API_KEY", "LLM_MODEL", "MDBLIST_APIKEY",
        "MOVIEDB_CLOUD_DISABLED", "MOVIEDB_CLOUD_AI_DISABLED", "MOVIEDB_CLOUD_TMDB_DISABLED",
        "MOVIEDB_TELEMETRY",
    ):
        monkeypatch.delenv(var, raising=False)
    monkeypatch.setattr(tmdb, "BUILTIN_TOKEN", "")
    local_store.reset()
    throttle.reset()
    tmdb.clear_cache()
    tmdb.use_origin(None)
    cloud_account.reset()
    cloud_account.configure(lib_db)
    telemetry.reset()
    yield lib_db, tmp_path
    cloud_account.reset()
    telemetry.reset()
    tmdb.clear_cache()
    throttle.reset()


def _seed_session(lib_db: Path, *, plus: bool = False, remaining: int = 50):
    now = time.time()
    account = {
        "wb_uid": "wb_user_1",
        "display_name": "测试用户",
        "tier": "plus" if plus else "free",
        "active_plus": plus,
        "expires_at": (now + 86400 * 30) if plus else None,
        "quota": {
            "mode": "monthly" if plus else "trial",
            "ym": "2026-12",
            "limit": 500 if plus else 50,
            "used": (500 if plus else 50) - remaining,
            "bonus": 0,
            "remaining": remaining,
        },
        "features": {
            "tmdb_proxy": True,
            "tmdb_high_speed": plus,
            "llm_cloud": remaining > 0,
            "mdblist_cloud": plus,
            "remote_artwork": plus,
        },
    }
    local_store.save_cloud_session(
        lib_db,
        gateway_url="https://cloud.example.test",
        device_id="dev_001",
        device_token="mdb_secret_device_token_1234567890",
        account=account,
        synced_at=now,
    )
    cloud_account.reset()
    cloud_account.configure(lib_db)
    return account


@pytest.mark.parametrize("plus, rate, devices", [(False, 1, 2), (True, 5, 10)])
def test_cloud_tier_after_legacy_quota_exhausted(isolated_cloud, monkeypatch, plus, rate, devices):
    from services import recognition

    database, _ = isolated_cloud
    _seed_session(database, plus=plus, remaining=0)
    status = cloud_account.status()
    assert status["account"]["max_devices"] == devices
    assert status["account"]["features"]["llm_cloud"]
    assert status["active_channels"]["remote_artwork"] == plus
    assert recognition._auto_repair_enabled() == plus
    # 全局 fast_throttle 会将运行时 limiter 换成不限速版本。
    policies = production_policies()
    assert policies["llm"].rate == rate
    assert policies["tmdb"].rate == 4 * rate
    assert policies["tmdb-cloud-image"].rate == (20 if plus else 5)
    monkeypatch.setenv("LLM_API_KEY", "test-key")
    monkeypatch.setenv("LLM_MODEL", "test-model")
    assert recognition._auto_repair_enabled()


def test_android_return_is_one_time_and_survives_restart(isolated_cloud, monkeypatch):
    import app as movie_app

    database, _ = isolated_cloud
    monkeypatch.setitem(movie_app.app.config, "DATABASE", database)
    monkeypatch.setitem(movie_app.app.config, "READ_ONLY", False)
    client = movie_app.app.test_client()
    exchange = MagicMock(return_value={"signed_in": True})
    monkeypatch.setattr(cloud_account, "exchange_code", exchange)

    def post(path, **payload):
        return client.post("/cloud/login/" + path, json=payload, headers={"Origin": "http://localhost"})

    def start():
        return post("start", callback="moviedb://cloud-auth").get_json()["state"]

    def finish(state, code="A7K9M2PX"):
        return post("finish", code=code, state=state)

    assert post("start", callback="moviedb://other").status_code == 400
    stale, current = start(), start()
    cloud_account.reset()
    for invalid in ("", stale, "bad", post("start").get_json()["state"]):
        assert finish(invalid).get_json()["code"] == "invalid_state"
    assert finish(current, "short").get_json()["code"] == "invalid_code"
    exchange.assert_not_called()
    assert finish(current).get_json()["cloud"]["signed_in"]
    assert finish(current).get_json()["code"] == "invalid_state"
    cancelled = start()
    cloud_account.logout(database)
    assert finish(cancelled).get_json()["code"] == "invalid_state"
    expired = start()
    now = time.time()
    monkeypatch.setattr(time, "time", lambda: now + cloud_account.PAIR_STATE_TTL_SECONDS + 1)
    assert finish(expired).get_json()["code"] == "invalid_state"
    exchange.assert_called_once()


def test_android_resume_private_and_single_use(isolated_cloud, monkeypatch):
    import hashlib
    import app as movie_app

    database, _ = isolated_cloud
    monkeypatch.setitem(movie_app.app.config, "DATABASE", database)
    monkeypatch.setitem(movie_app.app.config, "READ_ONLY", False)
    client = movie_app.app.test_client()

    def resume():
        return client.post("/cloud/login/resume", json={}, headers={"Origin": "http://localhost"})

    monkeypatch.setitem(movie_app.app.config, "ANDROID_APP", False)
    assert resume().status_code == 404
    monkeypatch.setitem(movie_app.app.config, "ANDROID_APP", True)
    assert client.post("/cloud/login/resume", json={}).status_code == 403
    send = MagicMock(side_effect=[
        _fake_response(202, {"pending": True}),
        requests.ConnectTimeout(),
        _fake_response(200, {"device_id": "android", "device_token": "mdb_private", "account": {"wb_uid": "alice"}}),
    ])
    monkeypatch.setattr(cloud_account.cloud_http, "post", send)
    assert not resume().get_json()["completed"]
    started = cloud_account.begin_login(cloud_account.ANDROID_CALLBACK, database=database)
    cloud_account.reset()
    cloud_account.configure(database)
    assert not resume().get_json()["completed"]
    call = send.call_args
    assert call.args[0].endswith("/v1/auth/device-resume")
    assert not call.kwargs["allow_redirects"]
    verifier = call.kwargs["json"]["verifier"]
    assert verifier not in str(started)
    assert hashlib.sha256(verifier.encode()).hexdigest() == started["state"]
    assert resume().status_code == 502
    assert resume().get_json() == {"ok": True, "completed": True}
    assert cloud_account.status(database)["account"]["wb_uid"] == "alice"
    assert not resume().get_json()["completed"]
    assert send.call_count == 3


def test_android_resume_skips_stale_and_cancelled_requests(isolated_cloud, monkeypatch):
    database, _ = isolated_cloud
    send = MagicMock(return_value=_fake_response(409, {"code": "device_limit_reached", "message": "设备已满"}))
    monkeypatch.setattr(cloud_account.cloud_http, "post", send)
    cloud_account.begin_login(cloud_account.ANDROID_CALLBACK, database=database)
    cloud_account.logout(database)
    assert cloud_account.resume_android_login(database) is None
    cloud_account.begin_login(cloud_account.ANDROID_CALLBACK, database=database)
    now = time.time()
    monkeypatch.setattr(time, "time", lambda: now + 601)
    assert cloud_account.resume_android_login(database) is None
    send.assert_not_called()
    cloud_account.begin_login(cloud_account.ANDROID_CALLBACK, database=database)
    with pytest.raises(cloud_account.CloudError, match="设备已满"):
        cloud_account.resume_android_login(database)
    assert cloud_account.resume_android_login(database) is None
    send.assert_called_once()


def test_cloud_login_state_redeem_offline_and_logout(isolated_cloud, monkeypatch):
    lib_db, _ = isolated_cloud
    started = cloud_account.begin_login("http://127.0.0.1:5000/cloud/callback")
    assert "mode=bind" in started["login_url"]
    assert "pair_state=" in started["login_url"]

    # 错误 state 必须拒绝
    with pytest.raises(cloud_account.CloudError):
        cloud_account.finish_callback("A7K9M2PX", "bad-state")

    def fake_post(url, json=None, headers=None, timeout=None):
        if url.endswith("/v1/auth/device-exchange"):
            assert json["code"] == "A7K9M2PX"
            return _fake_response(200, {
                "ok": True,
                "device_id": "dev_abc",
                "device_token": "mdb_tok_9999999999999999",
                "account": {
                    "wb_uid": "wb_42",
                    "display_name": "内测甲",
                    "tier": "free",
                    "active_plus": False,
                    "quota": {"limit": 50, "used": 0, "bonus": 0, "remaining": 50},
                    "features": {"tmdb_proxy": True, "llm_cloud": True, "mdblist_cloud": False, "remote_artwork": False},
                },
            })
        if url.endswith("/v1/account/redeem"):
            assert headers["Authorization"] == "Bearer mdb_tok_9999999999999999"
            return _fake_response(200, {
                "ok": True,
                "applied": {"code": "MDB-TEST-0001", "tier": "plus", "duration_days": 90, "ai_bonus": 0},
                "account": {
                    "wb_uid": "wb_42",
                    "display_name": "内测甲",
                    "tier": "plus",
                    "active_plus": True,
                    "expires_at": time.time() + 90 * 86400,
                    "quota": {"limit": 500, "used": 0, "bonus": 0, "remaining": 500},
                    "features": {"tmdb_proxy": True, "llm_cloud": True, "mdblist_cloud": True, "remote_artwork": True},
                },
            })
        raise AssertionError(f"unexpected post {url}")

    monkeypatch.setattr(cloud_http, "post", fake_post)
    st = cloud_account.finish_callback("A7K9-M2PX", started["state"])
    assert st["signed_in"] is True
    assert "device_token" not in st  # 凭据绝不暴露给前端
    assert st["active_channels"]["tmdb"] is True
    assert st["active_channels"]["llm"] is True
    assert st["active_channels"]["mdblist"] is False

    redeemed = cloud_account.redeem("MDB-TEST-0001")
    assert redeemed["status"]["account"]["active_plus"] is True
    assert redeemed["status"]["active_channels"]["mdblist"] is True
    assert redeemed["status"]["active_channels"]["remote_artwork"] is True

    # 断网刷新保留缓存权益，不登出
    monkeypatch.setattr(cloud_http, "get", lambda *a, **kw: (_ for _ in ()).throw(requests.ConnectionError("offline")))
    offline_st = cloud_account.refresh(force=True)
    assert offline_st["signed_in"] is True
    assert offline_st["offline"] is True
    assert offline_st["account"]["active_plus"] is True

    # 登出删除本机会话
    monkeypatch.setattr(cloud_http, "delete", lambda *a, **kw: _fake_response(200, {"ok": True}))
    out = cloud_account.logout()
    assert out["signed_in"] is False


def test_gateway_pool_survives_session_close_without_sharing_credentials(isolated_cloud, monkeypatch):
    lib_db, _ = isolated_cloud
    _seed_session(lib_db, plus=False)
    seen = []

    def capture(session, method, url, **kwargs):
        assert session.get_adapter(url) is adapter
        seen.append(session.prepare_request(requests.Request(method, url, headers=kwargs.get("headers"))))
        return _fake_response()

    monkeypatch.setattr(cloud_http.Session, "request", capture)
    with tmdb._session() as first:
        adapter = first.get_adapter(tmdb.cloud_api_origin())
        monkeypatch.setattr(adapter, "close", lambda: pytest.fail("shared pool closed"))
        first.cookies.set("test", "private")
        first.get(tmdb.cloud_api_origin() + "/authentication")
    cloud_http.get(tmdb.cloud_image_origin() + "/w342/example.jpg", headers={"Authorization": "Bearer next"})
    cloud_http.get(cloud_account.gateway_url() + "/v1/health")
    assert seen[0].headers["Authorization"] == cloud_account.device_headers()["Authorization"]
    assert seen[0].headers["Cookie"] == "test=private"
    assert seen[1].headers["Authorization"] == "Bearer next"
    assert "Cookie" not in seen[1].headers and "Authorization" not in seen[2].headers
    monkeypatch.setenv("TMDB_PROXY", "http://127.0.0.1:7890")
    monkeypatch.setenv("TMDB_TOKEN", "a" * 32)
    with tmdb._session() as direct:
        assert direct.get_adapter(tmdb.api_origin()) is not adapter


def test_tmdb_cloud_proxy_and_byok_precedence(isolated_cloud, monkeypatch):
    lib_db, _ = isolated_cloud
    _seed_session(lib_db, plus=False)

    seen_urls = []
    seen_headers = []

    def fake_session_get(self, url, **kwargs):
        seen_urls.append(url)
        seen_headers.append(dict(self.headers))
        return _fake_response(200, {"results": [{"id": 157336, "title": "星际穿越"}]})

    monkeypatch.setattr(requests.Session, "get", fake_session_get)
    result = tmdb.search_media("星际穿越", "movie")
    assert result["results"][0]["id"] == 157336
    assert seen_urls[0].startswith("https://cloud.example.test/v1/tmdb/api/search/movie")
    assert seen_headers[0]["Authorization"] == "Bearer mdb_secret_device_token_1234567890"

    # 用户配置 TMDB_PROXY 后优先走 BYOK，不再走云端通道
    monkeypatch.setenv("TMDB_PROXY", "http://127.0.0.1:7890")
    assert tmdb.using_cloud() is False


def test_llm_cloud_ignores_legacy_quota_and_prioritizes_byok(isolated_cloud, monkeypatch):
    lib_db, _ = isolated_cloud
    _seed_session(lib_db, plus=False, remaining=1)
    assert llm.is_configured() is True
    assert llm.using_cloud() is True

    posted = []

    def fake_post(url, json=None, headers=None, timeout=None):
        posted.append((url, json, headers))
        if len(posted) == 1:
            return _fake_response(
                200,
                {
                    "ok": True,
                    "text": '{"items":[{"id":"1","kind":"tv","candidates":[{"title":"人生切割术","original_title":"Severance","year":2022}]}]}',
                    "usage": {"input_tokens": 400, "cached_tokens": 200, "output_tokens": 60},
                    "quota": {"limit": 50, "used": 50, "bonus": 0, "remaining": 0},
                },
                headers={"X-Quota-Remaining": "0"},
            )
        return _fake_response(402, {"ok": False, "code": "quota_exceeded", "message": "体验额度已用完"})

    monkeypatch.setattr(cloud_http, "post", fake_post)
    usage = {}
    ans = llm.complete_json("ignored_system", '{"items":[{"id":"1","name":"人苼苆剨朮"}]}', usage=usage, task="recognize_v7")
    assert ans["items"][0]["candidates"][0]["title"] == "人生切割术"
    assert posted[0][0] == "https://cloud.example.test/v1/llm/recognize"
    assert "system" not in posted[0][1]  # 服务端拼接提示词，客户端绝不传 system
    assert usage["input_tokens"] == 400
    assert "quota" not in cloud_account.status()["account"]
    assert llm.using_cloud() is True
    assert cloud_account.llm_cloud_mode() == "account"

    # 填入个人 Key 后立即切换 BYOK，不受云额度限制
    monkeypatch.setenv("LLM_BASE_URL", "https://api.deepseek.com")
    monkeypatch.setenv("LLM_API_KEY", "sk-user-byok-key")
    monkeypatch.setenv("LLM_MODEL", "deepseek-flash")
    assert llm.has_user_config() is True
    assert llm.using_cloud() is False


def test_mdblist_cloud_for_plus_and_byok_override(isolated_cloud, monkeypatch):
    lib_db, _ = isolated_cloud
    _seed_session(lib_db, plus=False)
    # Free 用户未配 Key 返回 no_key
    assert mdblist.fetch_mdblist_ratings("tt0816692").status == "no_key"

    # Plus 用户自动走云端共享缓存
    _seed_session(lib_db, plus=True)
    calls = []

    def fake_get(url, **kwargs):
        calls.append((url, kwargs))
        return _fake_response(200, {
            "ok": True,
            "data": {
                "title": "Interstellar",
                "year": 2014,
                "score": 88,
                "ratings": [{"source": "imdb", "value": 8.7, "votes": 2100000}],
            },
        })

    monkeypatch.setattr(cloud_http, "get", fake_get)
    summary = mdblist.fetch_mdblist_ratings("tt0816692")
    assert summary.status == "success"
    assert summary.score == 88
    assert calls[0][0] == "https://cloud.example.test/v1/ratings/tt0816692"

    # 自配个人 MDBLIST_APIKEY 时直连 mdblist.com
    monkeypatch.setenv("MDBLIST_APIKEY", "user_mdb_key")
    assert cloud_account.can_use_mdblist_cloud() is False


def test_remote_artwork_install_and_telemetry_privacy(isolated_cloud, monkeypatch):
    lib_db, tmp_path = isolated_cloud
    _seed_session(lib_db, plus=True)

    # 先插入一条作品记录，测试安装新主海报
    with sqlite3.connect(lib_db) as db:
        db.execute(
            "INSERT INTO title_basic (title_id, tmdb_id, title_type, display_title) VALUES ('tt0816692', 157336, 'movie', '星际穿越')"
        )
        db.execute(
            "INSERT INTO title_artwork (title_id, artwork_type, position, remote_path, local_path) "
            "VALUES ('tt0816692', 'poster', 1, 'https://image.tmdb.org/t/p/w500/old.jpg', 'images/tt0816692/posters/1.jpg')"
        )

    monkeypatch.setattr(
        requests.Session,
        "get",
        lambda self, url, **kw: _fake_response(200, content=b"\xff\xd8\xff\xe0img", headers={"Content-Type": "image/jpeg"}),
    )
    image_root = tmp_path / "static" / "images"
    remote_path, local_path = tmdb.download_custom_artwork("tt0816692", "poster", "/newPoster123.jpg", image_root)
    assert remote_path == "https://image.tmdb.org/t/p/w500/newPoster123.jpg"
    assert (image_root / Path(*Path(local_path).parts[1:])).is_file()

    library.install_primary_artwork(lib_db, "tt0816692", "poster", remote_path, local_path)
    with sqlite3.connect(lib_db) as db:
        row = db.execute(
            "SELECT local_path FROM title_artwork WHERE title_id = 'tt0816692' AND artwork_type = 'poster' AND position = 1"
        ).fetchone()
    assert row[0] == local_path

    # 遥测仅包含白名单字段，关闭开关后零上报
    assert telemetry.record("tmdb_req", service="tmdb", status_code=200, latency_ms=120) is True
    assert telemetry.record("illegal_event_with_path", service="/secret/movie.mkv") is False
    batch = telemetry.pending_payload()
    assert len(batch["events"]) == 1
    assert set(batch["events"][0].keys()) == {"event_type", "service", "status_code", "count", "latency_ms"}

    monkeypatch.setenv("MOVIEDB_TELEMETRY", "0")
    assert telemetry.record("app_start") is False
    assert telemetry.pending_payload() is None

    # 诊断日志脱敏：必须剥离 Bearer Token、mdb_ 令牌、API Key、Cookie、/stream 签名与用户名路径
    log_file = tmp_path / "moviedb.log"
    log_file.write_text(
        "Authorization: Bearer mdb_0123456789abcdef0123456789abcdef\n"
        "GET https://mdblist.com/api/?apikey=secret123&i=tt0816692\n"
        "GET http://127.0.0.1:5000/stream/signed_token_xyz/movie.mkv\n"
        "Path C:\\Users\\Alice\\Videos\\secret.mkv Cookie: __puus=abc123\n",
        encoding="utf-8",
    )
    preview = telemetry.preview_diagnostics(log_file)
    assert "mdb_0123456789" not in preview["log_text"]
    assert "secret123" not in preview["log_text"]
    assert "signed_token_xyz" not in preview["log_text"]
    assert "Alice" not in preview["log_text"]
    assert "abc123" not in preview["log_text"]
    assert preview["redactions"] >= 5


def test_flask_cloud_routes_diagnostics_and_remote_artwork(isolated_cloud, monkeypatch):
    import app as movie_app

    lib_db, tmp_path = isolated_cloud
    with sqlite3.connect(lib_db) as db:
        db.execute(
            "INSERT INTO title_basic (title_id, tmdb_id, title_type, display_title) VALUES ('tt0816692', 157336, 'movie', '星际穿越')"
        )
    previous = {k: movie_app.app.config.get(k) for k in ("DATABASE", "IMAGE_ROOT", "MEDIA_ROOT", "TESTING", "READ_ONLY")}
    movie_app.app.config.update(
        DATABASE=lib_db,
        IMAGE_ROOT=tmp_path / "static" / "images",
        MEDIA_ROOT=tmp_path / "static",
        TESTING=True,
        READ_ONLY=False,
    )
    same_origin = {"Origin": "http://localhost"}
    try:
        client = movie_app.app.test_client()
        # 未登录时 /cloud/status 正常返回 signed_in=False
        st = client.get("/cloud/status").get_json()
        assert st["ok"] is True and st["signed_in"] is False

        # 登录开始接口返回 state 与带 pair_state 的门户 URL
        login_start = client.post("/cloud/login/start", json={}, headers=same_origin).get_json()
        assert login_start["ok"] is True
        assert "pair_state=" in login_start["login_url"]

        # 首次引导阶段（library.db 尚未建立时）浏览器回跳 /cloud/callback 不应被 guide_first_run 截走
        uninit_db = tmp_path / "uninit_library.db"
        movie_app.app.config["DATABASE"] = uninit_db
        movie_app.app.config.pop("LIBRARY_READY", None)
        monkeypatch.setattr(
            cloud_http,
            "post",
            lambda url, **kw: _fake_response(200, {
                "ok": True,
                "device_id": "dev_first_run",
                "device_token": "mdb_first_run_0001",
                "account": {"wb_uid": "wb_first", "display_name": "首次引导", "tier": "free", "active_plus": False, "quota": {"limit": 50, "used": 0, "bonus": 0, "remaining": 50}},
            }),
        )
        cb_res = client.get(
            f"/cloud/callback?code=9ER67T57&state={login_start['state']}",
            headers={"Accept": "text/html,application/xhtml+xml"},
        )
        assert cb_res.status_code == 302 and cb_res.headers["Location"].endswith("/setup")
        assert client.get("/cloud/status").get_json()["signed_in"] is True
        movie_app.app.config["DATABASE"] = lib_db
        movie_app.app.config.pop("LIBRARY_READY", None)
        local_store.delete_cloud_session(uninit_db)
        cloud_account.reset()
        cloud_account.configure(lib_db)

        # 配对码登录成功
        def fake_post(url, json=None, headers=None, timeout=None):
            if url.endswith("/v1/auth/device-exchange"):
                return _fake_response(200, {
                    "ok": True,
                    "device_id": "dev_web",
                    "device_token": "mdb_web_secret_0001",
                    "account": {
                        "wb_uid": "wb_web",
                        "display_name": "桌面测试",
                        "tier": "plus",
                        "active_plus": True,
                        "expires_at": time.time() + 86400 * 30,
                        "quota": {"limit": 500, "used": 2, "bonus": 0, "remaining": 498},
                        "features": {"tmdb_proxy": True, "llm_cloud": True, "mdblist_cloud": True, "remote_artwork": True},
                    },
                })
            if url.endswith("/v1/diagnostics/upload"):
                return _fake_response(201, {"ok": True, "code": "MB-9K2P4Q", "expires_at": int(time.time()) + 86400 * 7})
            raise AssertionError(f"unexpected POST {url}")

        monkeypatch.setattr(cloud_http, "post", fake_post)
        paired = client.post("/cloud/pair", json={"code": "A7K9M2PX"}, headers=same_origin).get_json()
        assert paired["ok"] is True and paired["cloud"]["signed_in"] is True

        # 诊断预览与上传返回 6 位诊断码
        prev = client.get("/settings/diagnostics/preview").get_json()
        assert prev["ok"] is True
        up = client.post("/settings/diagnostics/upload", json={"note": "测试反馈", "include_log": False}, headers=same_origin).get_json()
        assert up["ok"] is True and up["code"] == "MB-9K2P4Q"

        # Plus 在线全量海报检索与应用
        monkeypatch.setattr(
            cloud_http,
            "get",
            lambda url, **kw: _fake_response(200, {
                "ok": True,
                "posters": [{"file_path": "/posterPlus99.jpg", "language": "zh", "width": 1000, "height": 1500}],
                "backdrops": [],
                "logos": [],
            }),
        )
        remote_list = client.get("/manager/tt0816692/artwork/remote").get_json()
        assert remote_list["ok"] is True and remote_list["posters"][0]["file_path"] == "/posterPlus99.jpg"

        monkeypatch.setattr(
            requests.Session,
            "get",
            lambda self, url, **kw: _fake_response(200, content=b"\xff\xd8\xff\xe0plus", headers={"Content-Type": "image/jpeg"}),
        )
        applied = client.post(
            "/manager/tt0816692/artwork/remote",
            json={"artwork_type": "poster", "file_path": "/posterPlus99.jpg"},
            headers=same_origin,
        ).get_json()
        assert applied["ok"] is True and "custom-" in applied["local_path"]

        # 只读快照模式下云账号、诊断、在线图库接口均被拒绝（503 / 404）
        movie_app.app.config["READ_ONLY"] = True
        assert client.get("/cloud/status").status_code in (404, 503)
        assert client.get("/settings/diagnostics/preview").status_code in (404, 503)
        assert client.get("/manager/tt0816692/artwork/remote").status_code in (404, 503)
    finally:
        movie_app.app.config.update(previous)

