"""首次使用引导：检测配置、逐项测试外部服务、保存到 .env 并初始化媒体库。

页面只拿到“某项密钥是否已保存”，不会拿到密钥本身；测试与保存时留空的密钥沿用已保存的值。
"""

from __future__ import annotations

import os
import re
import secrets
import sqlite3
import subprocess
import sys
from contextlib import closing
from pathlib import Path
from urllib.parse import urlparse

import requests

from connectors import cloud_http, llm, throttle, tmdb
from services import env_file, media_source, paths

ROOT = paths.APP_DIR
ENV_PATH = paths.ENV_PATH
EXAMPLE_PATH = paths.ENV_EXAMPLE
SCHEMA_PATH = ROOT / "migrations" / "library_schema.sql"
BUNDLED_FFPROBE = paths.BUNDLED_FFPROBE
TIMEOUT = 12

SECRET_FIELDS = ("TMDB_TOKEN", "LLM_API_KEY", "MDBLIST_APIKEY")
PLAIN_FIELDS = ("TMDB_PROXY", "LLM_BASE_URL", "LLM_MODEL", "LLM_RPM")

# OpenAI 兼容接口的常见平台；model 只作输入提示。
LLM_PRESETS = [
    # DeepSeek 官方地址不带 /v1；默认走 Responses API、关闭思考；只限并发不限每分钟次数（rpm=False 隐藏该项）。
    # 智谱 GLM-4.7-Flash 完全免费（只限并发），作为默认推荐；关闭思考见 connectors/llm.py。
    # model 是拉不到模型列表时的默认值；prefer 从平台的模型列表里挑出同一档的最新版本（第 1 组是版本号），
    # 可以是几条规则，按顺序取第一条有匹配的。
    # DeepSeek 固定用 deepseek-flash，不按列表挑选。
    {"id": "zhipu", "name": "智谱 GLM（免费）", "base_url": "https://open.bigmodel.cn/api/paas/v4", "model": "glm-4.7-flash",
     "prefer": r"glm-(\d+(?:\.\d+)*)-flash", "key_url": "https://open.bigmodel.cn/usercenter/apikeys"},
    {"id": "deepseek", "name": "DeepSeek", "base_url": "https://api.deepseek.com", "model": "deepseek-flash",
     "key_url": "https://platform.deepseek.com/api_keys", "rpm": False},
    {"id": "siliconflow", "name": "硅基流动", "base_url": "https://api.siliconflow.cn/v1", "model": "Qwen/Qwen3-8B",
     "prefer": r"Qwen/Qwen(\d+(?:\.\d+)*)-8B", "key_url": "https://cloud.siliconflow.cn/account/ak"},
    {"id": "gemini", "name": "Google Gemini", "base_url": "https://generativelanguage.googleapis.com/v1beta/openai",
     "model": "gemini-2.5-flash", "prefer": r"gemini-(\d+(?:\.\d+)*)-flash", "key_url": "https://aistudio.google.com/apikey"},
    {"id": "openrouter", "name": "OpenRouter", "base_url": "https://openrouter.ai/api/v1",
     # 免费模型经常变：先找免费的 DeepSeek，没有时用最新的免费 Gemma
     "model": "google/gemma-4-31b-it:free",
     "prefer": (r"deepseek/deepseek-chat-v(\d+(?:\.\d+)*)(?:-\d+)?:free", r"google/gemma-(\d+)-\d+b-it:free"),
     "key_url": "https://openrouter.ai/settings/keys"},
    {"id": "openai", "name": "OpenAI", "base_url": "https://api.openai.com/v1", "model": "gpt-5-mini",
     "prefer": r"gpt-(\d+(?:\.\d+)*)-mini", "key_url": "https://platform.openai.com/api-keys"},
]


def _preset_for(base: str) -> dict | None:
    base = base.rstrip("/")
    if llm.provider(base) == "deepseek":
        return next(preset for preset in LLM_PRESETS if preset["id"] == "deepseek")
    return next((preset for preset in LLM_PRESETS if preset["base_url"] == base), None)


