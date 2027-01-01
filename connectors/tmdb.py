"""TMDB metadata and artwork connector."""

import logging
import os
import re
import hashlib
import shutil
import tempfile
from collections import OrderedDict
from concurrent.futures import Future
from copy import deepcopy
from pathlib import Path
from threading import Lock, local
from time import monotonic

import requests

from connectors import cloud_http, throttle
from services import env_file, paths

DEFAULT_API_ORIGIN = "https://api.themoviedb.org/3"
# 官方备用域名：国内 api.themoviedb.org 常被 DNS 污染，api.tmdb.org 大多能直连。
OFFICIAL_API_ORIGINS = (DEFAULT_API_ORIGIN, "https://api.tmdb.org/3")
DEFAULT_IMAGE_ORIGIN = "https://image.tmdb.org/t/p"
# 公共图片 CDN（第三方），image.tmdb.org 受干扰时由用户选择启用。
WSRV_IMAGE_ORIGIN = "https://wsrv.nl/?url=https://image.tmdb.org/t/p"

# 安装包打包时由 CI 写入 connectors/tmdb_builtin.py（Git 忽略）；源码运行没有内置密钥。
try:
    from connectors.tmdb_builtin import TOKEN as BUILTIN_TOKEN
except ImportError:
    BUILTIN_TOKEN = ""

_active_origin: str | None = None


def configured_api_origin() -> str:
    return (os.environ.get("TMDB_API_ORIGIN", "").strip() or DEFAULT_API_ORIGIN).rstrip("/")


def using_cloud() -> bool:
    """已登录云服务且未自配代理或自定义镜像地址时，走官方 TMDB 加速通道。"""
    from services import cloud_account

    return cloud_account.can_use_tmdb_cloud()


def cloud_api_origin() -> str:
    from services import cloud_account

    return f"{cloud_account.gateway_url()}/v1/tmdb/api"


def cloud_image_origin() -> str:
    from services import cloud_account

    return f"{cloud_account.gateway_url()}/v1/tmdb/img"


def api_origin() -> str:
    """每次读取环境变量：设置页修改接口地址后立即生效。

    配置的是官方域名时，若本次运行中已切换到另一个官方域名，沿用切换后的；自定义镜像不做切换。
    """
    configured = configured_api_origin()
    if _active_origin and configured in OFFICIAL_API_ORIGINS:
        return _active_origin
    return configured


def alternate_origin(origin: str) -> str | None:
    if origin not in OFFICIAL_API_ORIGINS:
        return None
    return next(item for item in OFFICIAL_API_ORIGINS if item != origin)


def use_origin(origin: str | None) -> None:
    """记住本次运行可用的官方域名（不写入 .env）；None 表示恢复按配置。"""
    global _active_origin
    _active_origin = origin if origin in OFFICIAL_API_ORIGINS else None


def image_origin() -> str:
    return (os.environ.get("TMDB_IMAGE_ORIGIN", "").strip() or DEFAULT_IMAGE_ORIGIN).rstrip("/")


LANGUAGE = "zh-CN"
IMAGE_LANGUAGE = "zh,null"
REQUEST_TIMEOUT = 20
# 接口请求：连接阶段快速失败，以便换用备用域名。
API_TIMEOUT = (6, REQUEST_TIMEOUT)
V3_API_KEY = re.compile(r"[0-9a-f]{32}")
ARTWORK_LIMIT = 5
CAST_LIMIT = 24
DOWNLOAD_ATTEMPTS = 3
# append_to_response 官方上限为 20 项。
APPEND_LIMIT = 20
from models.identifiers import (
    IMDB_ID_PATTERN,
    is_imdb_id,
    is_local_id,
    parse_local_episode_id,
    parse_tmdb_episode_id,
    parse_tmdb_root_id,
    tmdb_episode_id,
    tmdb_movie_id,
    tmdb_series_id,
)

TITLE_ID_PATTERN = IMDB_ID_PATTERN
# 中文名按地区回退，与原 IMDb 别名的 CN → TW → HK 顺序一致。
CHINESE_REGIONS = ("CN", "TW", "HK", "SG")
# TMDB 分类 ID → 库内沿用的 IMDb 英文分类；TV Movie 等无对应项的分类不写入。
GENRE_NAMES = {
    28: ("Action",), 12: ("Adventure",), 16: ("Animation",), 35: ("Comedy",),
    80: ("Crime",), 99: ("Documentary",), 18: ("Drama",), 10751: ("Family",),
    14: ("Fantasy",), 36: ("History",), 27: ("Horror",), 10402: ("Music",),
    9648: ("Mystery",), 10749: ("Romance",), 878: ("Sci-Fi",), 53: ("Thriller",),
    10752: ("War",), 37: ("Western",),
    10759: ("Action", "Adventure"), 10762: ("Family",), 10763: ("News",),
    10764: ("Reality-TV",), 10765: ("Sci-Fi", "Fantasy"), 10766: ("Drama",),
    10767: ("Talk-Show",), 10768: ("War",),
}
# 与 library.db 现存数据约定一致：poster 存 w500，backdrop/logo 存 original
POSTER_SIZE = "w500"
PROFILE_SIZE = "w342"
# local_path 形如 images/tt0816692/posters/1.jpg，去掉该前缀即相对 image_root
LOCAL_PATH_PREFIX = "images"
DEFAULT_IMAGE_ROOT = paths.IMAGE_ROOT

logger = logging.getLogger(__name__)
_image_lock = Lock()
_image_cache = OrderedDict()
_image_directory = None

# 短时、有界缓存；同一键的并发请求共用一个 Future，失败不缓存。
CACHE_TTL = 600
CACHE_LIMIT = 2048  # 一次扫描几百个目录、每个 1–3 个搜索词，太小会在同一轮内反复请求
_cache = OrderedDict()
_pending = {}
_cache_lock = Lock()


