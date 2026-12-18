"""Durable, idempotent association jobs, grouped and scheduled by root title.

Only paths, mappings and probe results are persisted; signed/raw URLs and tokens
are obtained just in time. Each <=100-file chunk retains its atomic transaction.
"""

from __future__ import annotations

import json
import logging
import re
import threading
import time
import uuid
from contextlib import closing
from pathlib import Path

from models import import_store as job_store
from models.database import connect_database
from queries.association import get_file_targets
from services import import_runtime as runtime
from services import background

logger = logging.getLogger(__name__)
_lock = threading.RLock()
_runners = {}
_owner = uuid.uuid4().hex


_connect = job_store._connect


def _signature(item):
    return [item.get("size"), item.get("modified"), item.get("added")]


def same_version(current, expected):
    """扫描时记下的 [大小, 修改时间, 加入时间] 与当前是否一致；时间按时刻比较，不比较写法。"""
    from connectors.drives.base import same_instant

    if not isinstance(expected, (list, tuple)) or len(expected) != 3:
        return False
    size, modified, added = current
    return (size == expected[0] or None in (size, expected[0])) and same_instant(modified, expected[1]) and same_instant(added, expected[2])


def submit(database, image_root, selections):
    from services.media_discovery import canonical_path, scan_status

    if not isinstance(selections, list) or not 1 <= len(selections) <= 1000:
        raise ValueError("请选择 1–1000 项待关联内容。")
    scan = scan_status(database, prune=False)
    discovered = {item["path"]: item for record in scan["records"] for item in record["files"]}
    groups, seen = {}, set()
    for selection in selections:
        if not isinstance(selection, dict) or not re.fullmatch(r"tt[0-9]+", str(selection.get("title_id", ""))):
            raise ValueError("作品 IMDb ID 无效。")
        items = selection.get("items")
        if not isinstance(items, list) or not items:
            raise ValueError("请选择要关联的视频。")
        group = groups.setdefault(selection["title_id"], {"items": [], "sources": [], "versions": {}})
        source = selection.get("source_name")
        if isinstance(source, str) and source.strip():
            group["sources"].append(source.strip()[:300])
        for item in items:
            if not isinstance(item, dict):
                raise ValueError("视频记录无效。")
            path = canonical_path(item.get("path"))
            if path not in discovered:
                raise ValueError("文件不在本次发现结果中，请刷新待关联列表。")
            if path in seen:
                raise ValueError("同一文件不能重复提交。")
            seen.add(path)
            if len(seen) > 10000:
                raise ValueError("单次最多提交 10000 个视频。")
            group["items"].append({"path": path, "season_number": item.get("season_number"), "episode_number": item.get("episode_number")})
            group["versions"][path] = _signature(discovered[path])

    with runtime.write_lock:
        ids = job_store.enqueue(database, image_root, groups, scan)
    start(database, wake=True)
    return status(database, ids)


status = job_store.status


def _claim(database):
    return job_store._claim(database, _owner)


_progress = job_store._progress


_checkpoint = job_store._checkpoint


def _same_target(linked, title_id, item):
    return linked and (linked["title_id"] == title_id or
        (linked["series_id"] == title_id and str(linked["season_number"]) == str(item["season_number"]) and str(linked["episode_number"]) == str(item["episode_number"])))


def _guard(database, job_id, owner, versions=None, title_id=None, items=()):
    if not job_store.owns(database, job_id, owner):
        raise ValueError("关联任务已取消或由其他执行器接管。")
    if versions:
        from services.media_discovery import scan_status
        current = {item["path"]: item for record in scan_status(database, prune=False)["records"] for item in record["files"]}
        missing = [path for path in versions if path not in current]
        existing = {}
        if missing and title_id:
            with closing(connect_database(database)) as db:
                existing = get_file_targets(db, missing)
        positions = {item["path"]: item for item in items}
        for path, version in versions.items():
            # A new scan legitimately omits committed files. Their actual source
            # signature is still checked when resolving the link, even for cached probes.
            if path in current:
                valid = same_version(_signature(current[path]), version)
            else:
                valid = path in positions and _same_target(existing.get(path), title_id, positions[path])
            if not valid:
                raise ValueError("源文件已变化，请刷新待关联列表后重新确认。")


