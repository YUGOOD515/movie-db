"""SQLite storage for local association jobs, reservations and probe checkpoints."""

import hashlib
import json
import re
import time
import uuid
from contextlib import closing
from pathlib import Path

from models import local_store as store
from models.database import connect_database
from queries.association import get_file_targets

SCHEMA = """
CREATE TABLE IF NOT EXISTS import_job (
    job_id TEXT PRIMARY KEY, request_key TEXT UNIQUE NOT NULL,
    library_path TEXT NOT NULL, image_root TEXT NOT NULL, title_id TEXT NOT NULL,
    payload TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'queued',
    progress TEXT NOT NULL DEFAULT '{}', probes TEXT NOT NULL DEFAULT '{}',
    result TEXT, error TEXT NOT NULL DEFAULT '', attempts INTEGER NOT NULL DEFAULT 0,
    next_at REAL NOT NULL DEFAULT 0, lease_until REAL NOT NULL DEFAULT 0,
    owner TEXT NOT NULL DEFAULT '', created_at REAL NOT NULL, updated_at REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS import_job_ready ON import_job(library_path, state, next_at);
CREATE TABLE IF NOT EXISTS import_reservation (
    library_path TEXT NOT NULL, path TEXT NOT NULL, job_id TEXT NOT NULL,
    PRIMARY KEY(library_path, path)
);
"""


def _connect(database):
    db = store._connect(database)
    store.ensure_schema(db, database, "import", SCHEMA)
    return db


def _public(row):
    result = json.loads(row["result"]) if row["result"] else None
    payload = json.loads(row["payload"])
    return {"id": row["job_id"], "title_id": row["title_id"], "state": row["state"],
            "total": len(payload["items"]), "paths": [item["path"] for item in payload["items"]],
            "progress": json.loads(row["progress"]), "result": result, "error": row["error"],
            "next_at": row["next_at"], "attempts": row["attempts"],
            "task_id": f'import:{row["title_id"]}:{payload.get("batch") or row["created_at"]}', "name": payload.get("name")}


def status(database, ids=None):
    library = str(Path(database).resolve())
    with closing(_connect(database)) as db:
        if ids is not None:
            if not isinstance(ids, list) or len(ids) > 1000 or any(not isinstance(item, str) or not re.fullmatch(r"[a-f0-9]{32}", item) for item in ids):
                raise ValueError("任务 ID 无效。")
            rows = db.execute(f"SELECT * FROM import_job WHERE library_path = ? AND job_id IN ({','.join('?' for _ in ids)}) ORDER BY created_at, job_id", (library, *ids)).fetchall() if ids else []
        else:
            rows = db.execute("SELECT * FROM import_job WHERE library_path = ? ORDER BY CASE WHEN state IN ('queued', 'running') THEN 0 ELSE 1 END, created_at DESC LIMIT 1000", (library,)).fetchall()
    return {"jobs": [_public(row) for row in rows]}


def reserved_paths(database):
    with closing(_connect(database)) as db:
        return {row["path"] for row in db.execute(
            "SELECT path FROM import_reservation WHERE library_path = ?", (str(Path(database).resolve()),))}


def previously_submitted(database, versions):
    """不要因重新扫描而恢复已取消、失败或手动解除关联的同一版本。"""
    library = str(Path(database).resolve())
    blocked = reserved_paths(database)
    with closing(_connect(database)) as db:
        for row in db.execute("SELECT payload FROM import_job WHERE library_path = ?", (library,)):
            for path, version in json.loads(row["payload"]).get("versions", {}).items():
                if path in versions and versions[path] == version:
                    blocked.add(path)
    return blocked