def _remember(key, value):
    with _cache_lock:
        _cache[key] = (monotonic() + CACHE_TTL, value)
        _cache.move_to_end(key)
        while len(_cache) > CACHE_LIMIT:
            _cache.popitem(last=False)


def _cached(key, fetch):
    with _cache_lock:
        entry = _cache.get(key)
        if entry and entry[0] > monotonic():
            _cache.move_to_end(key)
            return entry[1]
        future = _pending.get(key)
        owner = future is None
        if owner:
            future = _pending[key] = Future()
    if not owner:
        return future.result()
    try:
        value = fetch()
        _remember(key, value)
        future.set_result(value)
        return value
    except Exception as error:
        future.set_exception(error)
        raise
    finally:
        with _cache_lock:
            _pending.pop(key, None)


def search_media(query: str, media_type: str, page: int = 1) -> dict:
    def fetch():
        with _session() as session:
            return _get(session, f"/search/{media_type}", {
                "query": query, "page": page, "language": LANGUAGE,
                "include_adult": "false",
            })
    return _cached(("search", media_type, query, LANGUAGE, page), fetch)


def search_multi(query: str, page: int = 1) -> dict:
    """一次请求同时搜索电影和剧集（结果里带 media_type，另含人物，需由调用方过滤）。"""
    def fetch():
        with _session() as session:
            return _get(session, "/search/multi", {
                "query": query, "page": page, "language": LANGUAGE,
                "include_adult": "false",
            })
    return _cached(("search", "multi", query, LANGUAGE, page), fetch)


def clear_cache():
    with _cache_lock:
        _cache.clear()


def fetch_title_summary(media_type: str, tmdb_id: int) -> dict:
    """搜索结果选中后取 IMDb ID（缺失时降级为 tmdb-* 兜底主键）、中文名和年份（一次详情请求）。"""
    def fetch():
        with _session() as session:
            return _get(session, f"/{media_type}/{tmdb_id}", {
                "language": LANGUAGE, "append_to_response": "external_ids",
            })
    detail = _cached(("summary", media_type, tmdb_id), fetch)
    date = detail.get("release_date" if media_type == "movie" else "first_air_date")
    raw_imdb = (detail.get("external_ids") or {}).get("imdb_id") or ""
    has_imdb = is_imdb_id(raw_imdb)
    title_id = raw_imdb if has_imdb else (tmdb_movie_id(tmdb_id) if media_type == "movie" else tmdb_series_id(tmdb_id))
    return {
        "title_id": title_id,
        "has_imdb_id": has_imdb,
        "title_type": "movie" if media_type == "movie" else "series",
        "display_title": detail.get("title" if media_type == "movie" else "name") or "",
        "start_year": _year(date),
        "original_name": detail.get("original_title" if media_type == "movie" else "original_name") or "",
        "origin_country": detail.get("origin_country") or [item["iso_3166_1"] for item in detail.get("production_countries", []) if item.get("iso_3166_1")],
        "overview": (detail.get("overview") or "")[:1000],
    }


def fetch_person(person_id: int) -> dict:
    """取人物资料、合并作品与外部 ID。中文简介为空时回退英文简介。"""
    params = {
        "language": LANGUAGE,
        "append_to_response": "combined_credits,external_ids",
    }
    with _session() as session:
        try:
            detail = _get(session, f"/person/{int(person_id)}", params)
        except requests.HTTPError as error:
            status = error.response.status_code if error.response is not None else 0
            if status not in (400, 403, 404) and status < 500:
                raise
            fallback = _direct_fallback_get(f"/person/{int(person_id)}", params)
            if fallback is None:
                raise
            fallback.raise_for_status()
            detail = fallback.json()
        if not str(detail.get("biography") or "").strip():
            english_params = {"language": "en-US"}
            try:
                english = _get(session, f"/person/{int(person_id)}", english_params)
            except requests.HTTPError:
                fallback = _direct_fallback_get(f"/person/{int(person_id)}", english_params)
                english = fallback.json() if fallback is not None and fallback.ok else {}
            biography = str((english or {}).get("biography") or "").strip()
            if biography:
                detail = {**detail, "biography": biography}
    return detail


def download_textless_poster(media_type: str, tmdb_id: int, destination: Path) -> bool:
    """只接受 TMDB 明确标为无语言的竖图，避免在带片名的海报上再叠标志。"""
    with _session() as session:
        images = _get(session, f"/{media_type}/{tmdb_id}/images", {"include_image_language": "null"})
        candidates = [
            image for image in (images.get("posters") or [])
            if image.get("iso_639_1", "") is None
            and image.get("file_path")
            and (image.get("height") or 0) > (image.get("width") or 0)
        ]
        if not candidates:
            return False
        candidates.sort(key=lambda image: (-(image.get("vote_average") or 0), -(image.get("vote_count") or 0)))
        url = f"{image_origin()}/w780/{candidates[0]['file_path'].lstrip('/')}"
        _fetch_image(session, url, destination, attempts=1, timeout=(4, 8))
        return True


def chinese_search_poster(media_type: str, tmdb_id: int) -> str | None:
    def fetch():
        with _session() as session:
            payload = _get(session, f"/{media_type}/{tmdb_id}/images", {"include_image_language": "zh,null,en"})
        posters = payload.get("posters") or []
        posters.sort(key=lambda image: (image.get("iso_639_1") != "zh", -(image.get("vote_average") or 0)))
        return posters[0]["file_path"] if posters else None
    return _cached(("search_poster", media_type, tmdb_id), fetch)


