"""剧集推荐与权威获奖殿堂业务编排。

数据策略：
- 权威获奖名单：读取仓库内置的年度档案 ``data/tv_awards.json``，本机与只读快照均零延迟可用。
- 高频热度榜单（TMDB 每日 / 每周）：
  1. 优先读取统一远端 JSON（环境变量 ``TV_CHARTS_URL``）或本机 ``local.db`` 缓存；
  2. 缓存过期时先立即返回陈旧缓存或内置 ``data/tv_charts.json``（绝不阻塞主页首屏），
     并在后台异步刷新；
  3. 断网或上游受限时优雅保留旧缓存/内置快照，标注 ``stale=True``，不白屏。
  4. 只读快照模式（``read_only=True``）绝不发起外部请求，直接读取内置快照。
"""

from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import threading
import time
from collections import OrderedDict
from datetime import date, datetime, timezone
from functools import lru_cache
from pathlib import Path

from services import paths

logger = logging.getLogger(__name__)

AWARDS_DATA_PATH = paths.APP_DIR / "data" / "tv_awards.json"
CHARTS_DATA_PATH = paths.APP_DIR / "data" / "tv_charts.json"

VALID_PERIODS = ("day", "week")
DISCOVER_PERIODS = ("popular", "rated", "airing")
TV_GENRES = {
    10759: "动作冒险", 16: "动画", 35: "喜剧", 80: "犯罪", 99: "纪录片", 18: "剧情",
    10751: "家庭", 10762: "儿童", 9648: "悬疑", 10763: "新闻", 10764: "真人秀",
    10765: "科幻奇幻", 10766: "肥皂剧", 10767: "脱口秀", 10768: "战争政治", 37: "西部",
}
TV_COUNTRIES = {
    "CN": "中国大陆", "HK": "中国香港", "TW": "中国台湾", "US": "美国", "GB": "英国",
    "JP": "日本", "KR": "韩国", "FR": "法国", "DE": "德国", "ES": "西班牙",
    "CA": "加拿大", "AU": "澳大利亚", "IT": "意大利", "TH": "泰国", "IN": "印度",
}
CHART_KEYS = (
    ("global", "day"),
    ("global", "week"),
)
# 分周期 TTL：日榜 6 小时，周榜 24 小时。
CHART_TTL = {"day": 6 * 3600, "week": 24 * 3600}
DISCOVER_TTL = 6 * 3600
PREVIEW_TTL = 24 * 3600
CHART_PAGE_SIZE = 20
# 翻页期间后台刷新时，短暂记住打开第一页时的完整日周榜。
_CHART_SESSION_TTL = 30 * 60
_CHART_SESSION_MAX = 16
_CHART_REV = re.compile(r"^[0-9a-f]{16}$")

_refresh_lock = threading.Lock()
_refreshing_keys: set[str] = set()
_chart_session_lock = threading.Lock()
_chart_sessions: OrderedDict[tuple[str, str, str], tuple[float, dict]] = OrderedDict()


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


@lru_cache(maxsize=1)
def get_awards_archive() -> dict:
    """加载权威获奖档案（只读静态数据，进程内缓存）。"""
    if not AWARDS_DATA_PATH.is_file():
        return {"schema_version": 1, "updated_at": "", "edition_tabs": [], "awards": []}
    return json.loads(AWARDS_DATA_PATH.read_text(encoding="utf-8"))


def clear_awards_cache() -> None:
    get_awards_archive.cache_clear()


