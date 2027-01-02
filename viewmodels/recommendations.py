"""剧集热度榜、首页获奖合集、奖项详情与作品荣誉的视图模型。"""

from __future__ import annotations

from datetime import datetime

from flask import current_app, url_for

from services.tv_recommendations import CHART_PAGE_SIZE, DISCOVER_PERIODS, TV_COUNTRIES, TV_GENRES
from viewmodels.title import douban_url


SOURCE_LABELS = {
    "global": "全球热播",
}

PERIOD_LABELS = {
    "day": "每日",
    "week": "每周",
}

CHART_LABELS = {**PERIOD_LABELS, "popular": "人气", "rated": "高分", "airing": "在播"}

AWARD_LOGO_SHAPES = {
    "emmy": "tall",
    "golden_globe": "tall",
    "bafta": "mask",
    "magnolia": "round",
    "baeksang": "wordmark",
}

EDITION_SHORT_LABELS = {
    "2026": "2026",
    "2025": "2025",
    "classic": "历届",
}

RATING_ICONS = {
    "imdb": "imdb.png",
    "douban": "icons/ratings/douban.svg",
    "tmdb": "icons/ratings/tmdb.svg",
}

def _format_preview_runtime(minutes) -> str:
    try:
        total = int(minutes)
    except (TypeError, ValueError):
        return ""
    if total <= 0:
        return ""
    hours, rest = divmod(total, 60)
    if hours and rest:
        return f"{hours} 小时 {rest} 分"
    if hours:
        return f"{hours} 小时"
    return f"{rest} 分"


GENRE_LABELS_ZH = {
    "Action": "动作", "Adventure": "冒险", "Animation": "动画", "Comedy": "喜剧",
    "Crime": "犯罪", "Documentary": "纪录", "Drama": "剧情", "Family": "家庭",
    "Fantasy": "奇幻", "History": "历史", "Horror": "恐怖", "Music": "音乐",
    "Mystery": "悬疑", "Romance": "爱情", "Sci-Fi": "科幻", "Thriller": "惊悚",
    "War": "战争", "Western": "西部", "News": "新闻", "Reality-TV": "真人秀",
    "Talk-Show": "脱口秀",
}


def _item_media_type(item: dict | None, local_match: dict | None = None) -> str:
    raw = (item or {}).get("media_type")
    if raw == "movie":
        return "movie"
    if raw == "tv":
        return "tv"
    if local_match and local_match.get("title_type") == "movie":
        return "movie"
    return "tv"


def _library_type_matches(hit: dict | None, media_type: str) -> bool:
    if not hit:
        return False
    title_type = hit.get("title_type")
    if not title_type:
        return True
    return (title_type == "movie") == (media_type == "movie")


def _match_library(item: dict, library_index: dict) -> dict | None:
    media_type = _item_media_type(item)
    imdb_id = str(item.get("imdb_id") or "").strip().lower()
    if imdb_id and imdb_id in library_index.get("by_imdb", {}):
        hit = library_index["by_imdb"][imdb_id]
        if _library_type_matches(hit, media_type):
            return hit
    tmdb_id = item.get("tmdb_id")
    if tmdb_id is not None:
        try:
            tid = int(tmdb_id)
        except (TypeError, ValueError):
            tid = None
        if tid is not None:
            hit = (library_index.get("by_media_tmdb") or {}).get((media_type, tid))
            if hit:
                return hit
            if media_type == "tv":
                hit = (library_index.get("by_tmdb") or {}).get(tid)
                if hit:
                    return hit
    douban_id = str(item.get("douban_id") or "").strip()
    if douban_id:
        hit = (library_index.get("by_media_douban") or {}).get((media_type, douban_id))
        if hit:
            return hit
        if media_type == "tv" and douban_id in library_index.get("by_douban", {}):
            return library_index["by_douban"][douban_id]
    for field in ("title", "original_title"):
        key = str(item.get(field) or "").strip().lower()
        if not key:
            continue
        cand = (library_index.get("by_media_title") or {}).get((media_type, key))
        if cand is None and media_type == "tv":
            cand = (library_index.get("by_title") or {}).get(key)
        if cand:
            # 按片名兜底匹配时核对年份，避免跨年代同名剧误匹配。
            y1, y2 = item.get("year"), cand.get("start_year")
            if not y1 or not y2 or abs(int(y1) - int(y2)) <= 1:
                return cand
    return None


