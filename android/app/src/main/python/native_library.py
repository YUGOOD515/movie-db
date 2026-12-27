"""In-process entry points for Compose. Only the existing web routes use HTTP."""
import json
import re

from flask import current_app


def home():
    from app import app, _library_ready
    from models.database import get_db
    from queries.home import query_home
    from viewmodels.home import build_home_viewmodel

    # The shared viewmodels use url_for, and get_db is scoped to this context.
    with app.test_request_context("/"):
        page = (build_home_viewmodel(query_home(get_db(), portrait=True))
                if _library_ready() else {"setup": True})
        page["light"] = app.jinja_env.globals.get("android_theme") == "light"
        return json.dumps(page, ensure_ascii=False)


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


def set_theme(light):
    from app import app
    from services import paths

    name = "light" if light else "dark"
    (paths.DATA_DIR.parent / "theme").write_text(name, encoding="utf-8")
    app.jinja_env.globals["android_theme"] = name
