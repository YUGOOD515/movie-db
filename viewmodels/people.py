"""发现页人物预览弹窗的展示数据。"""

from __future__ import annotations

from datetime import date, datetime

from flask import url_for

DEPARTMENT_LABELS = {
    "Acting": "演员",
    "Directing": "导演",
    "Writing": "编剧",
    "Production": "制片",
    "Camera": "摄影",
    "Editing": "剪辑",
    "Sound": "音效",
    "Art": "美术",
    "Crew": "剧组",
    "Costume & Make-Up": "服装化妆",
    "Visual Effects": "视觉特效",
    "Lighting": "灯光",
    "Creator": "主创",
}

OVERVIEW_LIMIT = 220
CREDIT_LIMIT = 12
# TMDB 类型：新闻、真人秀、脱口秀。嘉宾出镜不算代表作品。
NON_FICTION_GENRES = {10763, 10764, 10767}
GUEST_EPISODES = 2


def _has_cjk(text: str) -> bool:
    return any("\u4e00" <= ch <= "\u9fff" for ch in text)


def _parse_date(value: str | None) -> date | None:
    text = str(value or "").strip()
    if len(text) < 10:
        return None
    try:
        return datetime.strptime(text[:10], "%Y-%m-%d").date()
    except ValueError:
        return None


def _age_years(born: date, until: date) -> int:
    years = until.year - born.year
    if (until.month, until.day) < (born.month, born.day):
        years -= 1
    return max(0, years)


def _format_birth(birthday: str | None, deathday: str | None, place: str | None) -> str:
    born = _parse_date(birthday)
    died = _parse_date(deathday)
    parts: list[str] = []
    if born:
        label = f"{born.year}年{born.month}月{born.day}日"
        end = died or date.today()
        age = _age_years(born, end)
        if died:
            parts.append(f"{label}－{died.year}年{died.month}月{died.day}日（享年 {age} 岁）")
        else:
            parts.append(f"{label}（{age} 岁）")
    if place:
        parts.append(place.strip())
    return " · ".join(part for part in parts if part)


def _pick_names(tmdb: dict | None, archive: dict | None) -> tuple[str, str]:
    tmdb = tmdb or {}
    archive = archive or {}
    tmdb_name = str(tmdb.get("name") or "").strip()
    archive_name = str(archive.get("name") or "").strip()
    english = str(archive.get("english_name") or "").strip()
    original = str(archive.get("original_name") or "").strip()
    if archive_name and _has_cjk(archive_name):
        primary = archive_name
    elif tmdb_name and _has_cjk(tmdb_name):
        primary = tmdb_name
    else:
        primary = archive_name or tmdb_name or "未命名人物"
    secondary = ""
    for candidate in (english, original, tmdb_name):
        text = str(candidate or "").strip()
        if text and text != primary:
            secondary = text
            break
    return primary, secondary


def _credit_year(item: dict) -> int | None:
    raw = item.get("first_air_date") or item.get("release_date") or ""
    text = str(raw)[:4]
    return int(text) if text.isdigit() else None


def _credit_title(item: dict) -> str:
    return str(item.get("name") or item.get("title") or item.get("original_name") or item.get("original_title") or "").strip()


def _is_guest(row: dict, role: str) -> bool:
    """以本人身份出镜、综艺访谈，或只参与一两集的剧集。"""
    if role.casefold().startswith(("self", "himself", "herself")) or NON_FICTION_GENRES & set(row.get("genre_ids") or []):
        return True
    episodes = row.get("episode_count")
    return row.get("media_type") == "tv" and isinstance(episodes, int) and episodes <= GUEST_EPISODES


def _collect_credits(tmdb: dict | None, awarded: set[tuple[str, int]] = frozenset()) -> list[dict]:
    """代表作品：获奖作品在前，其余按评分人数排序；客串只在没有其他作品时展示。"""
    credits = (tmdb or {}).get("combined_credits") or {}
    merged: dict[tuple[str, int], dict] = {}
    for row in list(credits.get("cast") or []) + list(credits.get("crew") or []):
        media = row.get("media_type")
        if media not in ("tv", "movie") or row.get("adult"):
            continue
        try:
            tmdb_id = int(row.get("id"))
        except (TypeError, ValueError):
            continue
        key = (media, tmdb_id)
        role = str(row.get("character") or row.get("job") or "").strip()
        current = merged.get(key)
        votes = int(row.get("vote_count") or 0)
        guest = _is_guest(row, role)
        if current is None:
            merged[key] = {
                "media_type": media,
                "tmdb_id": tmdb_id,
                "title": _credit_title(row) or "未命名作品",
                "year": _credit_year(row),
                "poster_path": row.get("poster_path") or "",
                "role": role,
                "votes": votes,
                "guest": guest,
            }
            continue
        current["votes"] = max(current["votes"], votes)
        current["guest"] = current["guest"] and guest
        if role and role not in current["role"]:
            current["role"] = " / ".join(part for part in (current["role"], role) if part)
        if not current["poster_path"] and row.get("poster_path"):
            current["poster_path"] = row["poster_path"]
        if not current["title"] or current["title"] == "未命名作品":
            current["title"] = _credit_title(row) or current["title"]
    def is_awarded(item):
        return (item["media_type"], item["tmdb_id"]) in awarded

    works = [item for item in merged.values() if is_awarded(item) or not item["guest"]] or list(merged.values())
    works.sort(key=lambda item: (is_awarded(item), item["votes"]), reverse=True)
    return works[:CREDIT_LIMIT]


