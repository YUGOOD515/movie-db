"""发现页人物预览：TMDB 资料 + 本站获奖档案，失败时回退档案字段。"""

from __future__ import annotations

import logging
import os
from pathlib import Path

from services.tv_recommendations import get_awards_archive

logger = logging.getLogger(__name__)

PERSON_TTL = 7 * 24 * 3600


def find_person_archive(person_tmdb_id: int) -> dict | None:
    """从全部届次获奖档案汇总此人的姓名、肖像与获奖记录。"""
    target = int(person_tmdb_id)
    awards: list[dict] = []
    profile: dict | None = None
    seen: set[tuple[str, str, str, str]] = set()
    for award in get_awards_archive().get("awards") or []:
        for edition in award.get("editions") or []:
            year = _edition_year(edition)
            for entry in edition.get("entries") or []:
                raw_id = entry.get("person_tmdb_id")
                try:
                    matched = raw_id is not None and int(raw_id) == target
                except (TypeError, ValueError):
                    matched = False
                if not matched:
                    continue
                if profile is None:
                    profile = {
                        "person_tmdb_id": target,
                        "name": (entry.get("winner_name") or "").strip(),
                        "english_name": (entry.get("winner_english_name") or "").strip(),
                        "original_name": (entry.get("winner_original_name") or "").strip(),
                        "profile_path": entry.get("person_profile_path") or "",
                    }
                key = (award["id"], edition["key"], entry.get("category") or "", entry.get("title") or "")
                if key in seen:
                    continue
                seen.add(key)
                awards.append(
                    {
                        "award_id": award["id"],
                        "award_name": award["name"],
                        "award_short": award.get("short_name") or award["name"],
                        "logo": award["logo"],
                        "logo_kind": award.get("logo_kind", "emblem"),
                        "edition_key": edition["key"],
                        "edition_label": edition["edition_label"],
                        "year": year,
                        "category": entry.get("category") or "",
                        "title": entry.get("title") or "",
                        "tmdb_id": entry.get("tmdb_id"),
                        "imdb_id": entry.get("imdb_id") or "",
                        "media_type": entry.get("media_type") or "tv",
                    }
                )
    if profile is None:
        return None
    awards.sort(key=lambda row: (row.get("year") or 0, row.get("edition_label") or ""), reverse=True)
    return {**profile, "awards": awards}


def _edition_year(edition: dict) -> int:
    for field in ("year", "key", "edition_short", "edition_label"):
        text = str(edition.get(field) or "")
        digits = "".join(ch for ch in text[:4] if ch.isdigit())
        if len(digits) == 4:
            return int(digits)
    return 0


def get_person_preview(
    db_path: str | Path | None,
    person_tmdb_id: int,
    *,
    read_only: bool = False,
) -> dict | None:
    """读取人物预览。本地模式缓存 TMDB 资料 7 天；离线或失败时回退获奖档案。"""
    try:
        person_id = int(person_tmdb_id)
    except (TypeError, ValueError):
        return None
    if person_id <= 0:
        return None

    archive = find_person_archive(person_id)
    live = None
    offline = os.environ.get("MOVIEDB_TV_CHARTS_OFFLINE") == "1"
    if not read_only and db_path is not None and not offline:
        from models import local_store

        cache_key = f"tv_person:v1:{person_id}"
        cached, stale = local_store.cache_get_stale(db_path, cache_key)
        if isinstance(cached, dict) and not stale:
            live = cached
        else:
            from connectors import tmdb

            try:
                live = tmdb.fetch_person(person_id)
            except Exception as error:
                logger.info("获取 TMDB 人物资料失败（%s）：%s", person_id, type(error).__name__)
                live = cached if isinstance(cached, dict) else None
            else:
                if isinstance(live, dict):
                    local_store.cache_put(db_path, cache_key, live, ttl=PERSON_TTL)
                elif isinstance(cached, dict):
                    live = cached

    if live is None and archive is None:
        return None
    return {
        "person_tmdb_id": person_id,
        "tmdb": live if isinstance(live, dict) else None,
        "archive": archive,
        "stale": live is None,
    }
