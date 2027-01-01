"""MovieDB 云服务账号会话、设备绑定、权益缓存与降级逻辑。

设计原则：
- 凭据（device_token）仅保存在本机 local.db，绝不写入 library.db，也不回显给页面；
- 保留极客 BYOK 自由：用户自行填写了 TMDB 代理 / AI Key / MDBList Key 时始终优先走用户自配；
- 断网宽限：已登录账号在 7 天离线宽限内保持状态，且断网绝不阻断本机浏览、播放与规则识别。
"""

from __future__ import annotations

import hashlib
import logging
import os
import platform
import secrets
import socket
import sys
import threading
import time
from pathlib import Path
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

import requests

from connectors import cloud_http
from models import local_store as store
from services import paths

logger = logging.getLogger(__name__)

DEFAULT_GATEWAY_URL = "https://cloud.yu2yu2.dpdns.org"
DEFAULT_PORTAL_URL = "https://moviedb-portal.app.workbuddy.host/?sharecode=QXVNG26NEM"
OFFLINE_GRACE_SECONDS = 7 * 86400
REFRESH_INTERVAL_SECONDS = 6 * 3600
PAIR_STATE_TTL_SECONDS = 600
ANDROID_CALLBACK = "moviedb://cloud-auth"
REQUEST_TIMEOUT = (6, 15)

_lock = threading.RLock()
# 手动配对、旧版回跳、前台恢复共用同一条登录请求，不阻塞普通账号状态读取。
_binding_lock = threading.RLock()
_ANDROID_LOGIN = "cloud.android.login"
_active_database: Path | None = None
_cached_key: str | None = None
_cached_session: dict | None = None
_loaded_from_db = False
_last_refresh_attempt = 0.0
_last_offline = False
_pending_states: dict[str, float] = {}


class CloudError(RuntimeError):
    def __init__(self, message: str, *, code: str = "cloud_error", status: int | None = None):
        super().__init__(message)
        self.code = code
        self.status = status


def configure(database: str | Path | None) -> None:
    """绑定当前应用使用的 library.db 路径（决定对应的 local.db 位置）。"""
    global _active_database, _cached_key, _cached_session, _loaded_from_db, _last_refresh_attempt, _last_offline
    with _lock:
        resolved = Path(database).resolve() if database else None
        if resolved != _active_database:
            _active_database = resolved
            _cached_key = None
            _cached_session = None
            _loaded_from_db = False
            _last_refresh_attempt = 0.0
            _last_offline = False


def reset() -> None:
    """清空进程内缓存与绑定路径（测试或清除数据时调用）。"""
    global _active_database, _cached_key, _cached_session, _loaded_from_db, _last_refresh_attempt, _last_offline
    with _lock:
        _active_database = None
        _cached_key = None
        _cached_session = None
        _loaded_from_db = False
        _last_refresh_attempt = 0.0
        _last_offline = False
        _pending_states.clear()


def _db_path(database: str | Path | None = None) -> Path:
    if database is not None:
        return Path(database)
    with _lock:
        if _active_database is not None:
            return _active_database
    return paths.database_path()


def cloud_enabled() -> bool:
    return os.environ.get("MOVIEDB_CLOUD_DISABLED", "").strip().casefold() not in ("1", "true", "yes", "on")


def gateway_url() -> str:
    configured = os.environ.get("MOVIEDB_CLOUD_GATEWAY_URL", "").strip()
    return (configured or DEFAULT_GATEWAY_URL).rstrip("/")


def portal_url() -> str:
    configured = os.environ.get("MOVIEDB_CLOUD_PORTAL_URL", "").strip()
    return configured or DEFAULT_PORTAL_URL


def app_version() -> str:
    try:
        pyproject = paths.APP_DIR / "pyproject.toml"
        if pyproject.is_file():
            for line in pyproject.read_text(encoding="utf-8").splitlines():
                if line.strip().startswith("version"):
                    _, _, raw = line.partition("=")
                    return raw.strip().strip('"').strip("'")
    except OSError:
        pass
    return "0.0.0"


def platform_name() -> str:
    if hasattr(sys, "getandroidapilevel"):
        return "android"
    if os.name == "nt":
        return "windows"
    if sys.platform == "darwin":
        return "macos"
    return "linux"


