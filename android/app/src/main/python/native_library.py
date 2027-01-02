"""In-process queries for Compose. Mutations reuse existing models and local JSON routes."""
import json
import re
from urllib.parse import urlsplit

from flask import current_app


def browse(target):
    from flask import request
    from app import app
    from models.database import get_db
    from queries.title import query_title
    from viewmodels.title import build_title_viewmodel
    from queries.collection import query_collection
    from viewmodels.collection import build_collection_viewmodel
    from queries.catalog import query_catalog, get_catalog_options
    from viewmodels.catalog import (GENRE_NAMES, catalog_shelves, parse_catalog_filters,
                                    build_catalog_viewmodel)
    from queries.recommendations import get_library_media_index
    from services import tv_recommendations
    from viewmodels.recommendations import (
        build_awards_page_viewmodel,
        build_detail_honors,
    )

    path = urlsplit(target).path
    with app.test_request_context(target):
        db = get_db()
        title = re.fullmatch(r"/title/((?:tt[0-9]+|tmdb-(?:m|tv)-[1-9][0-9]*|local-[a-z0-9]{6,24}))", path)
        collection = re.fullmatch(r"/collection/([0-9]+)", path)
        if title:
            raw = query_title(db, title[1], season_number=request.args.get("season", type=int),
                              episode_number=request.args.get("episode", type=int))
            if not raw:
                raise ValueError("找不到这部作品")
            result = build_title_viewmodel(raw, return_to=target, select_resume=request.args.get("resume") == "1")
            result["genres"] = [GENRE_NAMES.get(name, name) for name in result["genres"]]
            if result.get("media_type") == "tv":
                honors = build_detail_honors(
                    tv_recommendations.get_title_awards(
                        raw["root"]["title_id"], raw["root"].get("tmdb_id")
                    ),
                    series=True,
                )
                result["award_badge"] = honors[0] if honors else None
            else:
                result["award_badge"] = None
        elif path == "/favorites" or collection:
            raw = query_collection(db, int(collection[1])) if collection else query_collection(db)
            if raw is None:
                raise ValueError("找不到收藏夹")
            result = build_collection_viewmodel(raw)
            for item, row in zip(result["items"], raw["items"]):
                item["rating"] = row.get("average_rating")
        elif path == "/shelves" or path.startswith("/shelves/"):
            section = path.removeprefix("/shelves").strip("/")
            if section not in ("", "genre", "score", "decade"):
                raise ValueError("未知分类")
            result = catalog_shelves(query_catalog(db), section, request.args.get("value"))
        elif path == "/search":
            rows = query_catalog(db)
            items = []
            for row in rows:
                title_type = row.get("title_type") or ""
                genres = [GENRE_NAMES.get(part.strip(), part.strip())
                          for part in (row.get("genres") or "").split(",") if part.strip()]
                rating = row.get("average_rating")
                items.append({
                    "title_id": row["title_id"],
                    "title": row.get("display_title") or row.get("primary_title") or "",
                    "original_title": row.get("original_title") or row.get("primary_title") or "",
                    "type": title_type,
                    "type_label": "剧集" if title_type == "series" else "电影",
                    "year": str(row["start_year"]) if row.get("start_year") else "",
                    "rating": f"{rating:.1f}" if rating is not None else "",
                    "genres": list(dict.fromkeys(genres)),
                    "poster": row.get("poster_path") or "",
                    "detail_url": f"/title/{row['title_id']}",
                })
            result = {"items": items}
        elif path == "/catalog":
            filters = parse_catalog_filters(request.args)
            rows = query_catalog(db, filters)
            result = build_catalog_viewmodel(rows, get_catalog_options(db), filters)
            if not request.args:
                result["shelves"] = catalog_shelves(rows)["shelves"]
            result["title"] = "分类"
        elif path == "/tv/charts" or (
            path == "/discover" and request.args.get("tab", "").strip().lower() != "awards"
        ):
            from app import tv_charts_view

            result = tv_charts_view()
            result["discover_tab"] = "charts"
            # 原生网格只消费 top3 和 rail，不再跨 Python 桥重复传整套卡片。
            result["chart"].pop("items", None)
        elif path in ("/tv/awards", "/discover"):
            award_id = (request.args.get("award") or "emmy").strip().lower()
            edition = (request.args.get("edition") or "2026").strip()
            awards_archive = tv_recommendations.get_awards_archive()
            library_index = get_library_media_index(db)
            result = build_awards_page_viewmodel(
                awards_archive, library_index,
                award_id=award_id, edition_key=edition, read_only=False,
            )
            result["discover_tab"] = "awards"
        elif path == "/showcase":
            from queries.showcase import get_showcase_titles
            from viewmodels.showcase import build_showcase_viewmodel

            rows = [
                row for row in get_showcase_titles(db)
                if _has_landscape(row.get("backdrop_path"))
            ]
            result = {"items": build_showcase_viewmodel(rows)}
        else:
            raise ValueError("未知的片库页面")
        return json.dumps(result, ensure_ascii=False)