def pick_model(preset: dict | None, names: list[str]) -> str:
    """平台默认模型：按 prefer 挑版本号最大的一个；列表里没有匹配项时用预设的默认值。"""
    if not preset:
        return ""
    patterns = preset.get("prefer") or ()
    for pattern in (patterns,) if isinstance(patterns, str) else patterns:
        versions = [(tuple(int(part) for part in match.group(1).split(".")), name)
                    for name in names if (match := re.fullmatch(pattern, name))]
        if versions:
            return max(versions)[1]
    return preset["model"]


def llm_models(form: dict) -> dict:
    """选好平台后拉取模型列表，给出默认模型；拉不到时退回预设的默认模型，不算失败。"""
    base = _field(form, "LLM_BASE_URL")
    if not base:
        raise SetupError("请选择平台或填写接口地址。")
    base = _url(base, "接口地址")
    preset = _preset_for(base)
    fallback = pick_model(preset, [])
    try:
        names = llm.list_models(base, _field(form, "LLM_API_KEY"))
    except llm.LlmError as error:
        return {"ok": False, "message": str(error), "models": [], "default": fallback}
    except requests.RequestException as error:
        return {"ok": False, "message": _network_message(error, "接口"), "models": [], "default": fallback}
    return {"ok": True, "models": names, "default": pick_model(preset, names)}


class SetupError(ValueError):
    pass


# ---------------------------------------------------------------- 状态


def library_ready(database: Path) -> bool:
    """媒体库是否已建好：文件存在且有主表。空文件或缺表都视为首次使用。"""
    database = Path(database)
    if not database.is_file() or database.stat().st_size == 0:
        return False
    try:
        with closing(sqlite3.connect(f"file:{database}?mode=ro", uri=True)) as db:
            return db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='title_basic'").fetchone() is not None
    except sqlite3.Error:
        return False


def ensure_library(database: Path) -> bool:
    """首次使用时按建表脚本创建空媒体库；已有媒体库绝不改动。返回是否新建。"""
    database = Path(database)
    if library_ready(database):
        return False
    if database.exists() and database.stat().st_size > 0:
        raise SetupError(f"{database.name} 已存在但不是有效的媒体库，请先移走或备份该文件。")
    database.parent.mkdir(parents=True, exist_ok=True)
    with closing(sqlite3.connect(database)) as db:
        db.executescript(SCHEMA_PATH.read_text(encoding="utf-8"))
    return True