def build_person_preview(
    payload: dict,
    library_index: dict,
    *,
    read_only: bool = False,
    image_url=None,
) -> dict:
    """把人物原始资料整理成预览弹窗字段。"""
    from viewmodels.recommendations import _remote_tmdb_url

    tmdb = payload.get("tmdb") or {}
    archive = payload.get("archive") or {}
    name, secondary = _pick_names(tmdb, archive)
    profile_path = tmdb.get("profile_path") or archive.get("profile_path") or ""
    portrait_url = ""
    if profile_path:
        portrait_url = image_url(profile_path) if image_url else _remote_tmdb_url(
            profile_path, "w342", read_only=read_only
        )
    department = DEPARTMENT_LABELS.get(str(tmdb.get("known_for_department") or ""), "")
    biography = str(tmdb.get("biography") or "").strip()
    overview_short = biography
    truncated = False
    if len(biography) > OVERVIEW_LIMIT:
        overview_short = biography[:OVERVIEW_LIMIT].rstrip() + "…"
        truncated = True

    awards = []
    for honor in archive.get("awards") or []:
        awards.append(
            {
                "award_name": honor["award_name"],
                "award_short": honor.get("award_short") or honor["award_name"],
                "logo_url": url_for("static", filename=honor["logo"]),
                "logo_kind": honor.get("logo_kind", "emblem"),
                "edition_label": honor["edition_label"],
                "category": honor["category"],
                "title": honor["title"],
                "href": url_for("tv_awards_page", award=honor["award_id"], edition=honor["edition_key"]),
            }
        )

    library = library_index.get("by_media_tmdb") or {}
    credits = []
    awarded = {
        (honor.get("media_type") or "tv", int(honor["tmdb_id"]))
        for honor in archive.get("awards") or [] if honor.get("tmdb_id")
    }
    for item in _collect_credits(tmdb, awarded):
        local = library.get((item["media_type"], item["tmdb_id"]))
        in_library = local is not None
        poster_url = ""
        if in_library and local.get("poster_path"):
            poster_url = url_for("static", filename=local["poster_path"])
        elif item.get("poster_path"):
            poster_url = _remote_tmdb_url(item["poster_path"], "w342", read_only=read_only)
        title = (local.get("display_title") if in_library and local.get("display_title") else item["title"])
        credits.append(
            {
                "media_type": item["media_type"],
                "tmdb_id": item["tmdb_id"],
                "title": title,
                "year": item.get("year") or (local.get("start_year") if in_library else None),
                "role": item.get("role") or "",
                "poster_url": poster_url,
                "in_library": in_library,
                "detail_url": url_for("title_detail", title_id=local["title_id"]) if in_library else "",
                "preview_url": (
                    url_for("api_tv_preview", tmdb_id=item["tmdb_id"], media_type=item["media_type"])
                    if item["media_type"] in ("tv", "movie") and not in_library
                    else ""
                ),
            }
        )

    imdb_id = str((tmdb.get("external_ids") or {}).get("imdb_id") or tmdb.get("imdb_id") or "").strip()
    person_id = int(payload["person_tmdb_id"])
    links = [{"label": "TMDB", "url": f"https://www.themoviedb.org/person/{person_id}"}]
    if imdb_id:
        links.append({"label": "IMDb", "url": f"https://www.imdb.com/name/{imdb_id}/"})

    return {
        "id": person_id,
        "name": name,
        "secondary_name": secondary,
        "portrait_url": portrait_url,
        "department": department,
        "birth_label": _format_birth(tmdb.get("birthday"), tmdb.get("deathday"), tmdb.get("place_of_birth")),
        "overview": biography,
        "overview_short": overview_short,
        "overview_truncated": truncated,
        "awards": awards,
        "credits": credits,
        "external_links": links,
        "stale": bool(payload.get("stale")),
    }
