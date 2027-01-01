"""Validate discovery selections, then reuse the transactional media importer."""

import re
from contextlib import closing
from pathlib import PurePosixPath

from connectors import events
from connectors import tmdb
from connectors.drives.base import same_instant
from models.database import connect_database
from models.identifiers import is_local_id, is_valid_title_id
from queries.association import get_associated_paths
from services import media_source
from services.media_discovery import canonical_path, scan_status
from services.media_import import MAX_BATCH_ITEMS, import_media_batch, load_title_catalog
from viewmodels.title_search import build_selection_viewmodel


def title_metadata(library_database, title_id, *, custom_title=None):
    if not is_valid_title_id(title_id):
        raise ValueError("作品编号无效。")
    if not is_local_id(title_id) and tmdb.identify_title(title_id)["title_type"] == "episode":
        raise ValueError("请填写电影或剧集的编号，不要填写单集编号。")
    with closing(connect_database(library_database)) as db:
        catalog = load_title_catalog(db, title_id, custom_title=custom_title)
    title, episodes = catalog["root"], catalog["episodes"]
    return {**build_selection_viewmodel(title), "catalog_positions": catalog["metadata"].get("episode_catalog", []), "episodes": [
        {"title_id": episode["title_id"], "name": episode["display_title"],
         "season_number": episode["season_number"], "episode_number": episode["episode_number"]}
        for episode in episodes
    ]}


def _position(value, minimum):
    if isinstance(value, bool) or not re.fullmatch(r"[0-9]{1,5}", str(value)):
        return None
    number = int(value)
    return number if number >= minimum else None


def check_association(library_database, payload, *, allow_existing=False):
    if not isinstance(payload, dict):
        raise ValueError("关联数据必须是 JSON 对象。")
    items = payload.get("items")
    if not isinstance(items, list) or not 1 <= len(items) <= MAX_BATCH_ITEMS:
        raise ValueError(f"请选择 1–{MAX_BATCH_ITEMS} 个视频。")
    custom_title = payload.get("custom_title") if isinstance(payload.get("custom_title"), dict) else None
    title = title_metadata(library_database, payload.get("title_id"), custom_title=custom_title)
    discovered = {item["path"] for record in scan_status(library_database, prune=False)["records"] for item in record["files"]}
    with closing(connect_database(library_database)) as db:
        associated = get_associated_paths(db)
    positions = {}
    for episode in title["episodes"]:
        key = (episode["season_number"], episode["episode_number"])
        positions.setdefault(key, []).append(episode)
    rows, seen_paths, seen_positions = [], set(), set()
    for index, item in enumerate(items, 1):
        if not isinstance(item, dict):
            raise ValueError(f"第 {index} 条记录无效。")
        path = canonical_path(item.get("path"))
        error, target = "", None
        season = _position(item.get("season_number"), 0)
        episode = _position(item.get("episode_number"), 1)
        position = (season, episode)
        if (path not in discovered and not (allow_existing and path in associated)) or PurePosixPath(path).suffix.lower() not in media_source.VIDEO_EXTENSIONS:
            error = "文件不在本次发现结果中，请刷新待关联列表。"
        elif path in associated and not allow_existing:
            error = "该文件已完成关联，请刷新待关联列表。"
        elif path in seen_paths:
            error = "同一文件重复选择。"
        elif title["media_type"] == "tv":
            matches = positions.get(position, [])
            if season is None or episode is None:
                error = "请填写有效季号和集号。"
            elif not matches:
                error = f"TMDB 中没有 S{season:02d} E{episode:02d}（或该集没有 IMDb ID），请选择可用季集。"
            elif len(matches) > 1:
                error = "该季集位置存在多条记录，暂无法唯一关联。"
            elif position in seen_positions:
                error = "多个文件对应同一季集，请检查或取消选择。"
            else:
                target = matches[0]
        else:
            target = title
        seen_paths.add(path)
        seen_positions.add(position)
        rows.append({"index": index, "path": path, "season_number": season,
                     "episode_number": episode, "target": target, "error": error})
    return {"title": title, "rows": rows, "valid": all(not row["error"] for row in rows)}


def _learn_alias(library_database, source_name, title):
    """记住“乱码目录名 → 作品”的人工确认结果，下次同名目录直接识别。"""
    from models import local_store as store
    from services.recognition import alias_key

    key = alias_key(source_name)
    if key:
        try:
            store.save_alias(library_database, key, {name: title.get(name) for name in
                                                     ("title_id", "name", "year", "media_type")})
        except Exception:
            pass


def complete_association(*, library_database, image_root, payload, on_progress=None,
                         probe_cache=None, on_probe=None, defer_enrichment=False,
                         commit_guard=None, allow_existing=False, expected_files=None, background=None):
    """校验作品后逐文件关联；单个文件失败不阻止其他文件写入。"""
    report = on_progress or (lambda *_: None)
    with events.activity("metadata", "check", "核对资料"):
        checked = check_association(library_database, payload, allow_existing=allow_existing)
        events.emit("title", name=checked["title"].get("name") or payload["title_id"])
    if not checked["valid"]:
        return checked
    is_series = checked["title"]["media_type"] == "tv"
    rows = checked["rows"]
    total = len(rows)
    report("link", 0, total)
    items = [{"title_id": checked["title"]["title_id"],
              "path": row["path"],
              "season_number": str(row["season_number"]) if is_series else "",
              "episode_number": str(row["episode_number"]) if is_series else ""}
             for row in rows]

    def resolve(path):
        link = media_source.get_file(path)
        expected = (expected_files or {}).get(path)
        if expected is not None:
            if expected[0] is not None and link.get("size") is not None and expected[0] != link["size"]:
                raise ValueError("源文件大小已变化，请重新扫描后确认。")
            if not same_instant(expected[1], link.get("modified")):
                raise ValueError("源文件已修改，请重新扫描后确认。")
        return link

    custom_title = payload.get("custom_title") if isinstance(payload.get("custom_title"), dict) else None
    custom_titles = {checked["title"]["title_id"]: custom_title} if custom_title else None
    result = import_media_batch(library_database=library_database, image_root=image_root, items=items,
                                on_progress=on_progress, link_resolver=resolve,
                                probe_cache=probe_cache, on_probe=on_probe,
                                defer_enrichment=defer_enrichment, commit_guard=commit_guard, allow_partial=True,
                                background=background, custom_titles=custom_titles)
    for success in result["successes"]:
        checked["rows"][success["index"] - 1]["written"] = True
    for failure in result["failures"]:
        index = failure["index"] - 1
        if 0 <= index < len(checked["rows"]):
            checked["rows"][index]["error"] = failure["message"] if failure.get("stage") else "关联失败，请检查网盘连接与季集信息后重试。"
    source = payload.get("source_name")
    if not result["failures"] and isinstance(source, str) and source.strip():
        _learn_alias(library_database, source, checked["title"])
    return {**checked, "valid": not result["failures"],
            "imported": len(result["successes"]),
            "retry_after": max((failure.get("retry_after", 0) for failure in result["failures"]), default=0),
            "enrichment_retry_after": max((success.get("enrichment_retry_after", 0) for success in result["successes"]), default=0),
            "enrichment_warning": any(success.get("enrichment_warning") for success in result["successes"]),
            "error": f"已关联 {len(result['successes'])} 个视频，失败 {len(result['failures'])} 个。" if result["failures"] else ""}
