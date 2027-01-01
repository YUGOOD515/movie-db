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
from collections import OrderedDict
from contextlib import closing
from pathlib import Path

from models import import_store as job_store
from models.database import connect_database
from models.identifiers import is_valid_title_id
from queries.association import get_file_targets
from services import import_runtime as runtime
from services import background

logger = logging.getLogger(__name__)
_lock = threading.RLock()
_runners = {}
_owner = uuid.uuid4().hex
# 只复用最近的 TMDB 资料。队列与映射在本地库中，进程重启后按需重新取资料。
_bundles = OrderedDict()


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


def submit_ready(database, *, only=None, cancel=None, image_root=None, ready_records=None, batch_id=None,
                 directory_policy=False):
    """将本轮已核验的文件交给与手动关联相同的持久队列。"""
    from collections import Counter
    from models import local_store
    from services import paths, recognition
    from services.media_discovery import scan_status

    records = scan_status(database, for_import=True)["records"] if ready_records is None else ready_records
    modes = local_store.root_modes(database) if directory_policy else None
    counts = Counter(item["path"] for record in records for item in record["files"])
    ignored = local_store.ignored_paths(database)
    candidates = []
    for record in records:
        if only is not None and record["path"] != only:
            continue
        if modes is not None:
            # 不用字符串前缀推测授权。重叠根目录或跨目录的分组留给人工确认。
            owners = {root for item in record["files"] for root in modes if item["path"].startswith(root + "/")}
            if len(owners) != 1:
                continue
            root = next(iter(owners))
            if (not modes[root] or record.get("root", root) != root
                    or not all(item["path"].startswith(root + "/") for item in record["files"])):
                continue
        match = record.get("recognition") or {}
        title = match.get("title") or {}
        if (match.get("status") != "ready" or record.get("incomplete") or match.get("issues")
                or match.get("confidence", 0) < recognition.READY
                or not is_valid_title_id(title.get("title_id") or "")
                or title.get("media_type") not in ("movie", "tv")):
            continue
        tv = title["media_type"] == "tv"
        positions = match.get("positions") or {}
        if tv and (match.get("coverage") != 1 or match.get("missing_episode_ids") or match.get("unmatched_episodes") or not all(
                isinstance(positions.get(item["path"]), (list, tuple)) and len(positions[item["path"]]) == 2
                and all(isinstance(n, int) and n >= minimum for n, minimum in zip(positions[item["path"]], (0, 1)))
                for item in record["files"])):
            continue
        for item in record["files"]:
            path = item["path"]
            if counts[path] != 1 or any(path == root or path.startswith(root + "/") for root in ignored):
                continue
            season, episode = positions[path] if tv else (None, None)
            candidates.append((title["title_id"], item, season, episode))
    if not candidates:
        return []

    # 不把机器识别当成人工确认来学习别名。每批最多 1000 个文件，即使全部拆开也不超队列上限。
    jobs = []
    with runtime.write_lock:
        if cancel is not None and cancel.is_set():
            return []
        versions = {item["path"]: _signature(item) for _, item, _, _ in candidates}
        blocked = job_store.previously_submitted(database, versions)
        if ready_records is not None:
            with closing(connect_database(database)) as db:
                blocked.update(get_file_targets(db, versions))
        selections = [{"title_id": title_id, "items": [{"path": item["path"], "season_number": season,
                                                        "episode_number": episode}]}
                      for title_id, item, season, episode in candidates if item["path"] not in blocked]
        for offset in range(0, len(selections), 1000):
            if cancel is not None and cancel.is_set():
                break
            batch = selections[offset:offset + 1000]
            jobs.extend(submit(database, image_root or paths.IMAGE_ROOT, batch, expected=versions,
                               ready_records=ready_records, batch_id=batch_id)["jobs"])
    return jobs


def submit(database, image_root, selections, *, expected=None, ready_records=None, batch_id=None):
    from services.media_discovery import canonical_path, scan_status

    if not isinstance(selections, list) or not 1 <= len(selections) <= 1000:
        raise ValueError("请选择 1–1000 项待关联内容。")
    scan = (scan_status(database, prune=False) if ready_records is None
            else {"records": ready_records, "incremental": True})
    if batch_id:
        scan["batch"] = batch_id
    discovered = {item["path"]: item for record in scan["records"] for item in record["files"]}
    groups, seen = {}, set()
    for selection in selections:
        if not isinstance(selection, dict) or not is_valid_title_id(str(selection.get("title_id", ""))):
            raise ValueError("作品编号无效。")
        items = selection.get("items")
        if not isinstance(items, list) or not items:
            raise ValueError("请选择要关联的视频。")
        group = groups.setdefault(selection["title_id"], {"items": [], "sources": [], "versions": {}})
        if isinstance(selection.get("custom_title"), dict):
            group["custom_title"] = selection["custom_title"]
        source = selection.get("source_name")
        if isinstance(source, str) and source.strip():
            group["sources"].append(source.strip()[:300])
        for item in items:
            if not isinstance(item, dict):
                raise ValueError("视频记录无效。")
            path = canonical_path(item.get("path"))
            if path not in discovered or (expected is not None and expected.get(path) != _signature(discovered[path])):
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