def cancel_title(database, title_id):
    with runtime.write_lock:
        job_store.cancel_title(database, title_id)


def _failure_summary(rows, imported):
    """任务级的失败说明：数量之外带上文件的失败原因，待核对列表和后台任务里直接能看到为什么失败。"""
    reasons = list(dict.fromkeys(row["error"].rstrip("。") for row in rows if not row["written"] and row.get("error")))
    text = f"已关联 {imported} 个视频，失败 {len(rows) - imported} 个"
    if not reasons:
        return text + "。"
    return f"{text}：{reasons[0]}" + (f"等 {len(reasons)} 种原因。" if len(reasons) > 1 else "。")


def _execute(database, row):
    from services.task_progress import Reporter
    with Reporter(database, row) as reporter:
        _execute_observed(database, row, reporter)


def _execute_observed(database, row, reporter):
    from services.media_association import complete_association, _learn_alias
    from services.media_discovery import scan_status

    job_id, payload = row["job_id"], json.loads(row["payload"])
    try:
        _guard(database, job_id, row["owner"])
        current = {item["path"]: item for record in scan_status(database, prune=False)["records"] for item in record["files"]}
        # Reconcile a crash after library commit but before recording job success.
        with closing(connect_database(database)) as db:
            existing = get_file_targets(db, (item["path"] for item in payload["items"]))
        selected = payload.get("retry_indexes")
        for index, item in enumerate(payload["items"], 1):
            if selected is not None and index not in selected:
                continue
            linked = existing.get(item["path"])
            same = _same_target(linked, payload["title_id"], item)
            if linked and not same:
                raise ValueError("该文件已关联其他影视条目，请核对后重新确认。")
            if item["path"] in current:
                valid = same_version(_signature(current[item["path"]]), payload["versions"][item["path"]])
            else:
                valid = same
            if not valid:
                raise ValueError("源文件已变化，请刷新待关联列表后重新确认。")
        previous = json.loads(row["result"] or "{}")
        written = {item["path"] for item in payload["items"] if _same_target(existing.get(item["path"]), payload["title_id"], item)}
        items = [item for index, item in enumerate(payload["items"], 1)
                 if item["path"] not in written and (selected is None or index in selected)]
        # A crash after core commit, or an optional-data retry, still needs enrichment.
        if len(written) == len(payload["items"]):
            items = payload["items"]
        offset = len(written - {item["path"] for item in items})
        versions = {item["path"]: payload["versions"][item["path"]] for item in items}
        reporter.progress("write", len(written), len(payload["items"]))
        result = complete_association(library_database=database, image_root=row["image_root"],
            payload={"title_id": payload["title_id"], "items": items},
            on_progress=lambda phase, done, total: reporter.progress(phase, done + offset, len(payload["items"])),
            probe_cache=json.loads(row["probes"]),
            on_probe=lambda path, probe: _checkpoint(database, job_id, row["owner"], path, probe),
            defer_enrichment=True, allow_existing=True,
            commit_guard=lambda: _guard(database, job_id, row["owner"], versions, payload["title_id"], items),
            expected_files=payload["versions"]) if items else {"rows": []}
        newly_written = {item["path"] for item in result.get("rows", []) if item.get("written")}
        rows_by_path = {item["path"]: item for item in previous.get("rows", [])}
        rows_by_path.update({item["path"]: item for item in result.get("rows", [])})
        rows = []
        for index, item in enumerate(payload["items"], 1):
            entry = {**rows_by_path.get(item["path"], {}), "index": index, "path": item["path"]}
            entry["written"] = item["path"] in written or item["path"] in newly_written
            if entry["written"]:
                entry["error"] = ""
            rows.append(entry)
        result.update(rows=rows, imported=sum(item["written"] for item in rows))
        result["valid"] = result["imported"] == len(rows)
        result["error"] = "" if result["valid"] else _failure_summary(rows, result["imported"])
        reporter.progress("enrich", result["imported"], len(rows))
        if result["valid"]:
            result["imported"] = len(payload["items"])
            if any(value.get("failed") for key, value in reporter.snapshot().get("stages", {}).items() if key in ("image", "rating", "derive")):
                result["enrichment_warning"] = True
            for source in payload["sources"]:
                if result.get("title"):
                    _learn_alias(database, source, result["title"])
        retry = max(result.get("retry_after", 0), result.get("enrichment_retry_after", 0)) if row["attempts"] < 3 else 0
        public_result = {key: result.get(key) for key in ("valid", "imported", "error")}
        public_result["rows"] = [{key: item.get(key) for key in ("index", "path", "error", "written")} for item in result.get("rows", [])]
        state = "queued" if retry else "complete" if result["valid"] else "failed"
        error = "" if result["valid"] else result.get("error") or "部分文件需要核对。"
        if result["valid"] and result.get("enrichment_warning") and not retry:
            public_result["warning"] = "视频已关联，部分图片或评分暂未补齐。"
    except ValueError as failure:
        from connectors import events
        reporter.event("issue", **events.error_info(failure))
        state, error, public_result, retry = "failed", events.safe_text(failure), None, 0
    except Exception:
        logger.exception("Association job %s failed", job_id)
        state, error, public_result, retry = "failed", "关联服务暂时不可用，请稍后重试。", None, 0
    reporter.finish()
    job_store.finish(database, row, state, public_result, error, retry)


