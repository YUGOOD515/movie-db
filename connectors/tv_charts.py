"""外部剧集热度榜单连接器（TMDB 日/周热播）与安全图片转发。"""

from __future__ import annotations

import hashlib
import logging
import re
from datetime import date, timedelta
from pathlib import Path

import requests

from connectors import throttle, tmdb
from services import paths

logger = logging.getLogger(__name__)

VALID_TMDB_SIZES = frozenset({"w185", "w342", "w500", "w780", "w1280", "h632"})
VALID_TMDB_PATH = re.compile(r"^/?[A-Za-z0-9_-]{6,64}\.(?:jpg|jpeg|png|webp)$")
IMAGE_CACHE_TTL = 7 * 24 * 3600
CHART_TIMEOUT = (3, 8)


def _proxy_cache_dir() -> Path:
    return paths.THUMBNAIL_ROOT / "tv_rec"


def _read_image_cache(cache_key: str) -> tuple[bytes, str] | None:
    import time

    digest = hashlib.sha256(cache_key.encode("utf-8")).hexdigest()[:24]
    base = _proxy_cache_dir()
    for ext, mime in ((".jpg", "image/jpeg"), (".webp", "image/webp"), (".png", "image/png")):
        candidate = base / f"{digest}{ext}"
        try:
            if candidate.is_file() and (time.time() - candidate.stat().st_mtime) < IMAGE_CACHE_TTL:
                return candidate.read_bytes(), mime
        except OSError:
            continue
    return None


def _write_image_cache(cache_key: str, data: bytes, content_type: str) -> None:
    digest = hashlib.sha256(cache_key.encode("utf-8")).hexdigest()[:24]
    ext = ".webp" if "webp" in content_type else (".png" if "png" in content_type else ".jpg")
    base = _proxy_cache_dir()
    try:
        base.mkdir(parents=True, exist_ok=True)
        target = base / f"{digest}{ext}"
        tmp = base / f".tmp_{digest}{ext}"
        tmp.write_bytes(data)
        tmp.replace(target)
    except OSError:
        pass


def _tmdb_get_with_fallback(endpoint: str, params: dict) -> dict:
    """优先沿用 TMDB 当前通道；遇云网关 400 路径拦截或网络故障时自动回退官方直连。"""
    with tmdb._session() as session:
        use_cloud = getattr(session, "_moviedb_cloud", False) is True or tmdb.using_cloud()
        if use_cloud:
            try:
                response = throttle.call(
                    "tmdb",
                    lambda: session.get(tmdb.cloud_api_origin() + endpoint, params=params, timeout=CHART_TIMEOUT),
                    attempts=1,
                )
                if response.status_code == 200:
                    return response.json()
                # 云网关尚未放行 /trending/tv/* 等路径（400 tmdb_path_not_allowed）时直接回退官方域名。
                if response.status_code in (400, 403, 404) or response.status_code >= 500:
                    logger.info("云端 TMDB 通道未放行 %s（HTTP %s），回退直连官方接口", endpoint, response.status_code)
                    fallback = tmdb._direct_fallback_get(endpoint, params, timeout=CHART_TIMEOUT, attempts=1)
                    if fallback is not None:
                        fallback.raise_for_status()
                        return fallback.json()
                response.raise_for_status()
            except (requests.ConnectionError, requests.Timeout):
                fallback = tmdb._direct_fallback_get(endpoint, params, timeout=CHART_TIMEOUT, attempts=1)
                if fallback is not None:
                    fallback.raise_for_status()
                    return fallback.json()
                raise
        return tmdb._get(session, endpoint, params)


def _year(value: str | None) -> int | None:
    text = str(value or "")[:4]
    return int(text) if text.isdigit() else None


def _normalize_tmdb_item(item: dict, rank: int) -> dict:
    tmdb_id = int(item["id"])
    vote = item.get("vote_average")
    tmdb_rating = round(float(vote), 1) if vote and float(vote) > 0 else None
    genres = [
        name
        for gid in (item.get("genre_ids") or [])
        for name in tmdb.GENRE_NAMES.get(gid, ())
    ]
    return {
        "rank": rank,
        "source": "global",
        "tmdb_id": tmdb_id,
        "imdb_id": "",
        "douban_id": "",
        "title": (item.get("name") or item.get("original_name") or "").strip(),
        "genre_ids": list(item.get("genre_ids") or []),
        "original_title": (item.get("original_name") or "").strip(),
        "year": _year(item.get("first_air_date")),
        "overview": (item.get("overview") or "").strip()[:500],
        "poster_path": item.get("poster_path") or "",
        "backdrop_path": item.get("backdrop_path") or "",
        "tmdb_rating": tmdb_rating,
        "imdb_rating": None,
        "douban_rating": None,
        "origin_country": list(item.get("origin_country") or []),
        "genres": list(dict.fromkeys(genres))[:3],
        "network": "",
        "seasons_count": None,
        "card_subtitle": "",
    }


