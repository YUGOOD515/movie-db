"""Optional Android artwork. Keep poster variants out of the synced library."""
from pathlib import Path
from threading import BoundedSemaphore
from time import monotonic

from flask import abort, send_file
from requests import RequestException

from connectors import tmdb
from models.database import get_db
from queries.title import get_title


def register_posters(app, directory: Path):
    slots = BoundedSemaphore(2)
    retry_after = {}

    @app.get("/android/portrait/<title_id>")
    def android_portrait(title_id):
        row = get_title(get_db(), title_id)
        if not row or not isinstance(row["tmdb_id"], int) or row["tmdb_id"] <= 0:
            abort(404)
        kind = {"movie": "movie", "series": "tv"}.get(row["title_type"])
        if not kind:
            abort(404)
        key = f"{kind}-{row['tmdb_id']}"
        path = directory / f"{key}.jpg"
        if not path.is_file():
            with slots:
                if retry_after.get(key, 0) > monotonic():
                    return "", 204
                try:
                    if not path.is_file() and not tmdb.download_textless_poster(kind, row["tmdb_id"], path):
                        retry_after[key] = monotonic() + 86400
                        return "", 204
                except (OSError, RequestException, ValueError, RuntimeError):
                    retry_after[key] = monotonic() + 600
                    return "", 204
        return send_file(path, max_age=86400)
