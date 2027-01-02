"""剧集推荐与获奖殿堂使用的只读库内索引查询。"""

from __future__ import annotations

import sqlite3
from contextlib import closing
from pathlib import Path
from sqlite3 import Connection

from queries._shared import CARD_ARTWORK_SQL, dictionaries


def get_library_tv_index(db: Connection) -> dict:
    """一次读取已入库剧集（含主图），返回按 title_id / tmdb_id / douban_id 索引的映射。"""
    rows = db.execute(
        f"""
        SELECT title.title_id,
               title.tmdb_id,
               title.douban_id,
               title.title_type,
               title.display_title,
               title.original_title,
               title.start_year,
               title.end_year,
               title.average_rating,
               title.douban_rating,
               title.overview,
               {CARD_ARTWORK_SQL}
          FROM title_basic AS title
         WHERE title.title_type = 'series'
         ORDER BY title.added_at DESC,
                  title.display_title COLLATE NOCASE
        """
    )
    items = dictionaries(rows)
    by_imdb: dict[str, dict] = {}
    by_tmdb: dict[int, dict] = {}
    by_douban: dict[str, dict] = {}
    by_title: dict[str, dict] = {}
    for item in items:
        if item.get("title_id"):
            by_imdb[str(item["title_id"]).lower()] = item
        if item.get("tmdb_id") is not None:
            try:
                by_tmdb[int(item["tmdb_id"])] = item
            except (TypeError, ValueError):
                pass
        if item.get("douban_id"):
            by_douban[str(item["douban_id"]).strip()] = item
        for field in ("display_title", "original_title"):
            text = (item.get(field) or "").strip().lower()
            if text:
                by_title.setdefault(text, item)
    return {
        "items": items,
        "by_imdb": by_imdb,
        "by_tmdb": by_tmdb,
        "by_douban": by_douban,
        "by_title": by_title,
    }


def get_library_credit_index(db: Connection) -> dict:
    """一次读取已入库电影与剧集，按 (title_type, tmdb_id) 索引，供人物代表作品匹配。"""
    rows = db.execute(
        f"""
        SELECT title.title_id,
               title.tmdb_id,
               title.douban_id,
               title.title_type,
               title.display_title,
               title.original_title,
               title.start_year,
               title.end_year,
               title.average_rating,
               title.douban_rating,
               title.overview,
               {CARD_ARTWORK_SQL}
          FROM title_basic AS title
         WHERE title.title_type IN ('series', 'movie')
           AND title.tmdb_id IS NOT NULL
         ORDER BY title.added_at DESC,
                  title.display_title COLLATE NOCASE
        """
    )
    items = dictionaries(rows)
    by_key: dict[tuple[str, int], dict] = {}
    for item in items:
        try:
            tmdb_id = int(item["tmdb_id"])
        except (TypeError, ValueError):
            continue
        media = "tv" if item.get("title_type") == "series" else "movie"
        by_key.setdefault((media, tmdb_id), item)
    return {"items": items, "by_media_tmdb": by_key}


def get_library_media_index(db: Connection) -> dict:
    """一次读取已入库电影与剧集，按媒体类型分开索引，避免 TMDB 重号串库。"""
    rows = db.execute(
        f"""
        SELECT title.title_id,
               title.tmdb_id,
               title.douban_id,
               title.title_type,
               title.display_title,
               title.original_title,
               title.start_year,
               title.end_year,
               title.runtime_minutes,
               title.genres,
               title.average_rating,
               title.douban_rating,
               title.overview,
               {CARD_ARTWORK_SQL}
          FROM title_basic AS title
         WHERE title.title_type IN ('series', 'movie')
         ORDER BY title.added_at DESC,
                  title.display_title COLLATE NOCASE
        """
    )
    items = dictionaries(rows)
    by_imdb: dict[str, dict] = {}
    by_media_tmdb: dict[tuple[str, int], dict] = {}
    by_media_douban: dict[tuple[str, str], dict] = {}
    by_media_title: dict[tuple[str, str], dict] = {}
    for item in items:
        media = "tv" if item.get("title_type") == "series" else "movie"
        if item.get("title_id"):
            by_imdb[str(item["title_id"]).lower()] = item
        if item.get("tmdb_id") is not None:
            try:
                by_media_tmdb.setdefault((media, int(item["tmdb_id"])), item)
            except (TypeError, ValueError):
                pass
        if item.get("douban_id"):
            by_media_douban.setdefault((media, str(item["douban_id"]).strip()), item)
        for field in ("display_title", "original_title"):
            text = (item.get(field) or "").strip().lower()
            if text:
                by_media_title.setdefault((media, text), item)
    return {
        "items": items,
        "by_imdb": by_imdb,
        "by_media_tmdb": by_media_tmdb,
        "by_media_douban": by_media_douban,
        "by_media_title": by_media_title,
        "by_tmdb": {},
        "by_douban": {},
        "by_title": {},
    }


def lookup_local_imdb_ratings(imdb_ids: list[str], index_path: Path | None = None) -> dict[str, float]:
    """从本机 imdb/index.sqlite3 批量读取 IMDb 官方评分；文件不存在或格式不符时返回空字典。"""
    if index_path is None:
        from services import paths

        index_path = paths.DATA_DIR / "imdb" / "index.sqlite3"
    if not index_path.is_file():
        return {}
    numeric_map: dict[int, str] = {}
    for raw in imdb_ids:
        value = str(raw or "").strip().lower()
        if value.startswith("tt") and value[2:].isdigit():
            numeric_map[int(value[2:])] = value
    if not numeric_map:
        return {}
    ratings: dict[str, float] = {}
    keys = list(numeric_map.keys())
    try:
        with closing(sqlite3.connect(f"file:{index_path.as_posix()}?mode=ro", uri=True)) as db:
            for start in range(0, len(keys), 400):
                chunk = keys[start : start + 400]
                placeholders = ", ".join("?" for _ in chunk)
                rows = db.execute(
                    f"""
                    SELECT title,
                           rating
                      FROM rating
                     WHERE title IN ({placeholders})
                    """,
                    tuple(chunk),
                ).fetchall()
                for tid, score in rows:
                    if score is None:
                        continue
                    value = round(score / 10.0, 1) if score > 10 else round(float(score), 1)
                    ratings[numeric_map[int(tid)]] = value
    except sqlite3.Error:
        return {}
    return ratings