def fetch_movie_picks() -> list[dict]:
    """所有用户请求同一份周榜，不向 TMDB 传入片库或偏好。"""
    data = _tmdb_get_with_fallback("/trending/movie/week", {"language": tmdb.LANGUAGE, "page": 1})
    items = []
    for row in data.get("results", []):
        if not row.get("id") or row.get("adult") or not row.get("backdrop_path"):
            continue
        item = _normalize_tmdb_item({**row, "name": row.get("title"), "original_name": row.get("original_title"),
                                     "first_air_date": row.get("release_date")}, len(items) + 1)
        item.update(media_type="movie", genre_ids=[])
        items.append(item)
    return items


def fetch_tmdb_trending(period: str = "day", limit: int = 100) -> list[dict]:
    """按上游顺序跨页去重。热度变动时相邻页面可能重叠。"""
    window = "week" if period == "week" else "day"
    items: list[dict] = []
    seen: set[int] = set()
    for page in range(1, 11):
        payload = _tmdb_get_with_fallback(
            f"/trending/tv/{window}", {"language": tmdb.LANGUAGE, "page": page}
        )
        rows = payload["results"]
        before = len(items)
        for raw in rows:
            tid = int(raw.get("id") or 0)
            if tid and tid not in seen:
                seen.add(tid)
                items.append(_normalize_tmdb_item(raw, len(items) + 1))
                if len(items) >= limit:
                    return items
        if not rows or page >= int(payload.get("total_pages") or 1):
            break
        if len(items) == before:
            raise ValueError("TMDB 返回重复的趋势页")
    return items


def fetch_tmdb_discover(period: str, genre: int = 0, country: str = "", page: int = 1) -> dict:
    """人气、高分和未来七天播出榜由 TMDB 先筛选后排序。"""
    params = {"language": tmdb.LANGUAGE, "page": page, "include_adult": "false",
              "sort_by": "popularity.desc"}
    if period == "rated":
        params.update({"sort_by": "vote_average.desc", "vote_count.gte": 200})
    elif period == "airing":
        today = date.today()
        params.update({"air_date.gte": today.isoformat(), "air_date.lte": (today + timedelta(days=6)).isoformat()})
    if genre:
        params["with_genres"] = genre
    if country:
        params["with_origin_country"] = country
    payload = _tmdb_get_with_fallback("/discover/tv", params)
    rows = payload["results"]
    items = [_normalize_tmdb_item(raw, (page - 1) * 20 + i) for i, raw in enumerate(rows, 1) if raw.get("id")]
    return {"items": items, "has_more": bool(items) and page < min(500, int(payload["total_pages"]))}


def enrich_ranked_logos(charts: list[list[dict]]) -> None:
    """只为前三名选择透明片名图。同一批榜单中的同一作品只请求一次。"""
    logos = {}
    for chart in charts:
        for item in chart[:3]:
            tid = item.get("tmdb_id")
            if not tid or item.get("logo_path"):
                continue
            if tid not in logos:
                logos[tid] = None
                try:
                    images = _tmdb_get_with_fallback(
                        f"/tv/{int(tid)}/images", {"include_image_language": "zh,en,null"}
                    )
                    logos[tid] = next((
                        logo["file_path"] for lang in ("zh", "en", None)
                        for logo in images.get("logos") or []
                        if logo.get("iso_639_1") == lang and (logo.get("file_path") or "").endswith(".png")
                    ), None)
                except Exception as error:
                    logger.info("未取得榜单片名图（%s）：%s", tid, type(error).__name__)
            if logos[tid]:
                item["logo_path"] = logos[tid]


def _pick_title_logo(images: dict | None) -> str:
    logos = (images or {}).get("logos") or []
    return next((
        logo["file_path"] for lang in ("zh", "en", None)
        for logo in logos
        if logo.get("iso_639_1") == lang and (logo.get("file_path") or "").endswith(".png")
    ), "")


