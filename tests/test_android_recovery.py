from contextlib import closing
from types import SimpleNamespace
from unittest.mock import Mock

import pytest

from models import import_store, recovery_store
from services import background, imdb_identity, media_discovery, rating_sync


@pytest.fixture
def android(tmp_path, monkeypatch):
    db = tmp_path / "library.db"
    monkeypatch.setenv("MOVIEDB_LOCAL_DATABASE", str(tmp_path / "local.db"))
    monkeypatch.setattr(background, "schedule", Mock())
    return db


def test_scan_refresh_cancel_and_normal_completion(android, monkeypatch):
    monkeypatch.setattr(media_discovery, "Thread", Mock())
    monkeypatch.setattr(media_discovery, "_scans", {})
    monkeypatch.setattr(media_discovery, "_cancels", {})
    assert media_discovery.start_scan(android)
    assert not media_discovery.start_scan(android, refresh=True)
    assert recovery_store.tasks(android) == {"scan": {"refresh": True}}
    assert media_discovery.cancel_scan(android)
    assert not background.pending(android)
    assert media_discovery.start_scan(android)
    monkeypatch.setattr(media_discovery, "_run_scan", Mock())
    media_discovery._scan_then_rescan(str(android), android, False)
    assert not background.pending(android)


def test_rating_recovery_skips_finished_provider_rows(android, monkeypatch):
    ids = ["tt9000001", "tt9000002"]
    background.begin(android, "ratings", title_ids=ids)
    recovery_store.checkpoint(android, "mdblist", ids[0])
    recovery_store.checkpoint(android, "douban", ids[1])
    monkeypatch.setattr(rating_sync, "_job_state", dict(rating_sync._job_state))
    monkeypatch.setattr(rating_sync, "refresh_imdb_ratings", Mock())
    monkeypatch.setattr(rating_sync.mdblist, "create_config", lambda: SimpleNamespace(mdblist_apikey="fixture"))
    monkeypatch.setattr(rating_sync.douban, "enabled", lambda: False)
    sync = Mock(return_value={"total": 1, "completed": 1, "failed": 0, "succeeded": 1})
    monkeypatch.setattr(rating_sync, "sync_title_ratings", sync)
    rating_sync._run_rating_refresh(android, ids)
    assert sync.call_args.args[1] == [ids[1]]
    assert not recovery_store.completed(android, "mdblist")
    assert not recovery_store.completed(android, "douban")
    assert not background.pending(android)


def test_android_recovery_requeues_only_interrupted_imports(android):
    with closing(import_store._connect(android)) as db, db:
        for state in ("queued", "running", "cancelled", "failed", "complete"):
            db.execute("""
                INSERT INTO import_job (
                    library_path, state, job_id, request_key, image_root, title_id,
                    payload, attempts, owner, lease_until, probes, created_at, updated_at
                ) VALUES (?, ?, ?, ?, '', 'tt1', '{}', 2, 'previous', 1234, '{"file": 1}', 0, 0)
            """, (str(android.resolve()), state, state, state))
    assert import_store.requeue_interrupted(android) == 1
    assert import_store.requeue_interrupted(android) == 0
    with closing(import_store._connect(android)) as db:
        rows = {row["job_id"]: row for row in db.execute("SELECT * FROM import_job")}
    assert rows["running"]["state"] == "queued"
    assert rows["running"]["owner"] == ""
    assert rows["running"]["attempts"] == 1
    assert rows["running"]["probes"] == '{"file": 1}'
    for state in ("queued", "cancelled", "failed", "complete"):
        assert rows[state]["state"] == state
        assert rows[state]["attempts"] == 2


def test_restart_dispatches_imdb_and_rating_refresh(android, monkeypatch):
    background.begin(android, "imdb")
    background.begin(android, "ratings", title_ids=["tt9000001"])
    update = Mock()
    refresh = Mock()
    monkeypatch.setattr(imdb_identity, "start_update", update)
    monkeypatch.setattr(rating_sync, "start_rating_refresh", refresh)
    background.recover(android)
    update.assert_called_once_with(android)
    refresh.assert_called_once_with(android, ["tt9000001"])


def test_desktop_does_not_create_android_tasks(tmp_path, monkeypatch):
    monkeypatch.setattr(background, "schedule", None)
    background.begin(tmp_path / "library.db", "scan", refresh=True)
    assert not (tmp_path / "local.db").exists()