def _run(database, stop):
    active = {}
    try:
        while not stop.is_set() and Path(database).is_file():
            active = {key: thread for key, thread in active.items() if thread.is_alive()}
            core_limit = runtime.setting("IMPORT_TITLE_CONCURRENCY", 4, 16)
            phases = job_store.running_phases(database, _owner)
            preparing = sum(not phases.get(job_id, {}).get("core") for job_id in active)
            # Optional work has its own bounded window. A slow CDN must not
            # monopolize every title slot while the probe pool sits idle.
            while preparing < core_limit and len(active) < min(32, core_limit * 4):
                row = _claim(database)
                if not row:
                    break
                thread = threading.Thread(target=_execute, args=(database, row), name="title-import", daemon=True)
                active[row["job_id"]] = thread
                thread.start()
                preparing += 1
            next_at = job_store.heartbeat_and_next(database, _owner, active)
            if not active and next_at is None:
                with _lock:
                    # Submission also acquires this lock after its DB commit.
                    pending = job_store.pending(database)
                    if not pending:
                        _runners.pop(str(Path(database).resolve()), None)
                        return
            if not active and next_at is not None and next_at > time.time():
                with _lock:
                    key = str(Path(database).resolve())
                    def wake():
                        with _lock:
                            if stop.is_set():
                                return
                            if _runners.get(key, (None,))[0] is timer:
                                _runners.pop(key, None)
                        start(database)
                    timer = threading.Timer(max(.1, next_at - time.time()), wake)
                    timer.daemon = True
                    _runners[key] = (timer, stop)
                    timer.start()
                return
            stop.wait(.5 if active or next_at is None else max(.1, min(5, next_at - time.time())))
    except Exception:
        logger.exception("Import dispatcher stopped")
    finally:
        for thread in active.values():
            thread.join()


def start(database, *, wake=False):
    if wake and background.schedule:
        background.schedule()
    key = str(Path(database).resolve())
    with _lock:
        if key in _runners and _runners[key][0].is_alive():
            previous, stop = _runners[key]
            if not wake or not isinstance(previous, threading.Timer):
                return
            stop.set()
            previous.cancel()
        stop = threading.Event()
        thread = threading.Thread(target=_run, args=(key, stop), name="import-dispatch", daemon=True)
        _runners[key] = (thread, stop)
        thread.start()


def stop(database):
    key = str(Path(database).resolve())
    with _lock:
        runner = _runners.pop(key, None)
    if runner:
        runner[1].set()
        if isinstance(runner[0], threading.Timer):
            runner[0].cancel()
        runner[0].join()


def busy(database):
    with _lock:
        runner = _runners.get(str(Path(database).resolve()))
        if runner and runner[0].is_alive() and not isinstance(runner[0], threading.Timer):
            return True
    return job_store.pending(database)


def cancel(database, ids):
    with runtime.write_lock:
        return job_store.cancel(database, ids)