def claim_ready(database, owner_prefix, slots):
    """同一轮的各阶段共用一次写事务，领取后再启动线程。"""
    now, library = time.time(), str(Path(database).resolve())
    claimed = []
    with closing(_connect(database)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        expired = db.execute("UPDATE import_job SET state = CASE WHEN attempts >= 3 THEN 'failed' ELSE 'queued' END, owner = '', lease_until = 0 WHERE library_path = ? AND state = 'running' AND lease_until < ?", (library, now))
        if expired.rowcount:
            db.execute("DELETE FROM import_reservation WHERE job_id IN (SELECT job_id FROM import_job WHERE state IN ('failed', 'cancelled', 'complete'))")
        for lane, free in slots.items():
            # 核心入库优先挑单文件电影，避免首屏被几十集长剧的探测阻塞。
            order = (
                "COALESCE(json_array_length(job.payload, '$.items'), 999999) ASC, job.created_at ASC, job.job_id ASC"
                if lane == "core"
                else "job.created_at ASC, job.job_id ASC"
            )
            for _ in range(free):
                row = db.execute(f"""
                    SELECT job.*
                      FROM import_job AS job
                     WHERE job.library_path = ? AND job.state = 'queued' AND job.next_at <= ?
                       AND (? IS NULL OR COALESCE(json_extract(job.result, '$.background'), 'core') = ?)
                       AND NOT EXISTS (
                            SELECT 1 FROM import_job AS active
                             WHERE active.library_path = job.library_path
                               AND active.title_id = job.title_id AND active.state = 'running'
                       )
                     ORDER BY {order} LIMIT 1
                """, (library, now, lane, lane)).fetchone()
                if not row:
                    break
                owner = f"{owner_prefix}:{uuid.uuid4().hex}"
                db.execute("""
                    UPDATE import_job
                       SET state = 'running', owner = ?, lease_until = ?, attempts = attempts + 1, updated_at = ?
                     WHERE job_id = ?
                """, (owner, now + 120, now, row["job_id"]))
                claimed.append((lane, {**dict(row), "owner": owner, "attempts": row["attempts"] + 1}))
    return claimed


def _progress(database, job_id, owner, phase, done, total):
    # Retain independent counters: link and probe events now interleave.
    with closing(_connect(database)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT progress FROM import_job WHERE job_id = ? AND owner = ? AND state = 'running'", (job_id, owner)).fetchone()
        if row:
            progress = json.loads(row[0])
            progress.update(phase=phase, total=total)
            progress[phase] = done
            if phase == "enrich":
                progress["core"] = done
            db.execute("UPDATE import_job SET progress = ?, updated_at = ? WHERE job_id = ?", (json.dumps(progress), time.time(), job_id))


def _checkpoint(database, job_id, owner, path, probe):
    with closing(_connect(database)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT probes FROM import_job WHERE job_id = ? AND owner = ? AND state = 'running'", (job_id, owner)).fetchone()
        if row:
            probes = json.loads(row[0])
            probes[path] = probe
            db.execute("UPDATE import_job SET probes = ? WHERE job_id = ?", (json.dumps(probes), job_id))


def _still_associated(database, payload):
    with closing(connect_database(database)) as db:
        linked = get_file_targets(db, (item["path"] for item in payload["items"]))
    for item in payload["items"]:
        target = linked.get(item["path"])
        if not target or not (target["title_id"] == payload["title_id"] or (
            target["series_id"] == payload["title_id"]
            and str(target["season_number"]) == str(item["season_number"])
            and str(target["episode_number"]) == str(item["episode_number"])
        )):
            return False
    return True


def enqueue(database, image_root, groups, scan):
    library = str(Path(database).resolve())
    image_root = str(Path(image_root).resolve())
    ids, now = [], time.time()
    names = {(title or {}).get("title_id"): (title or {}).get("name") for record in scan["records"]
             for title in [(record.get("recognition") or {}).get("title")]}
    with closing(_connect(database)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        if scan.get("incremental"):
            # 与任务原子提交。完整快照收尾时一次写入，避免每来一部重写整库。
            db.executemany("INSERT OR REPLACE INTO scan_delta (record_path, payload) VALUES (?, ?)",
                           [(record["path"], json.dumps({k: v for k, v in record.items() if k != "recognition"},
                                                        ensure_ascii=False)) for record in scan["records"]])
        else:
            snapshot = {key: scan[key] for key in ("roots", "root", "records", "ignored", "warnings")}
            db.execute("INSERT OR REPLACE INTO scan_snapshot (id, payload, finished_at) VALUES (1, ?, ?)", (json.dumps(snapshot, ensure_ascii=False), now))
            db.execute("DELETE FROM scan_delta")
        for title_id, group in groups.items():
            # Multiple versions of an episode belong to different atomic chunks.
            chunks = []
            for item in sorted(group["items"], key=lambda item: item["path"]):
                position = (item["season_number"], item["episode_number"])
                chunk = next((part for part in chunks if len(part) < 100 and (item["episode_number"] in (None, "") or all((row["season_number"], row["episode_number"]) != position for row in part))), None)
                if chunk is None:
                    chunk = []
                    chunks.append(chunk)
                    if len(ids) + len(chunks) > 1000:
                        raise ValueError("单次最多提交 1000 个独立批次，请分次关联。")
                chunk.append(item)
            for chunk in chunks:
                payload = {"title_id": title_id, "items": sorted(chunk, key=lambda item: item["path"]),
                           "sources": sorted(set(group["sources"])),
                           "versions": {item["path"]: group["versions"][item["path"]] for item in chunk}}
                if isinstance(group.get("custom_title"), dict):
                    payload["custom_title"] = group["custom_title"]
                key = hashlib.sha256(json.dumps([library, image_root, payload], sort_keys=True, ensure_ascii=False).encode()).hexdigest()
                # Presentation metadata is excluded from the idempotency key.
                custom_name = (group.get("custom_title") or {}).get("display_title") or (group.get("custom_title") or {}).get("name")
                payload["name"] = custom_name or names.get(title_id)
                payload["batch"] = scan.get("batch") or str(now)
                existing = db.execute("SELECT * FROM import_job WHERE request_key = ?", (key,)).fetchone()
                if existing:
                    ids.append(existing["job_id"])
                    stale = existing["state"] == "complete" and not _still_associated(database, payload)
                    if existing["state"] in ("failed", "cancelled") or stale:
                        db.execute("""UPDATE import_job
                            SET state = 'queued', attempts = 0, error = '', next_at = 0,
                                result = NULL, progress = '{}', payload = ?, updated_at = ?
                            WHERE job_id = ?""", (json.dumps(payload, ensure_ascii=False), now, existing["job_id"]))
                    else:
                        continue
                    job_id = existing["job_id"]
                else:
                    job_id = uuid.uuid4().hex
                    db.execute("INSERT INTO import_job (job_id, request_key, library_path, image_root, title_id, payload, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                               (job_id, key, library, image_root, title_id, json.dumps(payload, ensure_ascii=False), now, now))
                    ids.append(job_id)
                for item in chunk:
                    reserved = db.execute("SELECT job_id FROM import_reservation WHERE library_path = ? AND path = ?", (library, item["path"])).fetchone()
                    if reserved and reserved["job_id"] != job_id:
                        raise ValueError("部分文件已在关联队列中，请等待当前任务完成。")
                    db.execute("INSERT OR REPLACE INTO import_reservation VALUES (?, ?, ?)", (library, item["path"], job_id))
    return ids


def cancel_title(database, title_id):
    """Called under the publication lock before deleting a work."""
    with closing(_connect(database)) as db, db:
        db.execute("""UPDATE import_job
            SET state = 'cancelled', owner = '', result = NULL, progress = '{}',
                error = '作品已删除，关联任务已取消。', updated_at = ?
            WHERE library_path = ? AND title_id = ?""", (time.time(), str(Path(database).resolve()), title_id))
        db.execute("DELETE FROM import_reservation WHERE job_id IN (SELECT job_id FROM import_job WHERE state = 'cancelled')")


def cancel(database, ids):
    if not isinstance(ids, list) or not ids or len(ids) > 1000 or any(not isinstance(item, str) or not re.fullmatch(r"[a-f0-9]{32}", item) for item in ids):
        raise ValueError("任务 ID 无效。")
    with closing(_connect(database)) as db, db:
        db.execute(f"UPDATE import_job SET state = 'cancelled', owner = '', error = '关联任务已停止。' WHERE library_path = ? AND job_id IN ({','.join('?' for _ in ids)}) AND state IN ('queued', 'running')", (str(Path(database).resolve()), *ids))
        db.execute("DELETE FROM import_reservation WHERE job_id IN (SELECT job_id FROM import_job WHERE state = 'cancelled')")
    return status(database, ids)


def retry(database, ids, indexes=None):
    if not isinstance(ids, list) or not ids or len(ids) > 1000 or any(not isinstance(item, str) or not re.fullmatch(r"[a-f0-9]{32}", item) for item in ids):
        raise ValueError("任务 ID 无效。")
    library = str(Path(database).resolve())
    if indexes is not None and (len(ids) != 1 or not isinstance(indexes, list) or not indexes
                                or any(type(index) is not int or index < 1 for index in indexes)):
        raise ValueError("请选择一个任务内需要重试的失败文件。")
    with closing(_connect(database)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        rows = db.execute(f"SELECT * FROM import_job WHERE library_path = ? AND job_id IN ({','.join('?' for _ in ids)})", (library, *ids)).fetchall()
        for row in rows:
            warning = json.loads(row["result"] or "{}").get("warning")
            if row["state"] not in ("failed", "cancelled") and not (row["state"] == "complete" and warning):
                continue
            payload = json.loads(row["payload"])
            if indexes is not None:
                failed = {item["index"] for item in json.loads(row["result"] or "{}").get("rows", []) if item.get("error") and not item.get("written")}
                if not set(indexes) <= failed:
                    raise ValueError("只能单独重试本任务中失败的文件。")
                payload["retry_indexes"] = indexes
            else:
                payload.pop("retry_indexes", None)
            for index, item in enumerate(payload["items"], 1):
                if indexes is not None and index not in indexes:
                    continue
                reserved = db.execute("SELECT job_id FROM import_reservation WHERE library_path = ? AND path = ?", (library, item["path"])).fetchone()
                if reserved and reserved[0] != row["job_id"]:
                    raise ValueError("文件已有其他关联任务，请等待完成。")
                db.execute("INSERT OR REPLACE INTO import_reservation VALUES (?, ?, ?)", (library, item["path"], row["job_id"]))
            db.execute("UPDATE import_job SET state = 'queued', attempts = 0, error = '', payload = ?, next_at = 0, updated_at = ? WHERE job_id = ?", (json.dumps(payload, ensure_ascii=False), time.time(), row["job_id"]))
    return status(database, ids)


def owns(database, job_id, owner):
    with closing(_connect(database)) as db:
        return db.execute("SELECT 1 FROM import_job WHERE job_id = ? AND owner = ? AND state = 'running'", (job_id, owner)).fetchone() is not None


def handoff(database, row, result, phase, progress):
    """保留任务 ID、文件预留及探测检查点，下一阶段有独立的重试预算。"""
    with closing(_connect(database)) as db, db:
        db.execute("""
            UPDATE import_job
               SET state = 'queued', owner = '', lease_until = 0, next_at = 0,
                   attempts = 0, result = ?, progress = ?, updated_at = ?
             WHERE job_id = ? AND owner = ? AND state = 'running'
        """, (json.dumps({**result, "background": phase}, ensure_ascii=False),
              json.dumps({**progress, "active": [], "waits": {}}, ensure_ascii=False),
              time.time(), row["job_id"], row["owner"]))


def finish(database, row, state, result, error, retry):
    with closing(_connect(database)) as db, db:
        changed = db.execute("UPDATE import_job SET state = ?, result = ?, error = ?, next_at = ?, owner = '', lease_until = 0, updated_at = ? WHERE job_id = ? AND owner = ? AND state = 'running'",
            (state, json.dumps(result, ensure_ascii=False) if result else None, error, time.time() + retry if retry else 0, time.time(), row["job_id"], row["owner"]))
        if changed.rowcount and state != "queued":
            db.execute("DELETE FROM import_reservation WHERE job_id = ?", (row["job_id"],))
    if state == "complete":
        settle_superseded(database, row["title_id"])


def settle_superseded(database, title_id):
    """同一作品之前失败的任务：文件已全部按原映射关联好（被后来的任务完成），就标成完成，不再留在任务中心。"""
    library = str(Path(database).resolve())
    with closing(_connect(database)) as db:
        rows = db.execute("SELECT job_id, payload FROM import_job WHERE library_path = ? AND title_id = ? AND state = 'failed'",
                          (library, title_id)).fetchall()
    settled = [row["job_id"] for row in rows if _still_associated(database, json.loads(row["payload"]))]
    if settled:
        with closing(_connect(database)) as db, db:
            db.executemany("UPDATE import_job SET state = 'complete', error = '', updated_at = ? WHERE job_id = ? AND state = 'failed'",
                           [(time.time(), job_id) for job_id in settled])
            db.executemany("DELETE FROM import_reservation WHERE job_id = ?", [(job_id,) for job_id in settled])
    return settled


def heartbeat_and_next(database, owner, active):
    with closing(_connect(database)) as db, db:
        if active:
            now = time.time()
            db.execute("""UPDATE import_job SET lease_until = ?
                           WHERE library_path = ? AND owner LIKE ? AND state = 'running' AND lease_until <= ?""",
                       (now + 120, str(Path(database).resolve()), owner + ":%", now + 90))
        return db.execute("SELECT MIN(CASE WHEN state = 'running' THEN lease_until ELSE next_at END) FROM import_job WHERE library_path = ? AND state IN ('queued', 'running')", (str(Path(database).resolve()),)).fetchone()[0]


def requeue_interrupted(database):
    """Android 私有库只由一个进程使用。进程重建时归还被中断的那次尝试，保留探测检查点。"""
    with closing(_connect(database)) as db, db:
        return db.execute("""
            UPDATE import_job
               SET state = 'queued', owner = '', lease_until = 0, next_at = 0,
                   attempts = MAX(attempts - 1, 0)
             WHERE library_path = ? AND state = 'running'
        """, (str(Path(database).resolve()),)).rowcount


def pending(database, *, core_only=False):
    if not store.store_path(database).is_file():
        return False
    with closing(_connect(database)) as db:
        return db.execute("""
            SELECT 1 FROM import_job
             WHERE library_path = ? AND state IN ('queued', 'running')
               AND (? = 0 OR json_extract(result, '$.background') IS NULL)
             LIMIT 1
        """, (str(Path(database).resolve()), core_only)).fetchone() is not None