def favorite(collection, title):
    from app import app
    from models.library import toggle_library_collection_item
    return toggle_library_collection_item(app.config["DATABASE"], int(collection), title)


def management(path, title_id=None):
    from dataclasses import asdict
    from app import app
    from models.database import get_db
    from services import drives, settings, setup_wizard
    from queries.manager import query_manager, get_media_paths
    from viewmodels.manager import build_manager_viewmodel

    with app.test_request_context(path):
        if path == "/media":
            from app import missing_by_title
            result = build_manager_viewmodel(query_manager(get_db(), query=title_id, title_type="all"),
                                             missing=missing_by_title(app.config["DATABASE"]))
        elif path == "/settings":
            sources_payload = setup_wizard.current(app.config["DATABASE"])
            sources_payload["types"] = drives.types()
            if sources_payload["library"]["ready"]:
                from models import local_store
                sources_payload["roots"] = local_store.list_roots(app.config["DATABASE"])
                sources_payload["missing"] = drives.missing_mounts(get_media_paths(get_db()))
            result = {
                "sections": [asdict(section) for section in settings.SECTIONS],
                "sources": sources_payload,
            }
        elif path in {"/setup", "/media/sources"}:
            result = setup_wizard.current(app.config["DATABASE"])
            result["types"] = drives.types()
            if path == "/setup":
                from viewmodels.setup import build_drive_picker

                types = {item["kind"]: item for item in result["types"]}
                for brand in build_drive_picker(result["types"], drives.logos()):
                    if len(brand["kinds"]) == 2:
                        primary, alternate = brand["kinds"]
                        types[primary]["alternate"] = types.pop(alternate)
                        types[primary]["alternate_label"] = brand["alt"].removeprefix("改用").strip()
                result["types"] = list(types.values())
            if result["library"]["ready"]:
                from models import local_store
                result["roots"] = local_store.list_roots(app.config["DATABASE"])
                result["missing"] = drives.missing_mounts(get_media_paths(get_db()))
        else:
            raise ValueError("未知页面")
        return json.dumps(result, ensure_ascii=False, default=asdict)


def association_poster(media_type, tmdb_id, cache_dir):
    """Keep candidate previews in the Android cache, outside the synced library."""
    from pathlib import Path
    from connectors import tmdb

    if media_type not in ("movie", "tv") or not re.fullmatch(r"[1-9][0-9]{0,9}", tmdb_id):
        return ""
    path = Path(cache_dir) / "association-posters" / f"{media_type}-{tmdb_id}.jpg"
    if path.is_file() or tmdb.download_search_poster(media_type, int(tmdb_id), path):
        return str(path)
    return ""


def match_filenames(pattern, names):
    """Match literal text and a bounded set of placeholders, never user regexes."""
    from functools import lru_cache

    tokens = [part for part in re.split(r"(\*|\{(?:季|集|数字|文字|分隔|空格)\})", pattern) if part]
    if (len(tokens) > 16 or tokens.count("{集}") != 1 or tokens.count("{季}") > 1
            or any(len(part) > 64 for part in tokens)):
        return "null"

    def parse(name):
        if len(name) > 512:
            return None

        @lru_cache(None)
        def match(index, start):
            if index == len(tokens):
                return {} if start == len(name) else None
            token = tokens[index]
            if token == "*":
                ends = range(start, len(name) + 1)
            elif token in ("{季}", "{集}", "{数字}"):
                if start and name[start - 1] in "0123456789":
                    return None
                digits = re.match(r"[0-9]+", name[start:])
                if not digits:
                    return None
                ends = (start + digits.end(),)
            elif token in ("{文字}", "{分隔}", "{空格}"):
                accepts = {"{文字}": str.isalpha, "{分隔}": " ._-".__contains__, "{空格}": str.isspace}[token]
                end = start
                while end < len(name) and accepts(name[end]):
                    end += 1
                ends = range(end, start, -1)
            else:
                end = start + len(token)
                if name[start:end].casefold() != token.casefold():
                    return None
                ends = (end,)
            for end in ends:
                tail = match(index + 1, end)
                if tail is not None:
                    if token in ("{季}", "{集}"):
                        return {**tail, token: int(name[start:end])}
                    return tail
            return None

        found = match(0, 0)
        match.cache_clear()
        return [found.get("{季}"), found["{集}"]] if found else None

    return json.dumps([parse(name) for name in json.loads(names)])