def default_device_name() -> str:
    plat = {"windows": "Windows", "macos": "macOS", "android": "Android", "linux": "Linux"}.get(platform_name(), "MovieDB")
    try:
        host = socket.gethostname().strip()
    except OSError:
        host = ""
    if host and host.lower() not in ("localhost", "localhost.localdomain"):
        return f"{host} ({plat})"[:64]
    return f"MovieDB {plat}"


def _load_session(database: str | Path | None = None) -> dict | None:
    global _cached_key, _cached_session, _loaded_from_db
    target = _db_path(database)
    store_key = str(store.store_path(target))
    with _lock:
        if database is None and _loaded_from_db and _cached_key == store_key:
            return _cached_session
        try:
            session = store.load_cloud_session(target)
        except Exception:
            session = None
        if database is None:
            _cached_key = store_key
            _cached_session = session
            _loaded_from_db = True
        return session


def _extract_error(response: requests.Response) -> tuple[str, str]:
    try:
        payload = response.json()
    except ValueError:
        payload = {}
    if isinstance(payload, dict):
        code = str(payload.get("code") or f"http_{response.status_code}")
        message = str(payload.get("message") or payload.get("error") or f"云服务请求失败（HTTP {response.status_code}）。")
        return code, message
    return f"http_{response.status_code}", f"云服务请求失败（HTTP {response.status_code}）。"


def active_session(database: str | Path | None = None) -> dict | None:
    if not cloud_enabled():
        return None
    session = _load_session(database)
    if not session or not session.get("device_token"):
        return None
    return session


def active_token(database: str | Path | None = None) -> str:
    session = active_session(database)
    return session["device_token"] if session else ""


def device_headers(database: str | Path | None = None) -> dict[str, str]:
    token = active_token(database)
    return {"Authorization": f"Bearer {token}"} if token else {}


def _is_active_plus(account: dict | None, now: float | None = None) -> bool:
    if not isinstance(account, dict):
        return False
    now = time.time() if now is None else now
    expires = account.get("expires_at")
    if expires:
        return account.get("tier") == "plus" and float(expires) > now
    return bool(account.get("active_plus"))


def can_use_tmdb_cloud(database: str | Path | None = None) -> bool:
    """已登录且未自配 TMDB 代理或自定义镜像地址时，走官方 TMDB 加速通道。"""
    if not active_session(database):
        return False
    if os.environ.get("TMDB_PROXY", "").strip():
        return False
    custom_origin = os.environ.get("TMDB_API_ORIGIN", "").strip()
    if custom_origin and custom_origin.rstrip("/") not in ("https://api.themoviedb.org/3", "https://api.tmdb.org/3"):
        return False
    if os.environ.get("MOVIEDB_CLOUD_TMDB_DISABLED", "").strip().casefold() in ("1", "true", "yes", "on"):
        return False
    return True


_ANON_CLIENT_KEY = "cloud.anon.client_id"
_ANON_CLIENT_TTL = 10 * 365 * 86400


def anonymous_client_id(database: str | Path | None = None) -> str:
    """本机匿名设备标识（纯随机串，不含隐私信息），用于免登录无限量 AI 通道的独立限速与异常保护。"""
    target = _db_path(database)
    try:
        saved = store.cache_get(target, _ANON_CLIENT_KEY)
        if isinstance(saved, str) and len(saved) >= 16:
            return saved
        generated = secrets.token_hex(16)
        store.cache_put(target, _ANON_CLIENT_KEY, generated, _ANON_CLIENT_TTL)
        return generated
    except Exception:
        return secrets.token_hex(16)


def can_use_llm_cloud(database: str | Path | None = None) -> bool:
    """未自配个人 AI Key 且未关闭云 AI 时始终启用：已登录优先走账号加速，未登录或额度用尽自动走无限量受保护通道。"""
    if not cloud_enabled():
        return False
    if os.environ.get("LLM_API_KEY", "").strip():
        return False
    if os.environ.get("MOVIEDB_CLOUD_AI_DISABLED", "").strip().casefold() in ("1", "true", "yes", "on"):
        return False
    return True


def llm_cloud_mode(database: str | Path | None = None) -> str:
    """返回当前云端 AI 通道模式：plus / account / unlimited_free。"""
    session = active_session(database)
    if not session:
        return "unlimited_free"
    account = session.get("account") or {}
    quota = account.get("quota") or {}
    remaining = quota.get("remaining")
    if remaining is not None and int(remaining) <= 0:
        return "unlimited_free"
    return "plus" if _is_active_plus(account) else "account"