def ffprobe_status() -> dict:
    from connectors import media_probe

    if hasattr(sys, "getandroidapilevel"):
        from android_runtime import probe_version
        return {"ok": True, "path": "libavformat", "bundled": True, "version": probe_version()}

    for candidate in media_probe.candidates():
        try:
            result = subprocess.run([candidate, "-version"], capture_output=True, text=True, timeout=8,
                                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        except (OSError, subprocess.TimeoutExpired):
            continue
        if result.returncode == 0:
            first = (result.stdout.splitlines() or [""])[0]
            match = re.search(r"ffprobe version (\S+)", first)
            return {"ok": True, "path": candidate, "bundled": Path(candidate) == BUNDLED_FFPROBE,
                    "version": match.group(1) if match else ""}
    return {"ok": False, "path": "", "bundled": False, "version": ""}


def current(database: Path) -> dict:
    """引导页初始数据：普通字段给值，密钥只给“是否已保存”。"""
    from services import cloud_account, drives
    values = {name: os.environ.get(name, "") for name in PLAIN_FIELDS}
    cloud = cloud_account.status(database)
    return {
        "values": values,
        "saved": {name: bool(os.environ.get(name, "").strip()) for name in SECRET_FIELDS},
        "library": {"ready": library_ready(database), "name": Path(database).name, "folder": str(Path(database).parent)},
        "ffprobe": ffprobe_status(),
        "presets": LLM_PRESETS,
        "env_exists": ENV_PATH.exists(),
        "drives": drives.listing(),
        "tmdb_builtin": bool(tmdb.BUILTIN_TOKEN),
        "cloud": cloud,
        "metadata_source": tmdb.resolve_token_source(
            _field({}, "TMDB_TOKEN"), not values["TMDB_PROXY"].strip() and cloud["active_channels"]["tmdb"]
        ),
    }


# ---------------------------------------------------------------- 测试


def _field(form: dict, name: str) -> str:
    value = form.get(name)
    if not isinstance(value, str):
        value = ""
    value = value.strip()
    if not value and name in SECRET_FIELDS:
        value = os.environ.get(name, "").strip()
    return value


def _url(value: str, label: str) -> str:
    parsed = urlparse(value)
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise SetupError(f"{label}需要以 http:// 或 https:// 开头。")
    return value.rstrip("/")


def _network_message(error: Exception, what: str) -> str:
    if isinstance(error, requests.Timeout):
        return f"连接{what}超时。"
    if isinstance(error, requests.exceptions.SSLError):
        return f"与{what}的安全连接失败。"
    return f"无法连接{what}。"


def _tmdb_origins() -> tuple[str, ...]:
    """要尝试的接口地址：配置了官方域名时两个官方域名依次尝试（配置的在前），自定义镜像只试它自己。"""
    configured = tmdb.configured_api_origin()
    alternate = tmdb.alternate_origin(configured)
    return (configured, alternate) if alternate else (configured,)


def _image_ok(origin: str, name: str | None, proxies: dict | None) -> bool:
    if not name:
        return True
    try:
        response = requests.get(f"{origin}/w185/{name}", proxies=proxies, timeout=8)
    except requests.RequestException:
        return False
    return response.status_code == 200 and response.headers.get("Content-Type", "").startswith("image/")


def test_tmdb(form: dict) -> dict:
    """检测 TMDB：已登录云服务且未自配密钥/代理时走云端加速通道；否则按用户密钥或内置密钥直连。"""
    from services import cloud_account

    token = _field(form, "TMDB_TOKEN")
    proxy = _field(form, "TMDB_PROXY")
    source = tmdb.resolve_token_source(token, not proxy and tmdb.using_cloud())
    if source == "cloud":
        headers = {"accept": "application/json", **cloud_account.device_headers()}
        origin = tmdb.cloud_api_origin()
        try:
            response = cloud_http.get(origin + "/authentication", headers=headers, timeout=TIMEOUT)
        except requests.RequestException as error:
            return {"ok": False, "network": True, "message": _network_message(error, "云端 TMDB 通道")}
        if response.status_code != 200:
            return {"ok": False, "message": f"云端 TMDB 通道返回错误（HTTP {response.status_code}）。"}
        posters = []
        if form.get("with_posters"):
            posters = trending_posters(
                origin,
                cloud_account.active_token(),
                None,
                limit=40,
                image_origin=tmdb.cloud_image_origin(),
            )
        result = {
            "ok": True,
            "message": "已连接",
            "details": ["云端加速通道", urlparse(origin).hostname],
            "origin": origin,
            "source": "cloud",
            "image_ok": True,
        }
        if posters:
            result["posters"] = posters
        return result

    token = token or tmdb.BUILTIN_TOKEN
    if not token:
        return {"ok": False, "need_token": True, "message": "这个版本没有内置 TMDB 密钥，请填写你自己的。"}
    proxies = {"http": _url(proxy, "代理地址"), "https": _url(proxy, "代理地址")} if proxy else None
    headers, params = tmdb.auth(token)
    headers["accept"] = "application/json"
    response, origin, error = None, "", None
    for origin in _tmdb_origins():
        try:
            response = requests.get(origin + "/authentication", headers=headers, params=params,
                                    proxies=proxies, timeout=TIMEOUT)
            break
        except requests.RequestException as failure:
            error = failure
    if response is None:
        return {"ok": False, "network": True,
                "message": _network_message(error, " TMDB") + ("请检查代理地址是否可用。" if proxy else "国内网络可能需要代理，填写代理地址后重试。")}
    if response.status_code == 401:
        if source == "builtin":
            return {"ok": False, "need_token": True, "message": "内置密钥已失效，请填写你自己的 TMDB 密钥。"}
        return {"ok": False, "message": "密钥无效，请复制完整的“API 读访问令牌”或 32 位 API Key。"}
    if response.status_code != 200:
        return {"ok": False, "message": f"TMDB 返回错误（HTTP {response.status_code}），请稍后重试。"}
    tmdb.use_origin(origin)

    image_origin = tmdb.WSRV_IMAGE_ORIGIN if form.get("image_proxy") else tmdb.image_origin()
    names = trending_posters(origin, token, proxies, limit=40 if form.get("with_posters") else 1, image_origin=image_origin)
    image_ok = _image_ok(image_origin, names[0] if names else None, proxies)
    details = ["自己的密钥" if source == "user" else "内置密钥", urlparse(origin).hostname]
    if proxy:
        details.append("通过代理访问")
    if form.get("image_proxy"):
        details.append("图片经 wsrv.nl 加速")
    result = {"ok": True, "message": "已连接", "details": details, "origin": origin, "source": source,
              "image_ok": image_ok}
    if not image_ok:
        result["warnings"] = ["海报图片加载失败：可以开启“公共图片加速”，或填写代理后重试。"]
    if form.get("with_posters") and image_ok:
        result["posters"] = names
    return result


# 引导页海报墙：TMDB 本周热门的海报路径，图片经本机转发（沿用 TMDB 代理）。
POSTER_SIZES = {"w185", "w342"}
POSTER_NAME = re.compile(r"^[A-Za-z0-9_-]{6,64}\.(?:jpg|jpeg|png|webp)$")
_poster_proxies: dict | None = None
_poster_origin: str | None = None
_poster_cache: dict[str, tuple[bytes, str]] = {}
POSTER_CACHE_LIMIT = 96


def trending_posters(origin: str, token: str, proxies: dict | None, limit: int = 40,
                     image_origin: str | None = None) -> list[str]:
    global _poster_proxies, _poster_origin
    _poster_proxies, _poster_origin = proxies, image_origin
    client = cloud_http if origin == tmdb.cloud_api_origin() else requests
    names: list[str] = []
    headers, params = tmdb.auth(token)
    headers["accept"] = "application/json"
    for page in (1, 2):
        try:
            response = client.get(origin + "/trending/all/week", params={**params, "language": "zh-CN", "page": page},
                                    headers=headers, proxies=proxies, timeout=TIMEOUT)
            items = response.json().get("results") or [] if response.status_code == 200 else []
        except (requests.RequestException, ValueError, AttributeError):
            break
        for item in items:
            path = str(item.get("poster_path") or "").lstrip("/")
            if POSTER_NAME.match(path) and path not in names:
                names.append(path)
        if len(names) >= limit:
            break
    return names[:limit]


def poster(size: str, name: str) -> tuple[bytes, str] | None:
    """读取一张海报；只接受 TMDB 的尺寸与文件名格式，结果缓存在内存中。"""
    if size not in POSTER_SIZES or not POSTER_NAME.match(name):
        return None
    key = f"{size}/{name}"
    if key in _poster_cache:
        return _poster_cache[key]
    proxies = _poster_proxies
    if proxies is None and os.environ.get("TMDB_PROXY", "").strip():
        proxy = os.environ["TMDB_PROXY"].strip()
        proxies = {"http": proxy, "https": proxy}
    origin = _poster_origin or (tmdb.cloud_image_origin() if tmdb.using_cloud() else tmdb.image_origin())
    headers = {}
    if tmdb.using_cloud() and origin.rstrip("/") == tmdb.cloud_image_origin().rstrip("/"):
        from services import cloud_account
        headers = cloud_account.device_headers()
    try:
        client = cloud_http if headers else requests
        response = client.get(f"{origin}/{key}", headers=headers, proxies=proxies, timeout=TIMEOUT)
    except requests.RequestException:
        return None
    kind = response.headers.get("Content-Type", "")
    if response.status_code != 200 or not kind.startswith("image/"):
        return None
    if len(_poster_cache) >= POSTER_CACHE_LIMIT:
        _poster_cache.pop(next(iter(_poster_cache)))
    _poster_cache[key] = (response.content, kind)
    return _poster_cache[key]


def test_llm(form: dict) -> dict:
    from services.settings import FIELDS

    options = {}
    for name, argument in (("LLM_API", "api"), ("LLM_THINKING", "thinking")):
        if name in form:
            try:
                options[argument] = FIELDS[name].clean(form[name]) or ""
            except ValueError as error:
                raise SetupError(str(error)) from error
    base = _field(form, "LLM_BASE_URL")
    key, model = _field(form, "LLM_API_KEY"), _field(form, "LLM_MODEL")
    if not key and llm.using_cloud():
        try:
            result = llm.probe_cloud()
        except llm.LlmError as error:
            return {"ok": False, "message": str(error)}
        except requests.RequestException as error:
            return {"ok": False, "message": _network_message(error, "云端 AI")}
        rem = (result.get("quota") or {}).get("remaining")
        details = ["云端托管 AI", result["model"], f"{result['elapsed']:g} 秒"]
        if rem is not None:
            details.append(f"剩余 {rem} 次")
        return {"ok": True, "message": "已连接", "details": details, "warnings": []}
    if not base:
        raise SetupError("请选择平台或填写接口地址。")
    base = _url(base, "接口地址")
    if not key or not model:
        raise SetupError("请填写 API Key 和模型名称。")
    details, warnings = [], []
    try:
        response = requests.get(base.rstrip("/") + "/models", headers={"Authorization": f"Bearer {key}"},
                                timeout=TIMEOUT)
    except requests.RequestException as error:
        return {"ok": False, "message": _network_message(error, "接口") + "请检查接口地址。"}
    if response.status_code in (401, 403):
        return {"ok": False, "message": "API Key 无效或没有权限。"}
    if response.status_code == 200:
        try:
            names = {str(item.get("id", "")).removeprefix("models/") for item in response.json().get("data") or []}
        except (ValueError, AttributeError):
            names = set()
        if names and model not in names:
            warnings.append(f"模型列表里没有“{model}”，请核对名称（区分大小写）。")
    # 真实发一次极小的 JSON 请求：能发现余额不足、模型名错误、不支持 JSON 模式等问题。
    try:
        result = llm.probe(base, key, model, **options)
    except llm.LlmError as error:
        return {"ok": False, "message": str(error), "warnings": warnings}
    except requests.RequestException as error:
        return {"ok": False, "message": _network_message(error, "接口") + "请稍后重试。", "warnings": warnings}
    except ValueError as error:
        return {"ok": True, "message": "已连接", "details": ["接口可访问"],
                "warnings": [*warnings, f"测试请求未返回有效 JSON（{error}），识别时可能失败。"]}
    details.append(f"{'Responses API' if result['api'] == 'responses' else 'Chat Completions'} · "
                   f"{result['elapsed']:g} 秒")
    if result["provider"] == "deepseek":
        details.append("已关闭思考模式，按并发限流" if result["thinking"] == "none"
                       else f"思考模式：{result['thinking']}，按并发限流")
    return {"ok": True, "message": "已连接", "details": details, "warnings": warnings}


def test_mdblist(form: dict) -> dict:
    from services import cloud_account

    key = _field(form, "MDBLIST_APIKEY")
    if not key and cloud_account.can_use_mdblist_cloud():
        try:
            response = cloud_http.get(
                f"{cloud_account.gateway_url()}/v1/ratings/tt0816692",
                headers=cloud_account.device_headers(),
                timeout=TIMEOUT,
            )
        except requests.RequestException as error:
            return {"ok": False, "message": _network_message(error, "云端评分服务")}
        if response.status_code != 200:
            return {"ok": False, "message": f"云端评分服务返回错误（HTTP {response.status_code}）。"}
        return {"ok": True, "message": "已连接", "details": ["云端共享缓存（Plus）"]}
    if not key:
        raise SetupError("请填写 MDBList API Key。")
    try:
        response = requests.get("https://mdblist.com/api/", params={"apikey": key, "i": "tt0816692"}, timeout=TIMEOUT)
        payload = response.json()
    except (requests.RequestException, ValueError) as error:
        return {"ok": False, "message": _network_message(error, " MDBList") if isinstance(error, requests.RequestException)
                else "MDBList 返回了无法识别的内容。"}
    if response.status_code != 200 or payload.get("response") is False or payload.get("error"):
        return {"ok": False, "message": "API Key 无效。"}
    return {"ok": True, "message": "已连接", "details": ["每天可查询 1000 次"]}


def test_ffprobe(form: dict) -> dict:
    configured = _field(form, "FFPROBE_PATH")
    if configured:
        try:
            result = subprocess.run([configured, "-version"], capture_output=True, text=True, timeout=8,
                                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        except (OSError, subprocess.TimeoutExpired):
            return {"ok": False, "message": "无法运行这个 ffprobe，请检查路径。"}
        if result.returncode != 0:
            return {"ok": False, "message": "这个程序不是可用的 ffprobe。"}
        match = re.search(r"ffprobe version (\S+)", (result.stdout.splitlines() or [""])[0])
        return {"ok": True, "message": "可以使用", "details": [f"ffprobe {match.group(1)}" if match else configured]}
    status = ffprobe_status()
    if not status["ok"]:
        return {"ok": False, "message": "没有找到 ffprobe：请安装 FFmpeg 并加入 PATH，或填写程序路径。"}
    return {"ok": True, "message": "可以使用",
            "details": [f"ffprobe {status['version']}" if status["version"] else status["path"],
                        "随安装包提供" if status["bundled"] else status["path"]]}


def test_player(form: dict) -> dict:
    from connectors import player

    overrides = {name: _field(form, name) for name in ("PLAYER", "PLAYER_PATH", "MPC_PATH") if name in form}
    try:
        kind, path = player.resolve_player(overrides)
    except player.PlayerNotFound as error:
        return {"ok": False, "message": str(error)}
    name = player.label(kind)
    if kind == "system":
        return {"ok": True, "message": "将用系统默认程序打开", "details": ["没有找到 IINA、mpv 等播放器"],
                "warnings": ["系统默认程序无法记录观看进度。"]}
    details, warnings = [f"已找到 {name}"], []
    if player.is_bundled(path):
        details = ["随安装包提供的 mpv", "可以记录观看进度"]
    elif kind == "mpc-hc":
        web = _url(_field(form, "MPC_WEB_URL") or os.environ.get("MPC_WEB_URL") or "http://127.0.0.1:13579", "Web 接口")
        try:
            requests.get(web + "/variables.html", timeout=2)
            details.append("Web 接口已开启")
        except requests.RequestException:
            warnings.append("Web 接口没有响应：MPC-HC 未运行或未开启“Web 界面”，播放时无法记录进度。")
    elif kind in player.TRACKS_PROGRESS:
        details.append("可以记录观看进度")
    else:
        warnings.append(f"{name}无法记录观看进度。")
    return {"ok": True, "message": "可以播放", "details": details, "warnings": warnings}


TESTS = {"tmdb": test_tmdb, "llm": test_llm, "llm-models": llm_models, "mdblist": test_mdblist,
         "ffprobe": test_ffprobe, "player": test_player}


def run_test(service: str, form: dict) -> dict:
    if service not in TESTS:
        raise SetupError("未知的测试项。")
    return TESTS[service](form if isinstance(form, dict) else {})


# ---------------------------------------------------------------- 保存


def _ai_updates(form: dict) -> dict[str, str | None]:
    if not form.get("ai_enabled"):
        return dict(LLM_BASE_URL=None, LLM_API_KEY=None, LLM_MODEL=None, LLM_RPM=None)
    base = _url(_field(form, "LLM_BASE_URL"), "AI 接口地址") if _field(form, "LLM_BASE_URL") else ""
    key, model = _field(form, "LLM_API_KEY"), _field(form, "LLM_MODEL")
    if not (base and key and model):
        raise SetupError("启用 AI 识别需要填写接口地址、API Key 和模型名称。")
    rpm = _field(form, "LLM_RPM")
    if llm.provider(base) == "deepseek":
        base = re.sub(r"/v1/?$", "", base.rstrip("/"))  # 官方地址不带 /v1
        rpm = ""  # DeepSeek 不限每分钟次数，只限并发
    elif rpm and (not rpm.isdigit() or not 1 <= int(rpm) <= 1000):
        raise SetupError("每分钟请求上限需要是 1–1000 的整数。")
    return dict(LLM_BASE_URL=base, LLM_API_KEY=key, LLM_MODEL=model, LLM_RPM=rpm or None)


def save(form: dict, database: Path) -> dict:
    """写入 .env、立即生效，并在首次使用时建好空媒体库。"""
    if not isinstance(form, dict):
        raise SetupError("提交的数据格式不正确。")
    from models import drive_store
    if not any(row["enabled"] for row in drive_store.list_drives()):
        raise SetupError("请至少添加一个网盘。")
    roots = form.get("scan_roots", [])
    if not isinstance(roots, list):
        raise SetupError("请选择有效的影视目录。")
    automatic = form.get("auto_import_roots", [])
    if not isinstance(automatic, list) or any(not isinstance(path, str) or path not in roots for path in automatic):
        raise SetupError("自动导入只能用于已选中的影视目录。")
    if roots:
        from services.media_discovery import canonical_path
        try:
            roots = list(dict.fromkeys(canonical_path(path) for path in roots))
        except ValueError as error:
            raise SetupError("请选择有效的影视目录。") from error
    updates: dict[str, str | None] = {}
    token = _field(form, "TMDB_TOKEN")
    proxy = _field(form, "TMDB_PROXY")
    if not tmdb.resolve_token_source(token, not proxy and tmdb.using_cloud()):
        raise SetupError("请登录 MovieDB 或填写自己的 TMDB 密钥。")
    updates["TMDB_TOKEN"] = token or None
    updates["TMDB_PROXY"] = _url(proxy, "代理地址") if proxy else None
    # 检测时选中的备用官方域名写入 .env，下次启动直接用它（连不上时仍会自动换回另一个）。
    active = tmdb.api_origin()
    if not os.environ.get("TMDB_API_ORIGIN", "").strip() and active != tmdb.DEFAULT_API_ORIGIN:
        updates["TMDB_API_ORIGIN"] = active
    if form.get("image_proxy"):
        updates["TMDB_IMAGE_ORIGIN"] = tmdb.WSRV_IMAGE_ORIGIN

    # AI 识别与 MDBList 已移出首次引导（改在设置页开启）；表单带了开关时才处理，避免清掉已有配置。
    if "ai_enabled" in form:
        updates.update(_ai_updates(form))
    if "mdblist_enabled" in form:
        key = _field(form, "MDBLIST_APIKEY")
        if form.get("mdblist_enabled") and not key:
            raise SetupError("启用 MDBList 评分需要填写 API Key。")
        updates["MDBLIST_APIKEY"] = key if form.get("mdblist_enabled") else None
    if not os.environ.get("FLASK_SECRET_KEY", "").strip():
        updates["FLASK_SECRET_KEY"] = secrets.token_hex(32)
    ffprobe = ffprobe_status()
    if ffprobe["ok"] and ffprobe["bundled"]:
        updates["FFPROBE_PATH"] = ffprobe["path"]

    if roots:
        from models import local_store
        local_store.add_roots(database, roots, auto_import_roots=automatic)
    created = ensure_library(database)
    env_file.update(ENV_PATH, updates, template=EXAMPLE_PATH)
    for name, value in updates.items():
        if value is None:
            os.environ.pop(name, None)
        else:
            os.environ[name] = value
    media_source.forget()
    throttle.reset()
    return {"ok": True, "library_created": created, "secret_key": updates.get("FLASK_SECRET_KEY")}