def download_search_poster(media_type: str, tmdb_id: int, destination: Path) -> bool:
    """候选作品还没有库内图片，缩略图复用正式入库的图片通道。"""
    path = chinese_search_poster(media_type, tmdb_id)
    if not path or not re.fullmatch(r"/?[A-Za-z0-9_-]+\.(?:jpg|jpeg|png|webp)", path):
        return False
    url = _download_url({"remote_path": f"{image_origin()}/w185/{path.lstrip('/')}"})
    _fetch_image(_image_session(), url, destination, attempts=1, timeout=(4, 8))
    return True


def remember_media_identity(imdb_id: str, media_type: str, tmdb_id: int):
    """复用已确认的 IMDb → TMDB 映射，避免导入时重复 find。"""
    _remember(("find", imdb_id, LANGUAGE), (media_type, {"id": tmdb_id}))


def user_token() -> str:
    """用户自己填写的 TMDB_TOKEN：优先环境变量，回退数据目录的 .env；没有则返回空串。"""
    token = os.environ.get("TMDB_TOKEN", "").strip()
    if token:
        return token

    return env_file.read(paths.ENV_PATH).get("TMDB_TOKEN", "")


def resolve_token_source(token: str, cloud_available: bool) -> str:
    """设置与首次引导共用。未提供自备密钥时优先云服务，其次使用内置密钥。"""
    if token:
        return "user"
    if cloud_available:
        return "cloud"
    return "builtin" if BUILTIN_TOKEN else ""


def token_source() -> str:
    return resolve_token_source(user_token(), using_cloud())


def _token() -> str:
    token = user_token() or BUILTIN_TOKEN
    if not token:
        raise RuntimeError(f"未配置 TMDB 密钥（环境变量 TMDB_TOKEN 或 {paths.ENV_PATH}）。")
    return token


def auth(token: str) -> tuple[dict, dict]:
    """返回 (请求头, 查询参数)：32 位十六进制是 v3 API Key，其余按 API 读访问令牌（Bearer）。"""
    if V3_API_KEY.fullmatch(token):
        return {}, {"api_key": token}
    return {"Authorization": f"Bearer {token}"}, {}


def _session() -> requests.Session:
    if using_cloud():
        from services import cloud_account
        session = cloud_http.Session()
        session.headers.update({"accept": "application/json", **cloud_account.device_headers()})
        session._moviedb_cloud = True
        return session
    session = requests.Session()
    headers, params = auth(_token())
    session.headers.update({"accept": "application/json", **headers})
    session.params.update(params)
    # 只对 TMDB（接口与图片）走代理，本机 AList 等请求不受影响。
    proxy = os.environ.get("TMDB_PROXY", "").strip()
    if proxy:
        session.proxies.update({"http": proxy, "https": proxy})
    return session


def _direct_fallback_get(endpoint: str, params: dict, *, timeout=API_TIMEOUT, attempts=None) -> requests.Response | None:
    """云端 TMDB 通道临时异常时，如本机存在用户/内置密钥则自动回退直连官方域名。"""
    token = user_token() or BUILTIN_TOKEN
    if not token:
        return None
    headers, auth_params = auth(token)
    headers["accept"] = "application/json"
    merged_params = {**auth_params, **params}
    # 发生过切换时优先复用已连通的官方域名，避免每一页都重新等待主域名超时。
    preferred = api_origin()
    for origin in sorted(OFFICIAL_API_ORIGINS, key=lambda url: url != preferred):
        try:
            resp = throttle.call("tmdb", lambda o=origin: requests.get(
                o + endpoint, headers=headers, params=merged_params, timeout=timeout
            ), attempts=attempts)
            if resp.status_code < 500:
                use_origin(origin)
                return resp
        except (requests.ConnectionError, requests.Timeout):
            continue
    return None


def _get(session: requests.Session, endpoint: str, params: dict) -> dict:
    def request(base: str):
        return throttle.call("tmdb", lambda: session.get(base + endpoint, params=params, timeout=API_TIMEOUT))

    # Cache remote responses independently of the set of locally known episode
    # IDs: committing one chunk must not refetch every season for the next chunk.
    use_cloud = getattr(session, "_moviedb_cloud", False) is True or using_cloud()
    cache_origin = cloud_api_origin() if use_cloud else configured_api_origin()

    def fetch():
        if use_cloud:
            try:
                response = request(cloud_api_origin())
                if response.status_code < 500:
                    response.raise_for_status()
                    return response.json()
            except (requests.ConnectionError, requests.Timeout):
                response = None
            fallback = _direct_fallback_get(endpoint, params)
            if fallback is not None:
                logger.info("云端 TMDB 通道暂时不可用，已自动回退直连官方接口")
                fallback.raise_for_status()
                return fallback.json()
            if response is not None:
                response.raise_for_status()
            raise requests.ConnectionError("云端 TMDB 通道连接失败。")

        origin = api_origin()
        try:
            response = request(origin)
        except (requests.ConnectionError, requests.Timeout):
            alternate = alternate_origin(origin)
            if not alternate:
                raise
            response = request(alternate)
            if _active_origin != alternate:
                logger.info("TMDB 改用 %s（%s 无法连接）", alternate, origin)
            use_origin(alternate)
        response.raise_for_status()
        return response.json()
    return deepcopy(_cached(("response", cache_origin, endpoint, tuple(sorted(params.items()))), fetch))




# ---------------------------------------------------------------- TMDB 请求


def find_media(session: requests.Session, imdb_id: str) -> tuple[str, dict]:
    """用 IMDb ID 换取媒体类型（movie/tv/episode）与 find 结果首条。"""
    return _cached(("find", imdb_id, LANGUAGE), lambda: _find_media(session, imdb_id))