def _claim(database, lane=None):
    jobs = job_store.claim_ready(database, _owner, {lane: 1})
    return jobs[0][1] if jobs else None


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
    from connectors import throttle
    from services.task_progress import Reporter
    with Reporter(database, row) as reporter:
        result = json.loads(row["result"] or "{}")
        phase = result.get("background")
        if phase == "poster":
            with throttle.priority():
                _execute_background(database, row, reporter, result)
        elif phase:
            _execute_background(database, row, reporter, result)
        else:
            with throttle.priority():
                _execute_observed(database, row, reporter)


def _handoff(database, row, reporter, result, phase, bundle):
    if bundle is not None:
        with _lock:
            _bundles[row["job_id"]] = bundle
            while len(_bundles) > 48:
                _bundles.popitem(last=False)
    job_store.handoff(database, row, result, phase, reporter.snapshot())


def _execute_background(database, row, reporter, result):
    from services.media_import import enrich_linked
    from connectors import events

    job_id, title_id = row["job_id"], row["title_id"]
    result.pop("warning", None)
    payload = json.loads(row["payload"])
    written = {entry["path"] for entry in result["rows"] if entry["written"]}
    items = [item for item in payload["items"] if item["path"] in written]
    with _lock:
        bundle = _bundles.pop(job_id, None)

    def guard():
        _guard(database, job_id, row["owner"])
        with closing(connect_database(database)) as db:
            linked = get_file_targets(db, written)
        if not items or not all(_same_target(linked.get(item["path"]), title_id, item) for item in items):
            raise ValueError("关联已变化，停止补齐资料。")
        return {target["title_id"] for target in linked.values()}

    phase = result["background"]
    try:
        targets = guard()
        bundle, retry, warning = enrich_linked(database, row["image_root"], title_id, targets, bundle, phase, guard)
    except Exception as error:
        reporter.event("issue", stage="image", **events.error_info(error))
        retry, warning, bundle = 5, True, None
    if phase == "poster":
        # 主图失败时图库阶段会再次检查本地缺图，不能因此推迟其他资料。
        _handoff(database, row, reporter, result, "extras", bundle)
        return
    if row["attempts"] >= 3:
        retry = 0
    if not retry:
        if warning or any(stage["failed"] for stage in reporter.snapshot()["stages"].values()):
            result["warning"] = "视频已关联，部分图片或评分暂未补齐。"
        if not result["valid"] or not result.get("warning"):
            result.pop("background", None)  # 逐文件重试时回到核心阶段
    reporter.finish()
    state = "queued" if retry else "complete" if result["valid"] else "failed"
    job_store.finish(database, row, state, result, result.get("error", ""), retry)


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
        background = []
        result = complete_association(library_database=database, image_root=row["image_root"],
            payload={"title_id": payload["title_id"], "items": items, **({"custom_title": payload["custom_title"]} if payload.get("custom_title") else {})},
            on_progress=lambda phase, done, total: reporter.progress(phase, done + offset, len(payload["items"])),
            probe_cache=json.loads(row["probes"]),
            on_probe=lambda path, probe: _checkpoint(database, job_id, row["owner"], path, probe),
            defer_enrichment=True, allow_existing=True, background=background,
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
        if background and not retry:
            _handoff(database, row, reporter, public_result, "poster", background[0])
            return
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
    lanes = {}
    changed = threading.Event()

    def execute(row):
        try:
            _execute(database, row)
        finally:
            # 交接主海报、补图或释放名额时立即调度，不必每个阶段都等一次轮询。
            changed.set()

    try:
        while not stop.is_set() and Path(database).is_file():
            changed.clear()
            active = {key: thread for key, thread in active.items() if thread.is_alive()}
            core_limit = runtime.setting("IMPORT_TITLE_CONCURRENCY", 4, 16)
            lanes = {key: lanes[key] for key in active}
            slots = {"core": core_limit, "poster": 4, "extras": 6}
            for lane in lanes.values():
                slots[lane] -= 1
            for lane, row in job_store.claim_ready(database, _owner, slots):
                thread = threading.Thread(target=execute, args=(row,), name=f"title-{lane}", daemon=True)
                active[row["job_id"]] = thread
                lanes[row["job_id"]] = lane
                thread.start()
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
            changed.wait(.5)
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
