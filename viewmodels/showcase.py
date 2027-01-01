"""沉浸式海报墙视图模型：纯展示用的全库背景图、Logo、星级与多平台评分。"""

from __future__ import annotations

from flask import url_for

from viewmodels.cards import format_year
from viewmodels.title import format_ratings


def _compute_stars(row: dict) -> float | None:
    """将主评分换算为 0.5 步进的五星制（0.5 - 5.0），无评分时返回 None。"""
    raw_five: float | None = None
    if row.get("average_rating") is not None:
        raw_five = float(row["average_rating"]) / 2.0
    elif row.get("douban_rating") is not None:
        raw_five = float(row["douban_rating"]) / 2.0
    elif row.get("letterboxd_score") is not None:
        raw_five = float(row["letterboxd_score"])
    elif row.get("metacritic_score") is not None:
        raw_five = float(row["metacritic_score"]) / 20.0
    elif row.get("rt_critics_score") is not None:
        raw_five = float(row["rt_critics_score"]) / 20.0
    if raw_five is None or raw_five <= 0:
        return None
    snapped = round(raw_five * 2.0) / 2.0
    return max(0.5, min(5.0, snapped))


def build_showcase_viewmodel(rows: list[dict], *, static_urls: bool = False) -> list[dict]:
    items = []
    for row in rows:
        backdrop = row.get("backdrop_path")
        if not backdrop:
            continue
        logo = row.get("logo_path")
        ratings = []
        for rating in format_ratings(row)[:4]:
            entry = {
                "key": rating["key"],
                "name": rating["name"],
                "icon": rating["icon"],
                "score": rating["score"],
            }
            if static_urls:
                entry["icon_url"] = url_for("static", filename=rating["icon"])
            ratings.append(entry)
        item = {
            "title_id": row["title_id"],
            "title": row["display_title"],
            "year": format_year(row),
            "backdrop": backdrop,
            "logo": logo,
            "rating": row.get("average_rating"),
            "stars": _compute_stars(row),
            "ratings": ratings,
        }
        if static_urls:
            item["backdrop_url"] = url_for("static", filename=backdrop)
            item["logo_url"] = url_for("static", filename=logo) if logo else None
        items.append(item)
    return items