def _local_media_readable(rel_path: str | None) -> bool:
    """确认库内本地图片文件存在且可读，不可读时回退远端 TMDB 图片，避免出现空白灰框。"""
    clean = str(rel_path or "").strip()
    if not clean:
        return False
    if current_app.config.get("TESTING") or current_app.config.get("READ_ONLY"):
        return True
    media_root = current_app.config.get("MEDIA_ROOT")
    if not media_root:
        return True
    try:
        candidate = (media_root / clean).resolve()
        with open(candidate, "rb"):
            return True
    except OSError:
        return False


def _remote_tmdb_url(path: str, size: str, *, read_only: bool) -> str:
    clean = str(path or "").strip()
    if not clean:
        return ""
    if not clean.startswith("/"):
        clean = "/" + clean
    if read_only:
        return f"https://image.tmdb.org/t/p/{size}{clean}"
    return url_for("recommendation_image", source="tmdb", size=size, ref=clean)


def _build_external_links(item: dict, local_match: dict | None) -> list[dict]:
    links: list[dict] = []
    tmdb_id = item.get("tmdb_id") or (local_match.get("tmdb_id") if local_match else None)
    media_type = "movie" if item.get("media_type") == "movie" else "tv"
    imdb_id = str(item.get("imdb_id") or (local_match.get("title_id") if local_match else "") or "").strip()
    douban_id = str(item.get("douban_id") or (local_match.get("douban_id") if local_match else "") or "").strip()
    if tmdb_id:
        links.append({"label": "TMDB", "url": f"https://www.themoviedb.org/{media_type}/{int(tmdb_id)}"})
    if imdb_id:
        links.append({"label": "IMDb", "url": f"https://www.imdb.com/title/{imdb_id}/"})
    if douban_url(douban_id):
        links.append({"label": "豆瓣", "url": douban_url(douban_id)})
    return links


def _format_updated_label(iso_str: str) -> str:
    if not iso_str:
        return ""
    try:
        dt = datetime.fromisoformat(iso_str.replace("Z", "+00:00"))
        local_dt = dt.astimezone()
        return local_dt.strftime("%m-%d %H:%M 更新")
    except ValueError:
        return iso_str[:16]


def _winner_initials(winner_name: str, winner_english: str) -> str:
    en = (winner_english or "").strip()
    if en:
        parts = [p[0].upper() for p in en.split() if p and p[0].isalpha()]
        if parts:
            return "".join(parts[:2])
    zh = (winner_name or "").strip()
    return zh[:1] if zh else "★"


def _build_honors_map(awards_archive: dict) -> tuple[dict[str, list[dict]], dict[tuple[str, int], list[dict]]]:
    by_imdb: dict[str, list[dict]] = {}
    by_tmdb: dict[tuple[str, int], list[dict]] = {}
    for award in awards_archive.get("awards") or []:
        for edition in award.get("editions") or []:
            for entry in edition.get("entries") or []:
                badge = {
                    "award_id": award["id"],
                    "award_name": award["name"],
                    "award_short": award.get("short_name") or award["name"],
                    "logo_url": url_for("static", filename=award["logo"]),
                    "logo_kind": award.get("logo_kind", "emblem"),
                    "edition_key": edition["key"],
                    "edition_label": edition["edition_label"],
                    "category": entry["category"],
                    "href": url_for("tv_awards_page", award=award["id"], edition=edition["key"]),
                }
                iid = str(entry.get("imdb_id") or "").strip().lower()
                if iid:
                    lst = by_imdb.setdefault(iid, [])
                    if not any(
                        x["award_id"] == badge["award_id"]
                        and x["edition_key"] == badge["edition_key"]
                        and x["category"] == badge["category"]
                        for x in lst
                    ):
                        lst.append(badge)
                tid = entry.get("tmdb_id")
                if tid is not None:
                    media = "movie" if entry.get("media_type") == "movie" else "tv"
                    lst = by_tmdb.setdefault((media, int(tid)), [])
                    if not any(
                        x["award_id"] == badge["award_id"]
                        and x["edition_key"] == badge["edition_key"]
                        and x["category"] == badge["category"]
                        for x in lst
                    ):
                        lst.append(badge)
    return by_imdb, by_tmdb