def _load_bundled_charts() -> dict:
    if not CHARTS_DATA_PATH.is_file():
        return {"schema_version": 1, "generated_at": "", "charts": {}}
    try:
        return json.loads(CHARTS_DATA_PATH.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {"schema_version": 1, "generated_at": "", "charts": {}}


def _cache_key(source: str, period: str) -> str:
    return f"tv_charts:v3:{source}:{period}"


def _chart_revision(data: dict) -> str:
    ids = ",".join(str(row.get("tmdb_id") or "") for row in data.get("items") or [])
    raw = f"{data.get('updated_at') or ''}|{ids}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:16]


def _chart_session_db(db_path: str | Path) -> str:
    return str(Path(db_path).resolve())


def _remember_chart_session(db_path: str | Path, period: str, data: dict) -> str:
    rev = _chart_revision(data)
    key = (_chart_session_db(db_path), period, rev)
    snapshot = {**data, "items": list(data["items"])}
    now = time.monotonic()
    with _chart_session_lock:
        _chart_sessions[key] = (now + _CHART_SESSION_TTL, snapshot)
        _chart_sessions.move_to_end(key)
        expired = [item for item, (expires, _) in _chart_sessions.items() if expires <= now]
        for item in expired:
            _chart_sessions.pop(item, None)
        while len(_chart_sessions) > _CHART_SESSION_MAX:
            _chart_sessions.popitem(last=False)
    return rev


def _recall_chart_session(db_path: str | Path, period: str, revision: str) -> dict | None:
    if not _CHART_REV.fullmatch(revision or ""):
        return None
    key = (_chart_session_db(db_path), period, revision)
    now = time.monotonic()
    with _chart_session_lock:
        hit = _chart_sessions.get(key)
        if hit is None:
            return None
        expires, snapshot = hit
        if expires <= now:
            _chart_sessions.pop(key, None)
            return None
        _chart_sessions[key] = (now + _CHART_SESSION_TTL, snapshot)
        _chart_sessions.move_to_end(key)
        return {**snapshot, "items": list(snapshot["items"])}


def _remote_charts_url() -> str:
    return os.environ.get("TV_CHARTS_URL", "").strip()


def _fetch_remote_bundle(url: str) -> dict | None:
    import requests

    try:
        response = requests.get(url, timeout=(5, 12))
        if response.status_code != 200:
            return None
        payload = response.json()
        if isinstance(payload, dict) and isinstance(payload.get("charts"), dict):
            return payload
    except Exception as error:
        logger.info("拉取统一剧集热度包失败（%s）：%s", url, error)
    return None


def _store_bundle_to_cache(db_path: str | Path, bundle: dict) -> None:
    from models import local_store

    generated_at = str(bundle.get("generated_at") or _utc_now_iso())
    charts = bundle.get("charts") or {}
    for source, period in CHART_KEYS:
        key_name = f"{source}_{period}"
        items = charts.get(key_name)
        if (isinstance(items, list) and len(items) >= 100
                and all(isinstance(row, dict) and isinstance(row.get("genre_ids"), list)
                        and isinstance(row.get("tmdb_id"), int) for row in items[:100])
                and len({row["tmdb_id"] for row in items[:100]}) == 100):
            local_store.cache_put(
                db_path,
                _cache_key(source, period),
                {
                    "source": source,
                    "period": period,
                    "items": [{**row, "rank": i} for i, row in enumerate(items[:100], 1)],
                    "updated_at": generated_at,
                    "origin": "remote",
                },
                ttl=CHART_TTL[period],
            )


def refresh_chart_now(db_path: str | Path, source: str, period: str) -> dict | None:
    """同步刷新单个榜单并写入 local.db；失败时返回 None（调用方保留旧缓存）。"""
    from connectors import tv_charts
    from models import local_store

    source, period = normalize_chart_params(source, period)
    remote_url = _remote_charts_url()
    if remote_url:
        bundle = _fetch_remote_bundle(remote_url)
        if bundle:
            _store_bundle_to_cache(db_path, bundle)
            cached = local_store.cache_get(db_path, _cache_key(source, period))
            if cached:
                return {**cached, "stale": False}

    try:
        items = tv_charts.fetch_tmdb_trending(period=period)
    except Exception as error:
        logger.info("刷新剧集热度榜失败（%s/%s）：%s", source, period, error)
        return None
    if len(items) < 100:
        return None
    tv_charts.enrich_ranked_logos([items])
    record = {
        "source": source,
        "period": period,
        "items": items,
        "updated_at": _utc_now_iso(),
        "origin": "live",
    }
    local_store.cache_put(db_path, _cache_key(source, period), record, ttl=CHART_TTL[period])
    return {**record, "stale": False}


def _schedule_background_refresh(db_path: str | Path, source: str, period: str) -> None:
    """异步刷新过期榜单，避免阻塞首页或接口首屏渲染。"""
    if os.environ.get("PYTEST_CURRENT_TEST") or os.environ.get("MOVIEDB_TV_CHARTS_OFFLINE") == "1":
        return
    token = f"{db_path}:{source}:{period}"
    with _refresh_lock:
        if token in _refreshing_keys:
            return
        _refreshing_keys.add(token)

    def worker() -> None:
        try:
            refresh_chart_now(db_path, source, period)
        finally:
            with _refresh_lock:
                _refreshing_keys.discard(token)

    threading.Thread(target=worker, name=f"tv-chart-{source}-{period}", daemon=True).start()


def normalize_chart_params(source: str | None, period: str | None) -> tuple[str, str]:
    # 旧书签仍可能传入其他来源，统一回到同周期的 TMDB 榜。
    clean_period = (period or "day").strip().lower()
    if clean_period not in VALID_PERIODS:
        clean_period = "day"
    return "global", clean_period


def _get_trending(
    db_path: str | Path | None,
    source: str = "global",
    period: str = "day",
    *,
    read_only: bool = False,
    allow_refresh: bool = True,
    force_refresh: bool = False,
) -> dict:
    """获取单个维度的剧集热度榜单，优先返回可用缓存/快照，永不抛网络异常导致白屏。"""
    bundled = _load_bundled_charts()
    bundled_items = list((bundled.get("charts") or {}).get(f"{source}_{period}") or [])
    bundled_at = str(bundled.get("generated_at") or "")

    if read_only or db_path is None:
        return {
            "source": source,
            "period": period,
            "items": bundled_items,
            "updated_at": bundled_at,
            "origin": "snapshot",
            "stale": False,
        }

    if force_refresh:
        live = refresh_chart_now(db_path, source, period)
        if live is not None:
            return live

    from models import local_store

    cached, is_stale = local_store.cache_get_stale(db_path, _cache_key(source, period))
    if isinstance(cached, dict) and cached.get("items"):
        if is_stale and allow_refresh:
            _schedule_background_refresh(db_path, source, period)
        # 旧缓存和远端榜单可能只有剧照。按 TMDB ID 复用内置片名图，保留原排名。
        items = list(cached["items"])
        logos = {row["tmdb_id"]: row["logo_path"] for row in bundled_items
                 if row.get("tmdb_id") and row.get("logo_path")}
        for i, item in enumerate(items[:3]):
            if not item.get("logo_path") and item.get("tmdb_id") in logos:
                items[i] = {**item, "logo_path": logos[item["tmdb_id"]]}
        return {
            "source": source,
            "period": period,
            "items": items,
            "updated_at": str(cached.get("updated_at") or ""),
            "origin": str(cached.get("origin") or "cache"),
            "stale": bool(is_stale),
        }

    # 尚无本地缓存：先立刻返回内置快照，同时在后台异步抓最新（若允许）。
    if allow_refresh:
        _schedule_background_refresh(db_path, source, period)
    return {
        "source": source,
        "period": period,
        "items": bundled_items,
        "updated_at": bundled_at,
        "origin": "snapshot",
        "stale": bool(not bundled_items),
    }


def _get_discover(db_path, period, genre, country, page, *, read_only, force_refresh):
    key = f"tv_discover:v1:{period}:{genre}:{country}:{page}"
    if period == "airing":
        key += f":{date.today().isoformat()}"
    cached = None
    if not read_only and db_path is not None:
        from models import local_store

        cached, stale = local_store.cache_get_stale(db_path, key)
        if cached and not stale and not force_refresh:
            return cached
        if os.environ.get("MOVIEDB_TV_CHARTS_OFFLINE") != "1":
            from connectors import tv_charts

            try:
                result = tv_charts.fetch_tmdb_discover(period, genre, country, page)
            except Exception as error:
                logger.info("TMDB 分类榜请求失败（%s）：%s", period, type(error).__name__)
            else:
                if page == 1 and not genre and not country:
                    bundled = _load_bundled_charts().get("charts", {}).get(f"global_{period}", [])
                    logos = {row["tmdb_id"]: row["logo_path"] for row in bundled if row.get("logo_path")}
                    for item in result["items"][:3]:
                        if item["tmdb_id"] in logos:
                            item["logo_path"] = logos[item["tmdb_id"]]
                result.update(updated_at=_utc_now_iso(), origin="live", stale=False)
                local_store.cache_put(db_path, key, result, ttl=DISCOVER_TTL)
                return result
        if cached:
            return {**cached, "stale": True}
    # 不能用未筛选的快照冒充对应类型、地区或下一页的结果。
    if page == 1 and not genre and not country:
        bundle = _load_bundled_charts()
        items = bundle.get("charts", {}).get(f"global_{period}", [])
        if items:
            return {"items": items, "updated_at": bundle.get("generated_at", ""),
                    "origin": "snapshot", "stale": not read_only}
    return {"items": [], "unavailable": True, "stale": True}


def get_chart(db_path, source="global", period="day", *, genre=0, country="", page=1,
              revision=None, read_only=False, allow_refresh=True, force_refresh=False):
    """统一网页、JSON 接口和原生端的榜单参数。旧 source 仅为兼容书签。"""
    period = (period or "day").strip().lower()
    country = (country or "").strip().upper()
    country = country if country in TV_COUNTRIES else ""
    genre = genre if genre in TV_GENRES else 0
    page = max(1, min(500, page or 1))
    if period in DISCOVER_PERIODS:
        data = _get_discover(db_path, period, genre, country, page,
                             read_only=read_only, force_refresh=force_refresh)
    else:
        source, period = normalize_chart_params(source, period)
        pinned = None
        # 浏览入口传入 rev（首屏为空串）。内部查榜和预览不需要创建翻页缓存。
        browsing = revision is not None and not read_only and db_path is not None
        if browsing and page > 1 and revision and not force_refresh:
            pinned = _recall_chart_session(db_path, period, revision)
        data = pinned or _get_trending(db_path, source, period, read_only=read_only,
                                       allow_refresh=allow_refresh, force_refresh=force_refresh)
        if browsing:
            data["revision"] = revision if pinned else _remember_chart_session(db_path, period, data)
        if genre or country:
            data["items"] = [
                row for row in data["items"]
                if (not genre or genre in row.get("genre_ids", []))
                and (not country or country in row.get("origin_country", []))
            ]
        if read_only:
            page = 1
    return {**data, "source": "global", "period": period, "page": page,
            "genre": genre, "country": country}


def pick_sources(db_path):
    """复用热度榜与奖项快照。电影榜不可用时仍可从本地数据开始。"""
    from models import local_store
    from connectors import tv_charts

    awards = get_awards_archive()
    charts = [get_chart(db_path, period=period)["items"] for period in ("day", "week")]
    for period in ("popular", "rated", "airing"):
        key = f"tv_discover:v1:{period}:0::1"
        if period == "airing":
            key += f":{date.today().isoformat()}"
        cached, _ = local_store.cache_get_stale(db_path, key)
        charts.append((cached or {}).get("items") or get_chart(None, period=period, read_only=True)["items"])
    movies, stale = local_store.cache_get_stale(db_path, "picks:movies:week")
    if (not movies or stale) and os.environ.get("MOVIEDB_TV_CHARTS_OFFLINE") != "1":
        try:
            fresh = tv_charts.fetch_movie_picks()
            if fresh:
                local_store.cache_put(db_path, "picks:movies:week", fresh, ttl=DISCOVER_TTL)
                movies = fresh
        except Exception as error:
            logger.info("电影周榜不可用：%s", type(error).__name__)
    winners = [row for award in awards.get("awards", []) for edition in award.get("editions", [])
               for row in edition.get("entries", [])]
    return awards, [movies or [], *charts, winners]


def get_charts_bundle(
    db_path: str | Path | None,
    *,
    read_only: bool = False,
    allow_refresh: bool = True,
) -> dict[str, dict]:
    """读取 TMDB 日榜和周榜。"""
    return {
        f"{source}_{period}": get_chart(
            db_path, source, period, read_only=read_only, allow_refresh=allow_refresh
        )
        for source, period in CHART_KEYS
    }


def get_title_awards(title_id: str | None, tmdb_id: int | None = None) -> list[dict]:
    """反查某部作品在权威获奖档案中的全部荣誉（用于详情页与预览弹窗背书）。"""
    imdb_key = str(title_id or "").strip().lower()
    tmdb_key = int(tmdb_id) if tmdb_id is not None and str(tmdb_id).isdigit() else None
    if not imdb_key and tmdb_key is None:
        return []
    archive = get_awards_archive()
    honors: list[dict] = []
    seen: set[tuple[str, str, str]] = set()
    for award in archive.get("awards") or []:
        for edition in award.get("editions") or []:
            for entry in edition.get("entries") or []:
                entry_imdb = str(entry.get("imdb_id") or "").strip().lower()
                entry_tmdb = entry.get("tmdb_id")
                matched = bool(
                    (imdb_key and entry_imdb == imdb_key)
                    or (tmdb_key is not None and entry_tmdb is not None and int(entry_tmdb) == tmdb_key)
                )
                if not matched:
                    continue
                dedupe = (award["id"], edition["key"], entry["category"])
                if dedupe in seen:
                    continue
                seen.add(dedupe)
                honors.append(
                    {
                        "award_id": award["id"],
                        "award_name": award["name"],
                        "award_short": award.get("short_name") or award["name"],
                        "logo": award["logo"],
                        "logo_kind": award.get("logo_kind", "emblem"),
                        "edition_key": edition["key"],
                        "edition_label": edition["edition_label"],
                        "group": entry.get("group"),
                        "category": entry["category"],
                        "note": entry.get("note") or "",
                    }
                )
    return honors


def find_known_tv_item(
    db_path: str | Path | None,
    *,
    tmdb_id: int | None = None,
    imdb_id: str | None = None,
    douban_id: str | None = None,
    read_only: bool = False,
    media_type: str = "tv",
) -> dict | None:
    """在获奖档案与当前热度榜单中查找库外作品的基础资料。电影与剧集编号分开匹配。"""
    imdb_key = str(imdb_id or "").strip().lower()
    douban_key = str(douban_id or "").strip()
    media = "movie" if media_type == "movie" else "tv"

    # 1. 先查获奖档案（信息最完整）
    for award in get_awards_archive().get("awards") or []:
        for edition in award.get("editions") or []:
            for entry in edition.get("entries") or []:
                entry_media = "movie" if entry.get("media_type") == "movie" else "tv"
                if entry_media != media:
                    continue
                if (
                    (tmdb_id is not None and entry.get("tmdb_id") == tmdb_id)
                    or (imdb_key and str(entry.get("imdb_id") or "").lower() == imdb_key)
                ):
                    return dict(entry)

    if media != "tv":
        return None

    # 2. 再查日榜和周榜
    bundle = get_charts_bundle(db_path, read_only=read_only, allow_refresh=False)
    for chart in bundle.values():
        for entry in chart.get("items") or []:
            if (
                (tmdb_id is not None and entry.get("tmdb_id") == tmdb_id)
                or (imdb_key and str(entry.get("imdb_id") or "").lower() == imdb_key)
                or (douban_key and str(entry.get("douban_id") or "") == douban_key)
            ):
                return dict(entry)
    return None


def get_tv_preview(
    db_path: str | Path | None,
    *,
    tmdb_id: int | None = None,
    imdb_id: str | None = None,
    douban_id: str | None = None,
    read_only: bool = False,
    media_type: str = "tv",
) -> dict | None:
    """获取库外作品预览弹窗的完整信息，本地模式下可按需懒补 TMDB 资料。"""
    media = "movie" if media_type == "movie" else "tv"
    base = find_known_tv_item(
        db_path,
        tmdb_id=tmdb_id,
        imdb_id=imdb_id,
        douban_id=douban_id,
        read_only=read_only,
        media_type=media,
    )
    if base is None and tmdb_id is None:
        return None
    item = dict(base or {"tmdb_id": tmdb_id, "imdb_id": imdb_id or "", "douban_id": douban_id or ""})
    item["media_type"] = media

    target_tmdb = item.get("tmdb_id") or tmdb_id
    if media == "movie":
        missing = (
            not item.get("overview")
            or not item.get("imdb_id")
            or not item.get("runtime_minutes")
            or not item.get("director")
            or not item.get("logo_path")
        )
    else:
        missing = not item.get("overview") or item.get("seasons_count") is None or not item.get("imdb_id") or not item.get("logo_path")
    needs_enrich = bool(target_tmdb and not read_only and db_path is not None and missing)
    if needs_enrich and os.environ.get("MOVIEDB_TV_CHARTS_OFFLINE") != "1":
        from models import local_store

        cache_key = (
            f"movie_preview:v1:tmdb:{int(target_tmdb)}"
            if media == "movie"
            else f"tv_preview:v2:tmdb:{int(target_tmdb)}"
        )
        detail = local_store.cache_get(db_path, cache_key)
        if detail is None:
            from connectors import tv_charts

            detail = tv_charts.fetch_tmdb_preview_detail(int(target_tmdb), media)
            if detail:
                local_store.cache_put(db_path, cache_key, detail, ttl=PREVIEW_TTL)
        if isinstance(detail, dict):
            fields = (
                "imdb_id",
                "original_title",
                "year",
                "overview",
                "poster_path",
                "backdrop_path",
                "logo_path",
                "tmdb_rating",
                "origin_country",
                "genres",
            )
            if media == "movie":
                fields += ("runtime_minutes", "director")
            else:
                fields += ("seasons_count", "episodes_count", "network")
            for field in fields:
                if not item.get(field) and detail.get(field):
                    item[field] = detail[field]
            if not item.get("title") and detail.get("title"):
                item["title"] = detail["title"]

    # 如本机有 imdb/index.sqlite3，顺手补齐 IMDb 官方评分
    if item.get("imdb_id") and item.get("imdb_rating") is None and not read_only:
        from queries.recommendations import lookup_local_imdb_ratings

        found = lookup_local_imdb_ratings([item["imdb_id"]])
        score = found.get(str(item["imdb_id"]).lower())
        if score is not None:
            item["imdb_rating"] = score

    return item