def fetch_tmdb_preview_detail(tmdb_id: int, media_type: str = "tv") -> dict | None:
    """为库外作品预览弹窗按需补齐资料。电影与剧集编号分开请求。"""
    media = "movie" if media_type == "movie" else "tv"
    append = "credits,external_ids,images" if media == "movie" else "external_ids,images"
    params = {"language": tmdb.LANGUAGE, "append_to_response": append}
    params["include_image_language"] = "zh,en,null"
    try:
        info = _tmdb_get_with_fallback(f"/{media}/{int(tmdb_id)}", params)
    except Exception as error:
        logger.info("获取 TMDB %s 预览详情失败（%s）：%s", media, tmdb_id, error)
        return None
    imdb_id = (info.get("external_ids") or {}).get("imdb_id") or info.get("imdb_id") or ""
    vote = info.get("vote_average")
    tmdb_rating = round(float(vote), 1) if vote and float(vote) > 0 else None
    genres = [
        name
        for g in (info.get("genres") or [])
        for name in tmdb.GENRE_NAMES.get(g.get("id"), ())
    ]
    if media == "movie":
        directors = [
            person["name"]
            for person in ((info.get("credits") or {}).get("crew") or [])
            if person.get("job") == "Director" and person.get("name")
        ]
        countries = [
            item["iso_3166_1"]
            for item in (info.get("production_countries") or [])
            if item.get("iso_3166_1")
        ] or list(info.get("origin_country") or [])
        runtime = info.get("runtime")
        try:
            runtime_minutes = int(runtime) if runtime else None
        except (TypeError, ValueError):
            runtime_minutes = None
        return {
            "media_type": "movie",
            "tmdb_id": int(tmdb_id),
            "imdb_id": imdb_id,
            "title": (info.get("title") or info.get("original_title") or "").strip(),
            "original_title": (info.get("original_title") or "").strip(),
            "year": _year(info.get("release_date")),
            "overview": (info.get("overview") or "").strip()[:600],
            "poster_path": info.get("poster_path") or "",
            "backdrop_path": info.get("backdrop_path") or "",
            "logo_path": _pick_title_logo(info.get("images")),
            "tmdb_rating": tmdb_rating,
            "runtime_minutes": runtime_minutes,
            "director": " / ".join(dict.fromkeys(directors)),
            "origin_country": countries,
            "genres": list(dict.fromkeys(genres))[:4],
        }
    networks = [n["name"] for n in (info.get("networks") or []) if n.get("name")]
    return {
        "media_type": "tv",
        "tmdb_id": int(tmdb_id),
        "imdb_id": imdb_id,
        "title": (info.get("name") or info.get("original_name") or "").strip(),
        "original_title": (info.get("original_name") or "").strip(),
        "year": _year(info.get("first_air_date")),
        "overview": (info.get("overview") or "").strip()[:600],
        "poster_path": info.get("poster_path") or "",
        "backdrop_path": info.get("backdrop_path") or "",
        "tmdb_rating": tmdb_rating,
        "logo_path": _pick_title_logo(info.get("images")),
        "seasons_count": info.get("number_of_seasons"),
        "episodes_count": info.get("number_of_episodes"),
        "network": networks[0] if networks else "",
        "origin_country": list(info.get("origin_country") or []),
        "genres": list(dict.fromkeys(genres))[:4],
    }


def fetch_proxy_image(source: str, ref: str, size: str = "w500") -> tuple[bytes, str] | None:
    """安全代理外部推荐图片（TMDB 海报/横图），严格白名单校验防 SSRF。"""
    source = (source or "").strip().lower()
    ref = (ref or "").strip()
    if source != "tmdb" or not ref:
        return None

    if size not in VALID_TMDB_SIZES or not VALID_TMDB_PATH.fullmatch(ref):
        return None
    clean = ref.lstrip("/")
    cache_key = f"tmdb:{size}:{clean}"
    cached = _read_image_cache(cache_key)
    if cached is not None:
        return cached
    candidates: list[tuple[str, dict[str, str], bool]] = []
    custom_img = tmdb.image_origin() != tmdb.DEFAULT_IMAGE_ORIGIN
    if tmdb.using_cloud() and not custom_img:
        from services import cloud_account

        candidates.append(
            (f"{tmdb.cloud_image_origin()}/{size}/{clean}", cloud_account.device_headers(), True)
        )
    candidates.append((f"{tmdb.image_origin()}/{size}/{clean}", {}, False))
    if tmdb.image_origin() != tmdb.WSRV_IMAGE_ORIGIN:
        candidates.append((f"{tmdb.WSRV_IMAGE_ORIGIN}/{size}/{clean}", {}, False))
    if tmdb.image_origin() != tmdb.DEFAULT_IMAGE_ORIGIN:
        candidates.append((f"{tmdb.DEFAULT_IMAGE_ORIGIN}/{size}/{clean}", {}, False))

    session = tmdb._image_session()
    for url, headers, is_cloud in candidates:
        try:
            response = throttle.call(
                tmdb.image_service(is_cloud),
                lambda u=url, h=headers: session.get(u, headers=h, timeout=(3.5, 8)),
                attempts=1,
            )
            content_type = response.headers.get("Content-Type", "")
            if response.status_code == 200 and content_type.startswith("image/"):
                _write_image_cache(cache_key, response.content, content_type)
                return response.content, content_type
        except Exception:
            continue
    return None