def removal_preview(title):
    from app import app
    from services.title_deletion import preview_title_deletion
    from viewmodels.deletion import build_deletion_viewmodel

    plan = preview_title_deletion(app.config["DATABASE"], app.config["IMAGE_ROOT"], title, app.secret_key)
    view = build_deletion_viewmodel(plan)
    return json.dumps({
        "token": view["token"], "name": view["name"], "confirm_label": view["confirm_label"],
        "episodes": sum(len(season["episodes"]) for season in view["seasons"]),
        "files": len(plan["records"]["media_file"]), "history": len(view["history"]),
        "images": sum(image["status"] == "delete" for group in view["image_groups"] for image in group["images"]),
    }, ensure_ascii=False)


def choose_artwork(title, choices):
    from app import app
    from services import cloud_account
    if not cloud_account.can_use_remote_artwork(app.config["DATABASE"]):
        raise PermissionError(cloud_account.ARTWORK_PLUS_MESSAGE)
    from models.library import set_library_primary_artworks
    set_library_primary_artworks(app.config["DATABASE"], title, list(json.loads(choices).items()))


def login_image(login_id):
    from services.drives import active_qr
    from connectors.login_image import encoded_image
    return encoded_image(active_qr(login_id))


def _has_landscape(path):
    from services.thumbnails import image_size, normalize_image_path

    if not path or not normalize_image_path(path):
        return False
    size = image_size(path, current_app.config["IMAGE_ROOT"].parent)
    return bool(size and size[0] > size[1])


def home():
    from app import app, _library_ready, _empty_state_kind, _should_show_guide
    from models.database import get_db
    from queries.home import query_home
    from viewmodels.home import build_home_viewmodel

    # The shared viewmodels use url_for, and get_db is scoped to this context.
    with app.test_request_context("/"):
        if _library_ready():
            db = get_db()
            raw = query_home(db, portrait=True)
            raw["featured"] = [row for row in raw["featured"] if _has_landscape(row["backdrop_path"])]
            is_empty = not raw["recent_added"] and not raw["recent_watch"] and not raw["collections"]
            page = build_home_viewmodel(
                raw,
                empty_state_kind=_empty_state_kind() if is_empty else "",
                show_guide=_should_show_guide(is_empty),
            )
            # 缺图时允许原生卡片复用设备上的候选小图，不为首页额外发起下载。
            for rail in ("recent_added", "unwatched"):
                for card, row in zip(page[rail], raw[rail]):
                    if not card["poster"]:
                        card["tmdb_id"] = row.get("tmdb_id")
                        card["original_title"] = row.get("original_title")
        else:
            page = {"setup": True}
        theme = app.jinja_env.globals.get("android_theme", "system")
        if theme not in ("system", "light", "dark"):
            theme = "system"
        page["theme"] = theme
        page["light"] = theme == "light"
        return json.dumps(page, ensure_ascii=False)


def complete_guide():
    from app import app
    from models import local_store

    with app.test_request_context("/"):
        local_store.set_state(app.config["DATABASE"], "guide_state", "done")
    return home()


def play(target):
    from app import app, play_media_file, get_series_episode_rows
    from models.database import get_db
    from services.playback import series_resume_source

    with app.test_request_context("/", method="POST"):
        movie = re.fullmatch(r"/play/(\d+)", target)
        series = re.fullmatch(r"/title/([^/]+)/resume", target)
        if series:
            source = series_resume_source(get_series_episode_rows(get_db(), series[1]))
            if not source:
                return False
            file_id = source["file_id"]
        elif movie:
            file_id = int(movie[1])
        else:
            return False
        return current_app.make_response(play_media_file(file_id)).status_code == 204


def consume_poster_update():
    from services.media_import import poster_published
    if not poster_published.is_set():
        return False
    poster_published.clear()
    return True


def task_count():
    from app import app
    from services.task_status import snapshot

    with app.test_request_context("/"):
        state = snapshot(app.config["DATABASE"])
        return sum(task["state"] in {"running", "queued", "waiting", "failed", "partial"}
                   for task in state["tasks"])


def set_theme(mode):
    from app import app
    from services import paths

    if isinstance(mode, bool):
        name = "light" if mode else "dark"
    elif mode in ("system", "light", "dark"):
        name = mode
    else:
        name = "system"
    (paths.DATA_DIR.parent / "theme").write_text(name, encoding="utf-8")
    app.jinja_env.globals["android_theme"] = name