def _find_honors(item: dict, local_match: dict | None, honors_by_imdb: dict, honors_by_tmdb: dict) -> list[dict]:
    imdb_id = str(item.get("imdb_id") or (local_match.get("title_id") if local_match else "") or "").strip().lower()
    if imdb_id and imdb_id in honors_by_imdb:
        return honors_by_imdb[imdb_id]
    tmdb_id = item.get("tmdb_id") or (local_match.get("tmdb_id") if local_match else None)
    media_type = _item_media_type(item, local_match)
    if tmdb_id is not None and (media_type, int(tmdb_id)) in honors_by_tmdb:
        return honors_by_tmdb[(media_type, int(tmdb_id))]
    return []


def _build_tv_card(
    item: dict,
    library_index: dict,
    honors_by_imdb: dict,
    honors_by_tmdb: dict,
    *,
    rank: int | None = None,
    category: str = "",
    note: str = "",
    backdrop_size: str = "w780",
    read_only: bool = False,
) -> dict:
    local_match = _match_library(item, library_index)
    in_library = local_match is not None
    detail_link = url_for("title_detail", title_id=local_match["title_id"]) if in_library else None

    poster_url = ""
    poster_tone_path = None
    backdrop_url = ""
    logo_url = ""
    transition_src = ""
    is_portrait_backdrop = False

    if in_library and _local_media_readable(local_match.get("poster_path")):
        poster_tone_path = local_match["poster_path"]
        poster_url = url_for("static", filename=poster_tone_path)
    elif item.get("poster_path"):
        poster_url = _remote_tmdb_url(item["poster_path"], "w342" if rank and rank > 3 else "w500", read_only=read_only)

    if in_library and _local_media_readable(local_match.get("backdrop_path")):
        backdrop_url = url_for("static", filename=local_match["backdrop_path"])
        transition_src = local_match["backdrop_path"]
    elif item.get("backdrop_path"):
        backdrop_url = _remote_tmdb_url(item["backdrop_path"], backdrop_size, read_only=read_only)
    elif poster_url:
        backdrop_url = poster_url
        is_portrait_backdrop = True

    if in_library and _local_media_readable(local_match.get("logo_path")):
        logo_url = url_for("static", filename=local_match["logo_path"])
    elif item.get("logo_path"):
        logo_url = _remote_tmdb_url(item["logo_path"], "w500", read_only=read_only)

    imdb_score = (local_match.get("average_rating") if in_library else None) or item.get("imdb_rating")
    douban_score = (local_match.get("douban_rating") if in_library else None) or item.get("douban_rating")
    tmdb_score = item.get("tmdb_rating")

    ratings_list: list[dict] = []
    if imdb_score is not None:
        ratings_list.append({
            "key": "imdb", "label": "IMDb", "score": f"{float(imdb_score):.1f}",
            "icon": url_for("static", filename=RATING_ICONS["imdb"]),
        })
    if douban_score is not None:
        ratings_list.append({
            "key": "douban", "label": "豆瓣", "score": f"{float(douban_score):.1f}",
            "icon": url_for("static", filename=RATING_ICONS["douban"]),
        })
    if tmdb_score is not None:
        ratings_list.append({
            "key": "tmdb", "label": "TMDB", "score": f"{float(tmdb_score):.1f}",
            "icon": url_for("static", filename=RATING_ICONS["tmdb"]),
        })

    if imdb_score is not None:
        primary_rating = round(float(imdb_score), 1)
        primary_rating_label = "IMDb"
    elif douban_score is not None:
        primary_rating = round(float(douban_score), 1)
        primary_rating_label = "豆瓣"
    elif tmdb_score is not None:
        primary_rating = round(float(tmdb_score), 1)
        primary_rating_label = "TMDB"
    else:
        primary_rating = None
        primary_rating_label = ""

    media_type = _item_media_type(item, local_match)
    untitled = "未命名电影" if media_type == "movie" else "未命名剧集"
    title = (
        local_match["display_title"]
        if in_library and local_match.get("display_title")
        else item.get("title") or item.get("original_title") or untitled
    )
    original_title = item.get("original_title") or (local_match.get("original_title") if in_library else "") or ""
    year = item.get("year") or (local_match.get("start_year") if in_library else None)
    overview = (local_match.get("overview") if in_library and local_match.get("overview") else item.get("overview") or "")
    countries = [TV_COUNTRIES.get(code, code) for code in (item.get("origin_country") or [])][:2]
    honors = _find_honors(item, local_match, honors_by_imdb, honors_by_tmdb)
    external_links = _build_external_links(item, local_match)
    tmdb_id = item.get("tmdb_id") or (local_match.get("tmdb_id") if local_match else None)
    imdb_id = str(item.get("imdb_id") or (local_match.get("title_id") if local_match else "") or "").strip()
    douban_id = str(item.get("douban_id") or (local_match.get("douban_id") if local_match else "") or "").strip()

    winner_name = (item.get("winner_name") or "").strip()
    winner_english = (item.get("winner_english_name") or "").strip()
    portrait_url = (
        _remote_tmdb_url(item["person_profile_path"], "w342", read_only=read_only)
        if item.get("person_profile_path")
        else ""
    )
    person_tmdb_id = item.get("person_tmdb_id")
    try:
        person_tmdb_id = int(person_tmdb_id) if person_tmdb_id is not None else None
    except (TypeError, ValueError):
        person_tmdb_id = None
    preview_genres = [
        TV_GENRES[gid] for gid in (item.get("genre_ids") or []) if gid in TV_GENRES
    ][:3]
    if not preview_genres:
        preview_genres = [
            GENRE_LABELS_ZH.get(name, TV_GENRES.get(name, name) if isinstance(name, int) else GENRE_LABELS_ZH.get(str(name), str(name)))
            for name in (item.get("genres") or [])
        ][:3]
    person_payload = None
    if person_tmdb_id or winner_name:
        person_payload = {
            "id": person_tmdb_id,
            "name": winner_name,
            "english_name": winner_english,
            "portrait_url": portrait_url,
            "preview_url": (
                url_for("api_person_preview", id=person_tmdb_id) if person_tmdb_id else ""
            ),
        }
    effective_note = note
    if winner_name and not effective_note:
        effective_note = f"{winner_name}" + (f" ({winner_english})" if winner_english and winner_english != winner_name else "")

    sub_parts = []
    if year:
        sub_parts.append(str(year))
    if item.get("network"):
        sub_parts.append(item["network"])
    elif countries:
        sub_parts.append(" / ".join(countries))
    elif item.get("genres"):
        sub_parts.append(item["genres"][0])

    preview_payload = {
        "media_type": media_type,
        "title": title,
        "original_title": original_title if original_title and original_title != title else "",
        "year": year or "",
        "network": "" if media_type == "movie" else (item.get("network") or ""),
        "countries": countries,
        "seasons_count": None if media_type == "movie" else item.get("seasons_count"),
        "runtime_label": _format_preview_runtime(item.get("runtime_minutes") or (local_match.get("runtime_minutes") if in_library else None)) if media_type == "movie" else "",
        "director": (item.get("director") or "") if media_type == "movie" else "",
        "genres": preview_genres,
        "overview": overview,
        "poster_url": poster_url,
        "backdrop_url": backdrop_url,
        "logo_url": logo_url,
        "is_portrait_backdrop": is_portrait_backdrop,
        "ratings": ratings_list,
        "in_library": in_library,
        "detail_url": detail_link,
        "external_links": external_links,
        "honors": [
            {
                "award_name": h["award_name"],
                "award_short": h.get("award_short") or h["award_name"],
                "edition_label": h["edition_label"],
                "category": h["category"],
                "logo_url": h.get("logo_url") or "",
                "logo_kind": h.get("logo_kind", "emblem"),
                "href": h["href"],
            }
            for h in honors[:1]
        ],
        "category": category,
        "note": effective_note,
        "tmdb_id": tmdb_id,
        "imdb_id": imdb_id,
        "douban_id": douban_id,
        "enrich_url": (
            url_for("api_tv_preview", tmdb_id=tmdb_id, media_type=media_type)
            if (tmdb_id and not in_library and not read_only)
            else ""
        ),
    }

    return {
        "rank": rank if rank is not None else item.get("rank"),
        "tmdb_id": tmdb_id,
        "media_type": media_type,
        "genre_ids": item.get("genre_ids", []),
        "origin_country": item.get("origin_country", []),
        "group": item.get("group") or "",
        "title": title,
        "original_title": original_title,
        "year": year,
        "network": item.get("network") or "",
        "subtitle": " · ".join(sub_parts),
        "category": category,
        "category_en": item.get("category_en") or "",
        "note": effective_note,
        "winner_name": winner_name,
        "winner_english_name": winner_english,
        "winner_initials": _winner_initials(winner_name, winner_english),
        "person_tmdb_id": person_tmdb_id,
        "person": person_payload,
        "portrait_url": portrait_url,
        "rating": primary_rating,
        "rating_label": primary_rating_label,
        "ratings": ratings_list,
        "in_library": in_library,
        "detail_url": detail_link,
        "poster_url": poster_url,
        "poster_tone_path": poster_tone_path,
        "backdrop_url": backdrop_url,
        "logo_url": logo_url,
        "logo_lifted": bool(item.get("logo_lifted")),
        "transition_src": transition_src,
        "is_portrait_backdrop": is_portrait_backdrop,
        "external_links": external_links,
        "honors": honors,
        "preview": preview_payload,
    }