def _find_media(session: requests.Session, imdb_id: str) -> tuple[str, dict]:
    payload = _get(
        session,
        f"/find/{imdb_id}",
        {"external_source": "imdb_id", "language": LANGUAGE},
    )

    for media_type, key in (
        ("movie", "movie_results"),
        ("tv", "tv_results"),
        ("episode", "tv_episode_results"),
    ):
        results = payload.get(key) or []
        if results:
            return media_type, results[0]

    raise ValueError(f"TMDB 中未找到 {imdb_id} 对应的电影、剧集或单集。")



def fetch_detail(
    session: requests.Session,
    media_type: str,
    tmdb_id: int,
    append: str = "",
) -> dict:
    """请求详情端点，可选挂载 append_to_response 子资源。"""
    params = {
        "language": LANGUAGE,
        "include_image_language": IMAGE_LANGUAGE,
        "append_to_response": append,
    }
    return _get(session, f"/{media_type}/{tmdb_id}", params)


def _append_chunks(session: requests.Session, tmdb_id: int, keys: list[str]) -> dict:
    """按 20 项一组挂载剧集子资源，合并返回 {key: payload}。"""
    merged = {}
    for start in range(0, len(keys), APPEND_LIMIT):
        chunk = keys[start:start + APPEND_LIMIT]
        detail = fetch_detail(session, "tv", tmdb_id, append=",".join(chunk))
        merged.update({key: detail[key] for key in chunk if detail.get(key)})
    return merged


def fetch_seasons(
    session: requests.Session, tmdb_id: int, seasons: list[dict]
) -> list[dict]:
    """挂载所有有单集的季，返回季 payload 列表。"""
    keys = [
        f"season/{int(season['season_number'])}"
        for season in seasons
        if season.get("episode_count", 0) > 0 and season.get("season_number") is not None
    ]
    payloads = _append_chunks(session, tmdb_id, keys)
    return [payloads[key] for key in keys if key in payloads]


def fetch_episode_ids(
    session: requests.Session, tmdb_id: int, positions: list[tuple[int, int]]
) -> dict[tuple[int, int], str]:
    """批量取单集 IMDb ID；没有 IMDb ID 的单集不返回。"""
    keys = {f"season/{s}/episode/{e}/external_ids": (s, e) for s, e in positions}
    payloads = _append_chunks(session, tmdb_id, list(keys))
    ids = {}
    for key, position in keys.items():
        imdb_id = (payloads.get(key) or {}).get("imdb_id") or ""
        if TITLE_ID_PATTERN.fullmatch(imdb_id):
            ids[position] = imdb_id
    return ids


# ---------------------------------------------------------------- 纯转换


def _suffix(file_path: str) -> str:
    suffix = Path(file_path).suffix.lower()
    return suffix if suffix in {".jpg", ".jpeg", ".png", ".webp", ".svg"} else ".jpg"


def _year(value) -> int | None:
    value = str(value or "")[:4]
    return int(value) if value.isdigit() else None


def _genres(details: dict) -> str | None:
    names = [
        name
        for genre in details.get("genres") or []
        for name in GENRE_NAMES.get(genre.get("id"), ())
    ]
    return ",".join(dict.fromkeys(names)) or None


def _translations(details: dict, key: str) -> dict[tuple, str]:
    names = {}
    for item in (details.get("translations") or {}).get("translations") or []:
        value = ((item.get("data") or {}).get(key) or "").strip()
        if value:
            names.setdefault((item.get("iso_639_1"), item.get("iso_3166_1")), value)
    return names


def build_title_basic(details: dict, title_id: str, title_type: str) -> dict:
    """组装电影或剧集的 title_basic 行；IMDb 评分由调用方另行填入。"""
    key = "title" if title_type == "movie" else "name"
    original = details.get(f"original_{key}") or None
    names = _translations(details, key)
    chinese = next((names[("zh", region)] for region in CHINESE_REGIONS if ("zh", region) in names), None)
    english = names.get(("en", "US")) or next(
        (value for (language, _), value in names.items() if language == "en"), None
    )
    if title_type == "movie":
        start_year = _year(details.get("release_date"))
        end_year = None
        runtime = details.get("runtime") or None
    else:
        start_year = _year(details.get("first_air_date"))
        # last_air_date 不是停播年份，只在已完结时写入。
        ended = details.get("status") in ("Ended", "Canceled")
        end_year = _year(details.get("last_air_date")) if ended else None
        runtime = next(iter(details.get("episode_run_time") or []), None) or None
    return {
        "title_id": title_id,
        "tmdb_id": int(details["id"]),
        "title_type": title_type,
        "primary_title": english or original or details.get(key),
        "original_title": original,
        "original_language": details.get("original_language"),
        "display_title": chinese or details.get(key) or original or title_id,
        "is_adult": int(bool(details.get("adult"))),
        "start_year": start_year,
        "end_year": end_year,
        "runtime_minutes": runtime,
        "genres": _genres(details),
        "overview": details.get("overview") or None,
        "tagline": details.get("tagline") or None,
        "average_rating": None,
        "num_votes": None,
    }


def _pick_images(images: list[dict], languages: tuple, *, fallback: bool = False) -> list[dict]:
    """按语言过滤图片，可选在无命中时回退到全部。"""
    matched = [
        image for image in images if image.get("file_path") and image.get("iso_639_1") in languages
    ]
    if not matched and fallback:
        matched = [image for image in images if image.get("file_path")]
    return matched


def _artwork_rows(
    title_id: str,
    artwork_type: str,
    image_key: str,
    picked: list[dict],
    local_prefix: str,
    size: str = "original",
) -> list[dict]:
    """把一类图片转成 title_artwork 行，最多 ARTWORK_LIMIT 条。"""
    rows = []
    for position, image in enumerate(picked[:ARTWORK_LIMIT], 1):
        file_path = image["file_path"]
        rows.append(
            {
                "title_id": title_id,
                "artwork_type": artwork_type,
                "position": position,
                "remote_path": f"{image_origin()}/{size}/{file_path.lstrip('/')}",
                "local_path": f"{local_prefix}/{image_key}/{position}{_suffix(file_path)}",
            }
        )
    return rows


