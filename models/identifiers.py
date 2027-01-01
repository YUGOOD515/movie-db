"""统一的作品与单集主键（title_id）规范。

优先使用真实 IMDb ID（``tt[0-9]+``）；当冷门作品或部分单集在 IMDb 缺失映射时，
自动降级为稳定的兜底主键：
- TMDB 电影：``tmdb-m-<tmdb_id>``
- TMDB 剧集：``tmdb-tv-<tmdb_id>``
- TMDB 单集：``tmdb-ep-<tmdb_series_id>-s<season>e<episode>``
- 本地自定义作品（无 TMDB/IMDb）：``local-<hash>``，单集 ``local-<hash>-s<season>e<episode>``
"""

from __future__ import annotations

import hashlib
import re

IMDB_ID_PATTERN = re.compile(r"tt[0-9]+")
TMDB_MOVIE_ID_PATTERN = re.compile(r"tmdb-m-([1-9][0-9]*)")
TMDB_SERIES_ID_PATTERN = re.compile(r"tmdb-tv-([1-9][0-9]*)")
TMDB_EPISODE_ID_PATTERN = re.compile(r"tmdb-ep-([1-9][0-9]*)-s([0-9]+)e([1-9][0-9]*)")
LOCAL_ROOT_ID_PATTERN = re.compile(r"local-([a-z0-9]{6,24})")
LOCAL_EPISODE_ID_PATTERN = re.compile(r"(local-[a-z0-9]{6,24})-s([0-9]+)e([1-9][0-9]*)")
TITLE_ID_PATTERN = re.compile(
    r"(?:tt[0-9]+|tmdb-(?:m|tv)-[1-9][0-9]*|tmdb-ep-[1-9][0-9]*-s[0-9]+e[1-9][0-9]*"
    r"|local-[a-z0-9]{6,24}(?:-s[0-9]+e[1-9][0-9]*)?)"
)


def is_imdb_id(value: str | None) -> bool:
    return bool(isinstance(value, str) and IMDB_ID_PATTERN.fullmatch(value.strip()))


def is_valid_title_id(value: str | None) -> bool:
    return bool(isinstance(value, str) and TITLE_ID_PATTERN.fullmatch(value.strip()))


def is_tmdb_fallback_id(value: str | None) -> bool:
    return bool(isinstance(value, str) and value.strip().startswith("tmdb-"))


def is_local_id(value: str | None) -> bool:
    return bool(isinstance(value, str) and value.strip().startswith("local-"))


def tmdb_movie_id(tmdb_id: int) -> str:
    return f"tmdb-m-{int(tmdb_id)}"


def tmdb_series_id(tmdb_id: int) -> str:
    return f"tmdb-tv-{int(tmdb_id)}"


def tmdb_episode_id(series_tmdb_id: int, season_number: int, episode_number: int) -> str:
    return f"tmdb-ep-{int(series_tmdb_id)}-s{int(season_number)}e{int(episode_number)}"


def parse_tmdb_root_id(title_id: str | None) -> tuple[str, int] | None:
    if not isinstance(title_id, str):
        return None
    clean = title_id.strip()
    m = TMDB_MOVIE_ID_PATTERN.fullmatch(clean)
    if m:
        return ("movie", int(m.group(1)))
    tv = TMDB_SERIES_ID_PATTERN.fullmatch(clean)
    if tv:
        return ("tv", int(tv.group(1)))
    return None


def parse_tmdb_episode_id(title_id: str | None) -> tuple[int, int, int] | None:
    if not isinstance(title_id, str):
        return None
    m = TMDB_EPISODE_ID_PATTERN.fullmatch(title_id.strip())
    if not m:
        return None
    return (int(m.group(1)), int(m.group(2)), int(m.group(3)))


def local_title_id(seed: str) -> str:
    digest = hashlib.sha1(str(seed).encode("utf-8")).hexdigest()[:12]
    return f"local-{digest}"


def local_episode_id(root_id: str, season_number: int, episode_number: int) -> str:
    base = root_id.strip()
    if not LOCAL_ROOT_ID_PATTERN.fullmatch(base):
        raise ValueError("本地作品编号无效。")
    return f"{base}-s{int(season_number)}e{int(episode_number)}"


def parse_local_episode_id(title_id: str | None) -> tuple[str, int, int] | None:
    if not isinstance(title_id, str):
        return None
    m = LOCAL_EPISODE_ID_PATTERN.fullmatch(title_id.strip())
    if not m:
        return None
    return (m.group(1), int(m.group(2)), int(m.group(3)))