def build_picks(library, awards, sources):
    """本地类型分布作为初始偏好。跨来源按媒体类型和 TMDB 编号合并。"""
    from collections import Counter
    from itertools import zip_longest

    honors = _build_honors_map(awards)
    counts = Counter()
    local = []
    for row in library["items"]:
        genres = [g.strip() for g in (row["genres"] or "").split(",") if g.strip()]
        counts.update(GENRE_LABELS_ZH.get(g, g) for g in genres)
        local.append(dict(media_type="movie" if row["title_type"] == "movie" else "tv",
                          imdb_id=row["title_id"], tmdb_id=row["tmdb_id"], genres=genres))

    candidates = {}
    for group in zip_longest(local, *sources):
        for row in group:
            if not row:
                continue
            media = _item_media_type(row)
            match = _match_library(row, library)
            key = match["title_id"] if match else f"tmdb-{media}-{row['tmdb_id']}" if row.get("tmdb_id") else row.get("imdb_id")
            if not key:
                continue
            # 同一作品常在榜单有类型、在奖项有标志图。
            item = candidates.setdefault(key, {})
            for field, value in row.items():
                if value and not item.get(field):
                    item[field] = value

    cards = []
    for key, item in candidates.items():
        card = _build_tv_card(item, library, *honors)["preview"]
        if not card["backdrop_url"] or card["is_portrait_backdrop"]:
            continue
        card["title_id"] = key
        cards.append(card)

    def relevance(card):
        tags = card["genres"]
        return sum(counts[g] for g in tags) / max(1, len(tags))

    # 按片库口味优先展示库外作品，每四张穿插一张熟悉的作品。
    new = sorted((c for c in cards if not c["in_library"]), key=relevance, reverse=True)
    familiar = [c for c in cards if c["in_library"]]
    deck = []
    for i in range(max((len(new) + 2) // 3, len(familiar))):
        deck.extend(new[i * 3:i * 3 + 3])
        deck.extend(familiar[i:i + 1])
    return deck


def _build_chart_view(
    chart_data: dict,
    library_index: dict,
    honors_by_imdb: dict,
    honors_by_tmdb: dict,
    *,
    read_only: bool,
) -> dict:
    raw_items = chart_data.get("items") or []
    # 日周榜只构建本页卡片。全榜计数只需查索引，无需为其余作品拼装图片、评分和预览。
    total = len(raw_items)
    start = 0
    has_more = bool(chart_data.get("has_more"))
    in_library_count = None
    if not read_only and chart_data.get("period") not in DISCOVER_PERIODS and total > 0:
        start = (chart_data.get("page", 1) - 1) * CHART_PAGE_SIZE
        end = start + CHART_PAGE_SIZE
        has_more = end < total
        if start or has_more:
            in_library_count = sum(_match_library(item, library_index) is not None for item in raw_items)
            raw_items = raw_items[start:end]
    cards = [
        _build_tv_card(
            item,
            library_index,
            honors_by_imdb,
            honors_by_tmdb,
            rank=item.get("rank", index),
            read_only=read_only,
        )
        for index, item in enumerate(raw_items, start=start + 1)
    ]
    return {
        "source": chart_data.get("source", "global"),
        "period": chart_data.get("period", "day"),
        "source_label": SOURCE_LABELS.get(chart_data.get("source", "global"), "全球热播"),
        "period_label": CHART_LABELS.get(chart_data.get("period", "day"), "每日"),
        "updated_at": chart_data.get("updated_at", ""),
        "updated_label": _format_updated_label(chart_data.get("updated_at", "")),
        "stale": bool(chart_data.get("stale")),
        "top3": cards[:3] if chart_data.get("page", 1) == 1 else [],
        "rail": cards[3:] if chart_data.get("page", 1) == 1 else cards,
        "page": chart_data.get("page", 1),
        "revision": chart_data.get("revision", ""),
        "genre": chart_data.get("genre", 0),
        "country": chart_data.get("country", ""),
        "has_more": has_more,
        "unavailable": bool(chart_data.get("unavailable")),
        "items": cards,
        "total": total,
        "in_library_count": in_library_count if in_library_count is not None else sum(
            1 for card in cards if card["in_library"]
        ),
    }


def build_home_recommendations(
    charts_bundle: dict[str, dict],
    awards_archive: dict,
    library_index: dict,
    *,
    read_only: bool = False,
) -> dict:
    """构建首页剧集热度榜和获奖合集。"""
    honors_by_imdb, honors_by_tmdb = _build_honors_map(awards_archive)

    charts_map = {
        key: _build_chart_view({**data, "items": data["items"][:18]}, library_index,
                               honors_by_imdb, honors_by_tmdb, read_only=read_only)
        for key, data in charts_bundle.items()
    }
    default_key = "global_day"
    if not (charts_map.get(default_key) or {}).get("items") and (charts_map.get("global_week") or {}).get("items"):
        default_key = "global_week"
    active_chart = charts_map.get(default_key) or _build_chart_view(
        {"source": "global", "period": "day", "items": []},
        library_index,
        honors_by_imdb,
        honors_by_tmdb,
        read_only=read_only,
    )

    # 只选当届作品和获奖者，跨奖项重复的画面往后排。
    award_rows: list[dict] = []
    shown_positions: dict[str, int] = {}
    for award in awards_archive.get("awards") or []:
        editions = award.get("editions") or []
        if not editions:
            continue
        latest_ed = editions[0]
        entries = latest_ed.get("entries") or []
        shows = [e for e in entries if e.get("group") == "flagship" and e.get("poster_path")]
        # 同一人可能凭多部剧获奖，首页只展示一次肖像，完整名单仍按奖项保留。
        portraits = {}
        for entry in entries:
            if entry.get("winner_name") and entry.get("person_profile_path"):
                portraits.setdefault(entry["person_profile_path"], entry)
        people = list(portraits.values())
        shows.sort(key=lambda e: shown_positions.get(e["poster_path"], -1))
        people.sort(key=lambda e: shown_positions.get(e["person_profile_path"], -1))

        posters: list[dict] = []
        # 作品叠放在前，获奖者独立排列，键盘焦点顺序与视觉顺序一致。
        for entry in shows[:3] + people[:6]:
            card = _build_tv_card(
                entry,
                library_index,
                honors_by_imdb,
                honors_by_tmdb,
                category=entry.get("category", ""),
                note=entry.get("note", ""),
                read_only=read_only,
            )
            label = f"《{card['title']}》"
            if card["portrait_url"]:
                original = entry.get("winner_original_name") or card["winner_english_name"] or card["winner_name"]
                translated = card["winner_name"] if original != card["winner_name"] else card["winner_english_name"]
                card["original_name"] = original
                card["secondary_name"] = translated if translated != original else ""
                label = " · ".join(filter(None, (original, card["secondary_name"], label)))
            card["cover_label"] = label
            posters.append(card)
            shown_positions[entry.get("person_profile_path") or entry["poster_path"]] = len(posters)

        award_rows.append(
            {
                "id": award["id"],
                "name": award["name"],
                "english_name": award["english_name"],
                "introduction": award.get("introduction", ""),
                "logo_url": url_for("static", filename=award["logo"]),
                "logo_shape": AWARD_LOGO_SHAPES.get(award["id"], "tall"),
                "latest_edition": award.get("latest_edition") or latest_ed.get("edition_label", ""),
                "shows": [card for card in posters if not card["portrait_url"]],
                "people": [card for card in posters if card["portrait_url"]],
                "href": url_for("tv_awards_page", award=award["id"], edition=latest_ed.get("key", "2026")),
            }
        )

    return {
        "trending": {
            "active_source": active_chart["source"],
            "active_period": active_chart["period"],
            **_chart_tabs(active_chart["source"], active_chart["period"]),
            "active": active_chart,
            "charts": charts_map,
            "all_url": url_for("tv_charts_page", source=active_chart["source"], period=active_chart["period"]),
            "api_url": url_for("api_tv_charts"),
        },
        "awards_wall": {"rows": award_rows},
    }


def _chart_tabs(source: str, period: str) -> dict:
    return {
        "period_tabs": [
            {"key": key, "label": label, "active": key == period,
             "href": url_for("tv_charts_page", source=source, period=key)}
            for key, label in PERIOD_LABELS.items()
        ],
    }


def build_charts_page_viewmodel(
    chart_data: dict, awards_archive: dict, library_index: dict, *, read_only: bool = False,
) -> dict:
    honors_by_imdb, honors_by_tmdb = _build_honors_map(awards_archive)
    chart = _build_chart_view(chart_data, library_index, honors_by_imdb, honors_by_tmdb, read_only=read_only)
    period, genre, country = chart["period"], chart["genre"], chart["country"]
    discover = period in DISCOVER_PERIODS
    filters = {"genre": genre or None, "country": country or None}

    def link(key, page=1):
        extra = {}
        if not read_only and not discover and page > 1 and chart.get("revision"):
            extra["rev"] = chart["revision"]
        return url_for("tv_charts_page", period=key, page=page if page > 1 else None,
                       **extra, **({} if read_only else filters))

    return {
        "title": "剧集热度",
        "description": f"TMDB · {CHART_LABELS[period]}剧集",
        "source": chart["source"],
        "period": period,
        "chart": chart,
        "read_only": read_only,
        "discover": discover,
        "page_size": CHART_PAGE_SIZE,
        "filtered_trend": not discover and bool(genre or country),
        "hint": {"rated": "至少 200 票", "airing": "今天起 7 天内播出"}.get(period, ""),
        "genres": [{"key": str(k), "label": v} for k, v in TV_GENRES.items()],
        "countries": [{"key": k, "label": v} for k, v in TV_COUNTRIES.items()],
        "period_tabs": [{"key": k, "label": v, "active": k == period, "href": link(k)}
                        for k, v in CHART_LABELS.items()],
        "all_url": link(period, chart["page"]),
        "next_url": link(period, chart["page"] + 1) if chart["has_more"] else "",
    }


def build_awards_page_viewmodel(
    awards_archive: dict,
    library_index: dict,
    *,
    award_id: str = "emmy",
    edition_key: str = "2026",
    read_only: bool = False,
) -> dict:
    """按奖项保留每个获奖名额，同一作品或影人可以多次出现。"""
    honors_by_imdb, honors_by_tmdb = _build_honors_map(awards_archive)
    awards_list = awards_archive.get("awards") or []
    tabs_raw = awards_archive.get("edition_tabs") or [
        {"key": "2026", "label": "2026 届"},
        {"key": "2025", "label": "2025 届"},
        {"key": "classic", "label": "历届经典"},
    ]
    valid_editions = {tab["key"] for tab in tabs_raw}
    active_edition_key = edition_key if edition_key in valid_editions else tabs_raw[0]["key"]

    valid_awards = {a["id"] for a in awards_list}
    active_award_id = award_id if award_id in valid_awards else (awards_list[0]["id"] if awards_list else "emmy")
    active_award_raw = next((a for a in awards_list if a["id"] == active_award_id), None)

    award_tabs = [
        {
            "id": a["id"],
            "label": a.get("short_name") or a["name"],
            "name": a["name"],
            "active": a["id"] == active_award_id,
            "href": url_for("tv_awards_page", award=a["id"], edition=active_edition_key),
        }
        for a in awards_list
    ]

    edition_tabs = [
        {
            "key": tab["key"],
            "label": EDITION_SHORT_LABELS.get(tab["key"], tab["label"]),
            "full_label": tab["label"],
            "active": tab["key"] == active_edition_key,
            "href": url_for("tv_awards_page", award=active_award_id, edition=tab["key"]),
        }
        for tab in tabs_raw
    ]

    flagship: list[dict] = []
    groups = {"leading": [], "supporting": [], "craft": []}
    active_award: dict | None = None

    if active_award_raw:
        editions = active_award_raw.get("editions") or []
        edition = next((e for e in editions if e.get("key") == active_edition_key), editions[0] if editions else None)
        entries_raw = (edition.get("entries") or []) if edition else []

        for raw in entries_raw:
            is_work = raw.get("group") == "flagship"
            card = _build_tv_card(
                raw,
                library_index,
                honors_by_imdb,
                honors_by_tmdb,
                category=raw.get("category", ""),
                note=raw.get("note", ""),
                backdrop_size="w1280" if is_work else "w780",
                read_only=read_only,
            )
            if is_work:
                flagship.append(card)
            else:
                groups[raw["group"]].append(card)

        active_award = {
            "id": active_award_raw["id"],
            "name": active_award_raw["name"],
            "short_name": active_award_raw.get("short_name") or active_award_raw["name"],
            "english_name": active_award_raw["english_name"],
            "description": active_award_raw.get("description", ""),
            "logo_url": url_for("static", filename=active_award_raw["logo"]),
            "logo_kind": active_award_raw.get("logo_kind", "emblem"),
            "logo_shape": AWARD_LOGO_SHAPES.get(active_award_raw["id"], "tall"),
            "edition_short": (edition.get("edition_short") if edition else "") or (edition.get("edition_label") if edition else ""),
            "edition_label": edition.get("edition_label", "") if edition else "",
        }

    return {
        "title": f"{active_award['name']} · 权威获奖剧集" if active_award else "权威获奖剧集",
        "description": "艾美奖、金球奖、BAFTA、白玉兰与百想年度荣誉殿堂",
        "active_award_id": active_award_id,
        "active_edition": active_edition_key,
        "updated_at": awards_archive.get("updated_at", ""),
        "award_tabs": award_tabs,
        "edition_tabs": edition_tabs,
        "award": active_award,
        "flagship": flagship,
        "chapters": [
            {"key": key, "title": title, "entries": groups[key]}
            for key, title in (("leading", "主角"), ("supporting", "配角"), ("craft", "导演与编剧"))
            if groups[key]
        ],
    }


def build_detail_honors(honors: list[dict], *, series: bool = False) -> list[dict]:
    """剧集只显示一项代表奖，优先剧集大奖，同优先级沿用档案顺序。"""
    if series and honors:
        honors = [next((h for h in honors if h.get("group") == "flagship"), honors[0])]
    items: list[dict] = []
    seen_award_ed: dict[tuple[str, str], int] = {}
    for honor in honors:
        key = (honor["award_id"], honor["edition_key"])
        seen_award_ed[key] = seen_award_ed.get(key, 0) + 1
        if seen_award_ed[key] > 2:
            continue
        category = honor["category"]
        if series and honor["edition_key"] == "classic":
            # 历届经典的分项名带有届次前缀，具体届次保留在悬停提示中。
            category = category.split(" · ", 1)[-1]
        items.append(
            {
                "award_id": honor["award_id"],
                "award_name": honor["award_name"],
                "award_short": honor["award_short"],
                "logo_url": url_for("static", filename=honor["logo"]),
                "logo_kind": honor.get("logo_kind", "emblem"),
                "edition_label": honor["edition_label"],
                "category": category,
                "label": f"{honor['award_short']} · {honor['edition_label']} {honor['category']}",
                "href": url_for("tv_awards_page", award=honor["award_id"], edition=honor["edition_key"]),
            }
        )
    return items