def can_use_mdblist_cloud(database: str | Path | None = None) -> bool:
    """Plus 账号且未自配个人 MDBLIST_APIKEY 时启用共享评分缓存。"""
    session = active_session(database)
    if not session:
        return False
    if os.environ.get("MDBLIST_APIKEY", "").strip():
        return False
    return _is_active_plus(session.get("account"))


def can_use_remote_artwork(database: str | Path | None = None) -> bool:
    session = active_session(database)
    if not session:
        return False
    return _is_active_plus(session.get("account"))


def begin_login(callback_url: str | None = None, *, database: str | Path | None = None) -> dict:
    """生成一次性防 CSRF state 并拼接 WorkBuddy 登录门户地址。"""
    now = time.time()
    state = secrets.token_urlsafe(18)
    if callback_url == ANDROID_CALLBACK:
        verifier = secrets.token_hex(32)
        state = hashlib.sha256(verifier.encode("ascii")).hexdigest()
        with _binding_lock:
            store.cache_put(_db_path(database), _ANDROID_LOGIN, "v2:" + verifier, PAIR_STATE_TTL_SECONDS)
    else:
        with _lock:
            expired = [k for k, exp in _pending_states.items() if exp < now]
            for k in expired:
                _pending_states.pop(k, None)
            _pending_states[state] = now + PAIR_STATE_TTL_SECONDS
    base = portal_url()
    login_url = ""
    if base:
        parts = urlsplit(base)
        query = [(k, v) for k, v in parse_qsl(parts.query, keep_blank_values=True) if k not in ("mode", "pair_state", "cb")]
        query.extend([("mode", "bind"), ("pair_state", state)])
        if callback_url:
            query.append(("cb", callback_url))
        login_url = urlunsplit((parts.scheme, parts.netloc, parts.path or "/", urlencode(query), ""))
    return {"state": state, "portal_url": base, "login_url": login_url}


def consume_login_state(state: str) -> bool:
    now = time.time()
    with _lock:
        exp = _pending_states.pop(str(state or "").strip(), None)
    return exp is not None and exp >= now


def exchange_code(code: str, *, database: str | Path | None = None, device_name: str | None = None) -> dict:
    """用 WorkBuddy 门户签发的 8 位一次性配对码向 Cloudflare 网关换取本机 device_token。"""
    clean_code = str(code or "").strip().upper().replace("-", "").replace(" ", "")
    if len(clean_code) < 6:
        raise CloudError("请输入完整的 8 位配对码。", code="invalid_code", status=400)
    with _binding_lock:
        return _exchange_device({"code": clean_code}, database, device_name)


def resume_android_login(database: str | Path) -> dict | None:
    """只在前台恢复时检查本机未过期的请求，未确认时不签发凭据。"""
    with _binding_lock:
        pending = store.cache_get(database, _ANDROID_LOGIN)
        if not pending or not pending.startswith("v2:"):
            return None
        try:
            return _exchange_device({"verifier": pending[3:]}, database, None)
        except CloudError as error:
            if error.status in (401, 409):
                store.consume_android_login(database, pending)
            raise


def _exchange_device(proof: dict, database: str | Path | None, device_name: str | None) -> dict | None:
    gw = gateway_url()
    resume = "verifier" in proof
    endpoint = "device-resume" if resume else "device-exchange"
    try:
        response = cloud_http.post(
            f"{gw}/v1/auth/{endpoint}",
            json={
                **proof,
                "device_name": (device_name or default_device_name())[:64],
                "platform": platform_name(),
                "app_version": app_version(),
            },
            timeout=(4, 8) if resume else REQUEST_TIMEOUT,
            **({"allow_redirects": False} if resume else {}),
        )
    except requests.RequestException as error:
        raise CloudError("无法连接 MovieDB 云服务，请检查网络后重试。", code="network_error", status=502) from error
    if resume and response.status_code in (202, 404):  # 等待用户确认，或网关尚未升级。
        return None
    if response.status_code != 200:
        err_code, message = _extract_error(response)
        raise CloudError(message, code=err_code, status=response.status_code)
    payload = response.json()
    device_id = payload.get("device_id") or ""
    device_token = payload.get("device_token") or ""
    account = payload.get("account") or {}
    if not device_id or not device_token:
        raise CloudError("云服务返回的设备令牌不完整。", code="invalid_response", status=502)

    target = _db_path(database)
    now = time.time()
    store.save_cloud_session(
        target,
        gateway_url=gw,
        device_id=device_id,
        device_token=device_token,
        account=account,
        synced_at=now,
    )
    with _lock:
        global _cached_key, _cached_session, _loaded_from_db, _last_refresh_attempt, _last_offline
        if database is None or target.resolve() == _db_path().resolve():
            _cached_key = str(store.store_path(target))
            _cached_session = {
                "gateway_url": gw,
                "device_id": device_id,
                "device_token": device_token,
                "account": account,
                "synced_at": now,
                "created_at": now,
            }
            _loaded_from_db = True
            _last_refresh_attempt = now
            _last_offline = False
    return status(database)


