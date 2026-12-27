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
    host_retry_after = 0.0

    @app.get("/android/portrait/<title_id>")
    def android_portrait(title_id):
        nonlocal host_retry_after
        row = get_title(get_db(), title_id)
        if not row or not isinstance(row["tmdb_id"], int) or row["tmdb_id"] <= 0:
            abort(404)
        kind = {"movie": "movie", "series": "tv"}.get(row["title_type"])
        if not kind:
            abort(404)
        key = f"{kind}-{row['tmdb_id']}"
        path = directory / f"{key}.jpg"
        if not path.is_file():
            now = monotonic()
            if host_retry_after > now or retry_after.get(key, 0) > now:
                return "", 204
            with slots:
                now = monotonic()
                if host_retry_after > now or retry_after.get(key, 0) > now:
                    return "", 204
                try:
                    if not path.is_file() and not tmdb.download_textless_poster(kind, row["tmdb_id"], path):
                        retry_after[key] = monotonic() + 86400
                        return "", 204
                except (OSError, RequestException) as exc:
                    print(f"MovieDB portrait {key} skipped: {type(exc).__name__}", flush=True)
                    host_retry_after = monotonic() + 300
                    return "", 204
                except (ValueError, RuntimeError) as exc:
                    print(f"MovieDB portrait {key} skipped: {type(exc).__name__}", flush=True)
                    retry_after[key] = monotonic() + 600
                    return "", 204
        return send_file(path, max_age=86400)