def build_title_artwork(imdb_id: str, images: dict) -> list[dict]:
    """中文海报 ×5、纯图 backdrop ×5、中文 logo ×5。目录以 Title ID 命名。"""
    posters = _pick_images(images.get("posters") or [], ("zh",), fallback=True)
    backdrops = _pick_images(images.get("backdrops") or [], (None,))
    logos = _pick_images(images.get("logos") or [], ("zh",), fallback=True)

    local_prefix = f"{LOCAL_PATH_PREFIX}/{imdb_id}"

    return (
        _artwork_rows(imdb_id, "poster", "posters", posters, local_prefix, POSTER_SIZE)
        + _artwork_rows(imdb_id, "landscape_poster", "backdrops", backdrops, local_prefix)
        + _artwork_rows(imdb_id, "logo", "logos", logos, local_prefix)
    )


def build_title_cast(title_id: str, cast: list[dict]) -> list[dict]:
    """组装详情页使用的前 24 位演员和单张人物图。"""
    rows = []
    seen = set()
    for person in cast:
        person_id = person.get("id")
        name = (person.get("name") or "").strip()
        if not person_id or not name or person_id in seen:
            continue
        seen.add(person_id)
        profile_path = person.get("profile_path")
        characters = list(
            dict.fromkeys(
                role["character"].strip()
                for role in person.get("roles") or []
                if role.get("character") and role["character"].strip()
            )
        )
        rows.append(
            {
                "title_id": title_id,
                "tmdb_person_id": int(person_id),
                "name": name,
                "character_name": (
                    " / ".join(characters)
                    or (person.get("character") or "").strip()
                    or None
                ),
                "cast_order": int(person.get("order", len(rows))),
                "remote_path": (
                    f"{image_origin()}/{PROFILE_SIZE}/{profile_path.lstrip('/')}"
                    if profile_path
                    else None
                ),
                "local_path": (
                    f"{LOCAL_PATH_PREFIX}/people/{person_id}{_suffix(profile_path)}"
                    if profile_path
                    else None
                ),
            }
        )
        if len(rows) == CAST_LIMIT:
            break
    return rows


def build_episode(episode: dict, series: dict, episode_title_id: str) -> dict:
    """组装单集的 title_basic 行与 still；series 为父剧集的 title_basic 行。

    still 的 local_path 为 images/{series_title_id}/{episode_title_id}-still{ext}。
    """
    season_number = episode.get("season_number")
    episode_number = episode.get("episode_number")
    still_path = episode.get("still_path")
    name = (episode.get("name") or "").strip() or f"第 {episode_number} 集"
    artwork = []
    if still_path:
        artwork.append(
            {
                "title_id": episode_title_id,
                "artwork_type": "still",
                "position": 1,
                "remote_path": still_path,
                "local_path": (
                    f"{LOCAL_PATH_PREFIX}/{series['title_id']}"
                    f"/{episode_title_id}-still{_suffix(still_path)}"
                ),
            }
        )
    return {
        "season_number": season_number,
        "episode_number": episode_number,
        "title_basic": {
            "title_id": episode_title_id,
            "tmdb_id": int(episode["id"]),
            "title_type": "episode",
            "primary_title": name,
            "original_title": None,
            "original_language": series.get("original_language"),
            "display_title": name,
            "is_adult": series.get("is_adult", 0),
            "start_year": _year(episode.get("air_date")),
            "end_year": None,
            "runtime_minutes": episode.get("runtime") or None,
            "genres": series.get("genres"),
            "overview": episode.get("overview") or None,
            "tagline": None,
            "average_rating": None,
            "num_votes": None,
        },
        "title_artwork": artwork,
    }


# ---------------------------------------------------------------- 组装入口


def identify_title(imdb_id: str, session: requests.Session | None = None) -> dict:
    """作品主键（IMDb / TMDB 兜底 / 本地兜底）→ 类型与根作品 ID；单集解析出父剧集 ID 和季集号。"""
    clean = imdb_id.strip()
    local_ep = parse_local_episode_id(clean)
    if local_ep:
        return {"title_type": "episode", "root_id": local_ep[0], "season_number": local_ep[1], "episode_number": local_ep[2]}
    if is_local_id(clean):
        return {"title_type": "series", "root_id": clean}
    tmdb_root = parse_tmdb_root_id(clean)
    if tmdb_root:
        media_type, tmdb_id = tmdb_root
        remember_media_identity(clean, media_type, tmdb_id)
        return {"title_type": "movie" if media_type == "movie" else "series", "root_id": clean}
    tmdb_ep = parse_tmdb_episode_id(clean)
    if tmdb_ep:
        show_id, season_number, episode_number = tmdb_ep
        root_id = tmdb_series_id(show_id)
        return {"title_type": "episode", "root_id": root_id, "season_number": season_number, "episode_number": episode_number}

    own_session = session is None
    session = session or _session()
    try:
        media_type, found = find_media(session, clean)
        if media_type == "movie":
            return {"title_type": "movie", "root_id": clean}
        if media_type == "tv":
            return {"title_type": "series", "root_id": clean}
        show_id = int(found["show_id"])
        series = _cached(
            ("external_ids", "tv", show_id),
            lambda: _get(session, f"/tv/{show_id}/external_ids", {}),
        )
        root_id = series.get("imdb_id") or ""
        if not TITLE_ID_PATTERN.fullmatch(root_id):
            root_id = tmdb_series_id(show_id)
        remember_media_identity(root_id, "tv", show_id)
        return {
            "title_type": "episode",
            "root_id": root_id,
            "season_number": found.get("season_number"),
            "episode_number": found.get("episode_number"),
        }
    finally:
        if own_session:
            session.close()