def finish_callback(code: str, state: str, *, database: str | Path | None = None, device_name: str | None = None,
                    android: bool = False) -> dict:
    if android and (not isinstance(code, str) or not code.isascii() or len(code) != 8 or not code.isalnum()):
        raise CloudError("授权码无效，请重新登录。", code="invalid_code", status=400)
    with _binding_lock:
        if android:
            target = _db_path(database)
            pending = store.cache_get(target, _ANDROID_LOGIN)
            # 旧门户仍会把 code 和 state 交回应用。升级前未完成的请求保留原来的校验方式。
            expected = hashlib.sha256(pending[3:].encode("ascii")).hexdigest() if pending and pending.startswith("v2:") else pending
            valid = bool(expected and state == expected and store.consume_android_login(target, pending))
        else:
            valid = consume_login_state(state)
        if not valid:
            raise CloudError("登录授权已过期或校验失败，请重新点击登录。", code="invalid_state", status=400)
        return exchange_code(code, database=database, device_name=device_name)


def refresh(database: str | Path | None = None, *, force: bool = False) -> dict:
    """从云网关同步最新订阅等级与 AI 剩余额度；断网时保留缓存状态不阻断本地使用。"""
    global _last_refresh_attempt, _last_offline, _cached_session
    session = active_session(database)
    if not session:
        return status(database)
    now = time.time()
    with _lock:
        if not force and (now - _last_refresh_attempt) < REFRESH_INTERVAL_SECONDS:
            return status(database)
        _last_refresh_attempt = now
    gw = session.get("gateway_url") or gateway_url()
    try:
        response = cloud_http.get(
            f"{gw}/v1/account/me",
            headers={"Authorization": f"Bearer {session['device_token']}"},
            timeout=REQUEST_TIMEOUT,
        )
    except requests.RequestException:
        with _lock:
            _last_offline = True
        return status(database)

    if response.status_code == 401:
        # 设备已被远端移除或令牌失效：清空本机会话
        target = _db_path(database)
        store.delete_cloud_session(target)
        with _lock:
            if database is None or target.resolve() == _db_path().resolve():
                _cached_session = None
                _last_offline = False
        return status(database)

    if response.status_code == 200:
        payload = response.json()
        account = payload.get("account") or {}
        target = _db_path(database)
        store.update_cloud_account(target, account, synced_at=now)
        with _lock:
            if database is None or target.resolve() == _db_path().resolve():
                if _cached_session:
                    _cached_session = {**_cached_session, "account": account, "synced_at": now}
            _last_offline = False
    return status(database)


def redeem(code: str, *, database: str | Path | None = None) -> dict:
    """在客户端内直接兑换内测码 / Plus 订阅码。"""
    session = active_session(database)
    if not session:
        raise CloudError("请先登录账号后再使用兑换码。", code="unauthorized", status=401)
    clean_code = str(code or "").strip().upper()
    if not clean_code:
        raise CloudError("请输入兑换码。", code="invalid_code", status=400)
    gw = session.get("gateway_url") or gateway_url()
    try:
        response = cloud_http.post(
            f"{gw}/v1/account/redeem",
            headers={"Authorization": f"Bearer {session['device_token']}"},
            json={"code": clean_code},
            timeout=REQUEST_TIMEOUT,
        )
    except requests.RequestException as error:
        raise CloudError("无法连接云服务，请检查网络后重试。", code="network_error", status=502) from error
    if response.status_code != 200:
        err_code, message = _extract_error(response)
        raise CloudError(message, code=err_code, status=response.status_code)
    payload = response.json()
    account = payload.get("account") or {}
    now = time.time()
    target = _db_path(database)
    store.update_cloud_account(target, account, synced_at=now)
    with _lock:
        global _cached_session, _last_offline
        if database is None or target.resolve() == _db_path().resolve():
            if _cached_session:
                _cached_session = {**_cached_session, "account": account, "synced_at": now}
        _last_offline = False
    return {"ok": True, "applied": payload.get("applied") or {}, "status": status(database)}


