"""Android schedules recovery, the same Python workers run in foreground and background."""
from models import import_store, recovery_store

schedule = None  # Set only by the Android entry point, once its loopback server is ready.


def begin(database, kind, **payload):
    if schedule and database is not None:
        recovery_store.begin(database, kind, payload)
        schedule()


def finish(database, kind):
    if schedule and database is not None:
        recovery_store.finish(database, kind)


def pending(database):
    return bool(recovery_store.tasks(database)) or import_store.pending(database)


def recover(database):
    """Resume interrupted work once per Android process, after the network returns."""
    from services import imdb_identity, import_jobs, rating_sync

    tasks = recovery_store.tasks(database)
    if import_store.pending(database):
        import_jobs.start(database, wake=True)
    # The runtime resumes scans after imports have read the saved discovery snapshot.
    if "ratings" in tasks:
        rating_sync.start_rating_refresh(database, tasks["ratings"]["title_ids"])
    if "imdb" in tasks:
        imdb_identity.start_update(database)
    return tasks