def _series_episodes(
    session: requests.Session,
    tmdb_id: int,
    series: dict,
    seasons: list[dict],
    known_episode_ids: dict[tuple[int, int], str],
    fallback_episode_ids: dict[tuple[int, int], str] | None = None,
) -> list[dict]:
    """组装剧集单集：库内关系、TMDB 外链与 IMDb 本地索引优先；缺失 IMDb 映射的单集自动分配 tmdb-ep 兜底主键。"""
    episodes = {
        (episode.get("season_number"), episode.get("episode_number")): episode
        for season in seasons
        for episode in season.get("episodes") or []
        if episode.get("season_number") is not None and episode.get("episode_number") is not None
    }
    ids = {position: known_episode_ids[position] for position in episodes if position in known_episode_ids}
    missing = [position for position in episodes if position not in ids]
    used = set(known_episode_ids.values())
    for position, imdb_id in fetch_episode_ids(session, tmdb_id, missing).items():
        if imdb_id in used:
            logger.warning("单集 %s 已对应其他季集，跳过 TMDB 的 S%sE%s", imdb_id, *position)
            continue
        used.add(imdb_id)
        ids[position] = imdb_id
    # 本机关系与 TMDB 外链优先；官方单集表只补当前仍然缺失且不冲突的位置。
    for position, imdb_id in (fallback_episode_ids or {}).items():
        if position not in episodes or position in ids or imdb_id in used or not TITLE_ID_PATTERN.fullmatch(imdb_id):
            continue
        ids[position] = imdb_id
        used.add(imdb_id)
    # 仍缺 IMDb ID 的 TMDB 单集自动生成 tmdb-ep-<show>-s<S>e<E> 兜底主键。
    for position in episodes:
        if position in ids:
            continue
        season_num, ep_num = position
        if season_num < 0 or ep_num < 1:
            continue
        synthetic = tmdb_episode_id(tmdb_id, season_num, ep_num)
        if synthetic in used:
            continue
        ids[position] = synthetic
        used.add(synthetic)
    return [build_episode(episode, series, ids[position]) for position, episode in episodes.items() if position in ids]


def build_media_metadata(
    imdb_id: str,
    session: requests.Session | None = None,
    known_episode_ids: dict[tuple[int, int], str] | None = None,
    fallback_episode_ids: dict[tuple[int, int], str] | None = None,
) -> dict:
    """主入口：电影或剧集 IMDb ID → 与 library.db 对应的完整元数据（不含 IMDb 评分）。

    电影 2 次请求（find + detail 挂载 images/credits/translations）；
    剧集另加 ceil(季数/20) 次季详情，以及 ceil(新单集数/20) 次单集 IMDb ID。
    known_episode_ids 为库内已有的 {(季, 集): 单集 ID}，可省去这些单集的 ID 请求。
    fallback_episode_ids 来自 IMDb 单集表，只补 TMDB 仍缺失的编号；库内关系优先。
    结果缓存 10 分钟，返回副本。
    """
    imdb_id = imdb_id.strip()
    known = dict(known_episode_ids or {})
    fallback = dict(fallback_episode_ids or {})
    key = ("metadata", imdb_id, LANGUAGE, tuple(sorted(known.items())), tuple(sorted(fallback.items())))

    def fetch():
        own_session = session is None
        current = session or _session()
        try:
            return _build_media_metadata(current, imdb_id, known, fallback)
        finally:
            if own_session:
                current.close()

    return deepcopy(_cached(key, fetch))


def _build_media_metadata(session: requests.Session, imdb_id: str, known: dict, fallback=None) -> dict:
    tmdb_root = parse_tmdb_root_id(imdb_id)
    if tmdb_root:
        media_type, tmdb_id = tmdb_root
    else:
        media_type, found = find_media(session, imdb_id)
        if media_type == "episode":
            raise ValueError(f"{imdb_id} 是单集，请使用父剧集的编号。")
        tmdb_id = int(found["id"])
    credits_key = "aggregate_credits" if media_type == "tv" else "credits"
    detail = fetch_detail(
        session,
        media_type,
        tmdb_id,
        append=f"images,{credits_key},translations",
    )
    title = build_title_basic(detail, imdb_id, "movie" if media_type == "movie" else "series")
    metadata = {
        "title_basic": title,
        "title_artwork": build_title_artwork(imdb_id, detail.get("images") or {}),
        "title_cast": build_title_cast(
            imdb_id,
            (detail.get(credits_key) or {}).get("cast") or [],
        ),
        "episodes": [],
    }
    if media_type == "tv":
        seasons = fetch_seasons(session, tmdb_id, detail.get("seasons") or [])
        metadata["episodes"] = _series_episodes(session, tmdb_id, title, seasons, known, fallback)
        metadata["episode_catalog"] = [
            [episode["season_number"], episode["episode_number"]]
            for season in seasons for episode in season.get("episodes", [])
            if episode.get("season_number") is not None and episode.get("episode_number") is not None]
    return metadata


# ---------------------------------------------------------------- 图片下载