def logout(database: str | Path | None = None) -> dict:
    """撤销当前设备令牌并清空本机云会话。"""
    with _binding_lock:
        return _logout(database)


def _logout(database: str | Path | None) -> dict:
    session = _load_session(database)
    if session and session.get("device_token"):
        gw = session.get("gateway_url") or gateway_url()
        try:
            cloud_http.delete(
                f"{gw}/v1/account/devices/current",
                headers={"Authorization": f"Bearer {session['device_token']}"},
                timeout=(4, 6),
            )
        except requests.RequestException:
            pass
    target = _db_path(database)
    store.delete_cloud_session(target)
    with _lock:
        global _cached_session, _loaded_from_db, _last_offline
        if database is None or target.resolve() == _db_path().resolve():
            _cached_session = None
            _loaded_from_db = True
            _last_offline = False
    return status(database)


def update_quota_from_response(
    quota: dict | None = None,
    *,
    remaining: int | None = None,
    database: str | Path | None = None,
) -> None:
    """每次云 AI 调用结束后即时同步本机缓存的剩余额度。"""
    session = _load_session(database)
    if not session:
        return
    account = dict(session.get("account") or {})
    if isinstance(quota, dict) and quota:
        account["quota"] = quota
    elif remaining is not None:
        current = dict(account.get("quota") or {})
        current["remaining"] = max(0, int(remaining))
        account["quota"] = current
    else:
        return
    features = dict(account.get("features") or {})
    features["llm_cloud"] = int((account.get("quota") or {}).get("remaining", 0)) > 0
    account["features"] = features
    target = _db_path(database)
    try:
        store.update_cloud_account(target, account)
    except Exception:
        pass
    with _lock:
        global _cached_session
        if database is None or target.resolve() == _db_path().resolve():
            if _cached_session:
                _cached_session = {**_cached_session, "account": account}


def status(database: str | Path | None = None) -> dict:
    """面向前端的安全账号状态摘要（绝不包含 device_token）。"""
    session = active_session(database)
    base = {
        "enabled": cloud_enabled(),
        "signed_in": False,
        "gateway_url": gateway_url(),
        "portal_url": portal_url(),
        "offline": False,
        "account": None,
        "active_channels": {
            "tmdb": False,
            "llm": False,
            "mdblist": False,
            "remote_artwork": False,
        },
    }
    if not session:
        return base
    account = session.get("account") or {}
    now = time.time()
    synced_at = float(session.get("synced_at") or 0)
    within_grace = (now - synced_at) <= OFFLINE_GRACE_SECONDS
    active_plus = _is_active_plus(account, now)
    base.update({
        "signed_in": True,
        "device_id": session.get("device_id"),
        "synced_at": synced_at,
        "offline": _last_offline,
        "within_grace": within_grace,
        "account": {
            "wb_uid": account.get("wb_uid") or "",
            "display_name": account.get("display_name") or "",
            "tier": "plus" if active_plus else "free",
            "active_plus": active_plus,
            "expires_at": account.get("expires_at"),
            "quota": account.get("quota") or {},
            "features": account.get("features") or {},
            "devices": account.get("devices") or [],
            "max_devices": account.get("max_devices") or 5,
        },
        "active_channels": {
            "tmdb": can_use_tmdb_cloud(database),
            "llm": can_use_llm_cloud(database),
            "mdblist": can_use_mdblist_cloud(database),
            "remote_artwork": can_use_remote_artwork(database),
        },
    })
    return base


def environment_summary() -> dict:
    return {
        "app_version": app_version(),
        "os": platform_name(),
        "arch": platform.machine().lower() or "unknown",
        "python": platform.python_version(),
    }
