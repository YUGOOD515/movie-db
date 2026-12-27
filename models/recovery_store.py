"""Android-only restart markers in local.db, never part of a library snapshot."""
import json
from contextlib import closing

from models import local_store

SCHEMA = """
CREATE TABLE IF NOT EXISTS background_task (
    kind TEXT PRIMARY KEY,
    payload TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS rating_checkpoint (
    provider TEXT NOT NULL,
    title_id TEXT NOT NULL,
    PRIMARY KEY (provider, title_id)
);
"""


def _connect(database):
    db = local_store._connect(database)
    local_store.ensure_schema(db, database, "recovery", SCHEMA)
    return db


def begin(database, kind, payload):
    with closing(_connect(database)) as db, db:
        db.execute("INSERT OR REPLACE INTO background_task (kind, payload) VALUES (?, ?)",
                   (kind, json.dumps(payload)))


def finish(database, kind):
    with closing(_connect(database)) as db, db:
        db.execute("DELETE FROM background_task WHERE kind = ?", (kind,))
        if kind == "ratings":
            db.execute("DELETE FROM rating_checkpoint")


def tasks(database):
    with closing(_connect(database)) as db:
        return {row[0]: json.loads(row[1]) for row in db.execute("SELECT kind, payload FROM background_task")}


def completed(database, provider):
    with closing(_connect(database)) as db:
        return {row[0] for row in db.execute("SELECT title_id FROM rating_checkpoint WHERE provider = ?", (provider,))}


def checkpoint(database, provider, title_id):
    with closing(_connect(database)) as db, db:
        db.execute("INSERT OR IGNORE INTO rating_checkpoint (provider, title_id) VALUES (?, ?)",
                   (provider, title_id))