def _download_image(session: requests.Session, image_url: str, target_path: Path):
    """Share a completed download even when imports have separate staging dirs."""
    global _image_directory
    from uuid import uuid4
    with _image_lock:
        if _image_directory is None:
            _image_directory = tempfile.TemporaryDirectory(prefix="moviedb-images-")
        entry = _image_cache.get(image_url)
        owner = entry is None
        if owner:
            entry = {"future": Future(), "users": 0, "size": 0,
                     "path": Path(_image_directory.name) / hashlib.sha256(image_url.encode()).hexdigest()}
            _image_cache[image_url] = entry
        entry["users"] += 1
        _image_cache.move_to_end(image_url)
    try:
        if owner:
            try:
                _fetch_image(session, image_url, entry["path"])
                entry["size"] = entry["path"].stat().st_size
                entry["future"].set_result(entry["path"])
            except BaseException as error:
                entry["future"].set_exception(error)
        source = entry["future"].result()
        target_path.parent.mkdir(parents=True, exist_ok=True)
        temporary = target_path.with_name(f".{target_path.name}.{uuid4().hex}.part")
        try:
            shutil.copyfile(source, temporary)
            temporary.replace(target_path)
        finally:
            temporary.unlink(missing_ok=True)
    finally:
        with _image_lock:
            entry["users"] -= 1
            size = sum(item["size"] for item in _image_cache.values())
            for key, item in list(_image_cache.items()):
                failed = item["future"].done() and item["future"].exception() is not None
                if item["users"] == 0 and (failed or len(_image_cache) > 128 or size > 64 * 1024 * 1024):
                    _image_cache.pop(key)
                    item["path"].unlink(missing_ok=True)
                    size -= item["size"]


def clear_image_cache():
    global _image_directory
    with _image_lock:
        _image_cache.clear()
        if _image_directory is not None:
            _image_directory.cleanup()
            _image_directory = None


def image_service(cloud: bool) -> str:
    return "tmdb-cloud-image" if cloud else "tmdb-image"


# 按秒汇总实际收到的图片内容，不计本地缓存复制、缩略图与派生文件。
_transfer_lock = Lock()
_transfer_bytes = {}


def _received(size):
    second = int(monotonic())
    with _transfer_lock:
        for key in list(_transfer_bytes):
            if key < second - 5:
                del _transfer_bytes[key]
        _transfer_bytes[second] = _transfer_bytes.get(second, 0) + size


def image_transfer():
    now = monotonic()
    with _transfer_lock:
        recent = [(t, n) for t, n in _transfer_bytes.items() if t > now - 5]
    rate = sum(n for _, n in recent) / max(1, now - min((t for t, _ in recent), default=now))
    active = sum(throttle.limiter(name).active for name in ("tmdb-image", "tmdb-cloud-image"))
    return {"bytes_per_second": int(rate), "active": active}


def _fetch_image(
    session: requests.Session,
    image_url: str,
    target_path: Path,
    *,
    attempts: int = DOWNLOAD_ATTEMPTS,
    timeout: int | float | tuple[float, float] = REQUEST_TIMEOUT,
):
    """下载单张图片到临时文件后原子替换，带重试。"""
    from uuid import uuid4
    temporary_path = target_path.with_name(f".{target_path.name}.{uuid4().hex}.part")
    target_path.parent.mkdir(parents=True, exist_ok=True)

    last_error = None
    for _ in range(max(1, attempts)):
        try:
            def consume(response):
                response.raise_for_status()
                content_type = response.headers.get("Content-Type", "")
                if not content_type.startswith("image/"):
                    raise ValueError(f"返回的不是图片（{content_type}）")
                with temporary_path.open("wb") as image_file:
                    for chunk in response.iter_content(chunk_size=64 * 1024):
                        if chunk:
                            _received(len(chunk))
                            image_file.write(chunk)
            # 仅向自有云端图片网关发送设备令牌，绝不把任何密钥发给第三方图片 CDN。
            img_headers: dict[str, str | None] = {"Authorization": None}
            cloud = using_cloud() and image_url.startswith(cloud_image_origin() + "/")
            if cloud:
                from services import cloud_account
                img_headers = cloud_account.device_headers()
            throttle.call(
                image_service(cloud),
                lambda: session.get(
                    image_url, timeout=timeout, stream=True,
                    headers=img_headers, params={"api_key": None},
                ),
                consume=consume,
                attempts=1 if attempts <= 1 else None,
            )
            temporary_path.replace(target_path)
            return
        except throttle.RateLimitError:
            temporary_path.unlink(missing_ok=True)
            raise
        except (requests.RequestException, ValueError) as error:
            temporary_path.unlink(missing_ok=True)
            last_error = error

    raise last_error


def _download_url(row: dict) -> str:
    """still 的 remote_path 是裸路径（补 original 尺寸），其余已是完整 URL。

    已开启云端 TMDB 通道且用户未自配自定义图片 CDN 时，将官方图片地址改写为云端 R2 加速地址，
    library.db 中仍保持标准官方路径。
    """
    remote_path = row["remote_path"]
    custom_img_origin = os.environ.get("TMDB_IMAGE_ORIGIN", "").strip()
    use_cloud_img = using_cloud() and not custom_img_origin
    if remote_path.startswith("http"):
        if use_cloud_img and remote_path.startswith(DEFAULT_IMAGE_ORIGIN + "/"):
            return cloud_image_origin() + remote_path[len(DEFAULT_IMAGE_ORIGIN):]
        return remote_path
    base = cloud_image_origin() if use_cloud_img else image_origin()
    return f"{base}/original/{remote_path.lstrip('/')}"


def fetch_remote_artwork(media_type: str, tmdb_id: int) -> dict:
    """Plus 专享：从云端网关拉取 TMDB 全量候选海报、无字封面、剧照与 Logo。"""
    from services import cloud_account

    if media_type not in ("movie", "tv"):
        raise ValueError("作品类型无效。")
    if not cloud_account.active_token():
        raise cloud_account.CloudError("请先登录账号后再使用在线全量海报。", code="unauthorized", status=401)
    url = f"{cloud_account.gateway_url()}/v1/tmdb/artwork/{media_type}/{int(tmdb_id)}"
    try:
        response = throttle.call(
            "tmdb",
            lambda: cloud_http.get(url, headers=cloud_account.device_headers(), timeout=API_TIMEOUT),
        )
    except requests.RequestException as error:
        raise cloud_account.CloudError("无法连接云端图库，请稍后重试。", code="network_error", status=502) from error
    if response.status_code != 200:
        try:
            payload = response.json()
            code = str(payload.get("code") or f"http_{response.status_code}")
            message = str(payload.get("message") or f"获取在线图库失败（HTTP {response.status_code}）。")
        except ValueError:
            code, message = f"http_{response.status_code}", f"获取在线图库失败（HTTP {response.status_code}）。"
        raise cloud_account.CloudError(message, code=code, status=response.status_code)
    return response.json()


def fetch_remote_artwork_thumb(size: str, file_path: str) -> tuple[bytes, str] | None:
    """为前端预览代理拉取一张在线候选缩略图（设备令牌仅留本机后端）。"""
    from services import cloud_account

    clean = str(file_path or "").lstrip("/")
    if size not in ("w185", "w342", "w500") or not re.fullmatch(r"[A-Za-z0-9_-]{6,64}\.(?:jpg|jpeg|png|webp|svg)", clean):
        return None
    if not cloud_account.active_token():
        return None
    url = f"{cloud_image_origin()}/{size}/{clean}"
    try:
        response = throttle.call(image_service(True), lambda: cloud_http.get(
            url, headers=cloud_account.device_headers(), timeout=(6, 15),
        ))
    except requests.RequestException:
        return None
    kind = response.headers.get("Content-Type", "")
    if response.status_code != 200 or not kind.startswith("image/"):
        return None
    return response.content, kind


def download_custom_artwork(
    title_id: str,
    artwork_type: str,
    file_path: str,
    image_root: str | Path = DEFAULT_IMAGE_ROOT,
) -> tuple[str, str]:
    """按选中的 TMDB file_path 下载在线海报/剧照/Logo 到本地，返回 (remote_path, local_path)。"""
    clean = str(file_path or "").lstrip("/")
    if not re.fullmatch(r"[A-Za-z0-9_-]{6,64}\.(?:jpg|jpeg|png|webp|svg)", clean):
        raise ValueError("图片路径格式无效。")
    config_map = {
        "poster": ("posters", POSTER_SIZE),
        "landscape_poster": ("backdrops", "original"),
        "logo": ("logos", "original"),
    }
    if artwork_type not in config_map:
        raise ValueError("图片类型无效。")
    folder, size = config_map[artwork_type]
    digest = hashlib.sha256(clean.encode("utf-8")).hexdigest()[:12]
    ext = _suffix(clean)
    local_path = f"{LOCAL_PATH_PREFIX}/{title_id}/{folder}/custom-{digest}{ext}"
    remote_path = f"{DEFAULT_IMAGE_ORIGIN}/{size}/{clean}"
    target = _target_path(Path(image_root), {"local_path": local_path})
    download_url = _download_url({"remote_path": remote_path})
    _fetch_image(_image_session(), download_url, target)
    return remote_path, local_path


def _target_path(image_root: Path, row: dict) -> Path:
    """local_path 去掉 images/ 前缀，映射到 image_root 下的实际位置。"""
    relative = Path(*Path(row["local_path"]).parts[1:])
    return image_root / relative


_image_sessions = local()


def _image_session():
    # Reuse CDN connections across titles on each worker, without API credentials.
    proxy = os.environ.get("TMDB_PROXY", "").strip()
    current = getattr(_image_sessions, "session", None)
    if current is None or _image_sessions.proxy != proxy:
        if current is not None:
            current.close()
        current = requests.Session()
        if proxy:
            current.proxies.update(http=proxy, https=proxy)
        _image_sessions.proxy = proxy
        _image_sessions.session = current
    current.cookies.clear()
    return current


def download_metadata_images(
    metadata: dict,
    image_root: str | Path = DEFAULT_IMAGE_ROOT,
    session: requests.Session | None = None,
    on_download=None,
) -> dict:
    """批量下载 metadata 中全部图片（title_artwork、演员图与单集 still）。

    默认不启用；由调用方或 CLI --download 显式触发。
    已存在的文件跳过，单张失败重试后跳过，不中断整体。
    返回 {"downloaded": n, "skipped": n, "failed": n} 统计。
    """
    image_root = Path(image_root)
    rows = list(metadata.get("title_artwork") or [])
    rows.extend(
        person
        for person in metadata.get("title_cast") or []
        if person.get("remote_path") and person.get("local_path")
    )
    for episode in metadata.get("episodes") or []:
        rows.extend(episode.get("title_artwork") or [])

    stats = {"downloaded": 0, "skipped": 0, "failed": 0}
    stats_lock = Lock()
    pending, queued = [], set()
    for row in rows:
        target_path = _target_path(image_root, row)
        if target_path.exists() or target_path in queued:
            stats["skipped"] += 1
        else:
            queued.add(target_path)
            pending.append((row, target_path))

    def download(job) -> None:
        row, target_path = job
        try:
            from connectors import events
            label = {"poster": "海报", "still": "剧照", "backdrop": "背景", "logo": "标志"}.get(row.get("artwork_type"), "图片")
            with events.activity("image", row["local_path"], label):
                _download_image(session or _image_session(), _download_url(row), target_path)
                outcome = "downloaded"
                if on_download:
                    on_download(row, target_path)
        except (requests.RequestException, ValueError) as error:
            logger.warning("下载失败 %s: %s", row["local_path"], error)
            outcome = "failed"
        with stats_lock:
            stats[outcome] += 1

    if len(pending) > 1:
        from services.import_runtime import pool
        futures = [pool("image").submit(str(image_root), download, job) for job in pending]
        from concurrent.futures import wait
        wait(futures)
        for future in futures:
            future.result()
    else:
        for job in pending:
            download(job)

    return stats
