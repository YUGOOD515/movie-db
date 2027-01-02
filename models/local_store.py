"""本机状态存储：扫描目录、识别结果、忽略列表、源文件健康、关联任务与接口用量。

两层存储的分工：

- ``library.db``：媒体库数据（作品、剧集、文件、进度、收藏），参与云端只读快照同步；
- ``local.db``：其余**全部**本机状态——扫描与识别缓存、忽略列表、源文件健康、
  关联任务与探测检查点、网盘配置与凭据（P2 起）、API 用量与评分缓存；不进入快照。

旧版本的两处数据（``discovery.db`` 与 ``api-usage.db``）由 ``upgrade()`` 在启动时并入本文件。
"""

from __future__ import annotations

import json
import os
import sqlite3
import time
from contextlib import closing
from pathlib import Path
from threading import RLock

_lock = RLock()
_ready = set()

SCHEMA = """
CREATE TABLE IF NOT EXISTS scan_root (
    path TEXT PRIMARY KEY,
    added_at REAL NOT NULL,
    auto_import INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS scan_delta (
    record_path TEXT PRIMARY KEY,
    payload TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS scan_snapshot (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    payload TEXT NOT NULL,
    finished_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS recognition (
    record_path TEXT PRIMARY KEY,
    signature TEXT NOT NULL,
    payload TEXT NOT NULL,
    updated_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS ignored_path (
    path TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    ignored_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS name_alias (
    alias TEXT PRIMARY KEY,
    payload TEXT NOT NULL,
    updated_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS lookup_cache (
    key TEXT PRIMARY KEY,
    payload TEXT NOT NULL,
    expires_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS media_health (
    alist_path TEXT PRIMARY KEY,
    title_id TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('ok', 'missing')),
    checked_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS request_usage (
    account TEXT NOT NULL,
    sent_at REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS request_usage_account ON request_usage(account, sent_at);
CREATE TABLE IF NOT EXISTS api_response (
    cache_key TEXT PRIMARY KEY,
    payload TEXT NOT NULL,
    expires_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS cloud_session (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    gateway_url TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_token TEXT NOT NULL,
    account_json TEXT NOT NULL,
    synced_at REAL NOT NULL,
    created_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS local_state (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at REAL NOT NULL
);
"""

KEEP_ON_CLEAR = ("drive", "cloud_session", "local_state")


def store_path(library_database) -> Path:
    configured = (os.environ.get("MOVIEDB_LOCAL_DATABASE")
                  or os.environ.get("MOVIEDB_DISCOVERY_DATABASE", "")).strip()
    return Path(configured) if configured else Path(library_database).resolve().with_name("local.db")


def reset():
    with _lock:
        _ready.clear()


def clear(library_database, keep=KEEP_ON_CLEAR) -> list[str]:
    """清空本机表但保留数据库文件；默认保留网盘配置。"""
    with _lock, closing(_connect(library_database)) as db, db:
        rows = db.execute(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'"
        ).fetchall()
        tables = sorted(row["name"] for row in rows if row["name"] not in keep)
        for name in tables:
            db.execute(f'DELETE FROM "{name.replace(chr(34), chr(34) * 2)}"')
    return tables


def tables(library_database) -> list[str]:
    with closing(_connect(library_database)) as db:
        rows = db.execute(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'"
        ).fetchall()
    return sorted(row["name"] for row in rows)


def _connect(library_database) -> sqlite3.Connection:
    path = store_path(library_database)
    path.parent.mkdir(parents=True, exist_ok=True)
    connection = sqlite3.connect(path, timeout=10)
    connection.row_factory = sqlite3.Row
    key = str(path)
    if key not in _ready:
        with _lock:
            connection.executescript(SCHEMA)
            if "auto_import" not in {row["name"] for row in connection.execute("PRAGMA table_info(scan_root)")}:
                connection.execute("ALTER TABLE scan_root ADD COLUMN auto_import INTEGER NOT NULL DEFAULT 0")
            _ready.add(key)
    return connection


def ensure_schema(connection, library_database, name: str, schema: str) -> None:
    """附属模块（关联任务、网盘配置）的表：每个数据库文件只建一次，不在每次连接时重跑。"""
    key = (str(store_path(library_database)), name)
    if key not in _ready:
        with _lock:
            connection.executescript(schema)
            _ready.add(key)


def upgrade(library_database) -> None:
    """在本机打开任何存储连接前，迁移旧的本机数据库；可重复执行。"""
    path = store_path(library_database)
    legacy = path.with_name("discovery.db")
    with _lock:
        path.parent.mkdir(parents=True, exist_ok=True)
        if legacy != path and not path.exists() and legacy.exists():
            for suffix in ("", "-wal", "-shm"):
                source = Path(f"{legacy}{suffix}")
                if source.exists():
                    source.replace(Path(f"{path}{suffix}"))
        with closing(_connect(library_database)):
            pass
        usage = path.with_name("api-usage.db")
        if usage.exists():
            with closing(_connect(library_database)) as db:
                db.execute("ATTACH DATABASE ? AS legacy_api_usage", (str(usage),))
                try:
                    with db:
                        db.execute(
                            "INSERT OR IGNORE INTO main.request_usage (account, sent_at) "
                            "SELECT account, sent_at FROM legacy_api_usage.request_usage"
                        )
                        db.execute(
                            "INSERT OR IGNORE INTO main.api_response (cache_key, payload, expires_at) "
                            "SELECT cache_key, payload, expires_at FROM legacy_api_usage.api_response"
                        )
                    db.execute("DETACH DATABASE legacy_api_usage")
                except Exception:
                    db.execute("DETACH DATABASE legacy_api_usage")
                    raise
            for suffix in ("", "-wal", "-shm", "-journal"):
                Path(f"{usage}{suffix}").unlink(missing_ok=True)


def _write(library_database, statements):
    with _lock, closing(_connect(library_database)) as db, db:
        for sql, params in statements:
            if isinstance(params, list):
                db.executemany(sql, params)
            else:
                db.execute(sql, params)


# 扫描目录 ---------------------------------------------------------------

def root_modes(library_database) -> dict[str, bool]:
    with closing(_connect(library_database)) as db:
        return {row["path"]: bool(row["auto_import"]) for row in db.execute(
            "SELECT path, auto_import FROM scan_root ORDER BY added_at, path")}


def list_roots(library_database) -> list[str]:
    return list(root_modes(library_database))


def add_root(library_database, path: str, *, auto_import=False):
    add_roots(library_database, [path], auto_import_roots=[path] if auto_import else [])


def add_roots(library_database, paths: list[str], *, auto_import_roots=()):
    enabled = set(auto_import_roots)
    _write(library_database, [("INSERT OR IGNORE INTO scan_root (path, added_at, auto_import) VALUES (?, ?, ?)",
                               [(path, time.time(), path in enabled) for path in paths])])


def merge_roots(library_database, paths, automatic):
    """在同一事务中合并子目录，已有父目录的自动导入设置保持不变。"""
    with _lock, closing(_connect(library_database)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        existing = {row["path"] for row in db.execute("SELECT path FROM scan_root")}
        for path in sorted(set(paths), key=len):
            if any(path == root or path.startswith(root + "/") for root in existing):
                continue
            children = {child for child in existing if child.startswith(path + "/")}
            db.executemany("DELETE FROM scan_root WHERE path = ?", [(child,) for child in children])
            db.execute("INSERT INTO scan_root (path, added_at, auto_import) VALUES (?, ?, ?)",
                       (path, time.time(), automatic))
            existing.difference_update(children)
            existing.add(path)


def set_root_mode(library_database, path, enabled):
    with closing(_connect(library_database)) as db, db:
        if not db.execute("UPDATE scan_root SET auto_import = ? WHERE path = ?", (enabled, path)).rowcount:
            raise ValueError("扫描目录已移除，请刷新后重试。")


def remove_root(library_database, path: str):
    _write(library_database, [("DELETE FROM scan_root WHERE path = ?", (path,))])


# 扫描快照 ---------------------------------------------------------------

def save_snapshot(library_database, payload: dict):
    _write(library_database, [(
        "INSERT INTO scan_snapshot (id, payload, finished_at) VALUES (1, ?, ?) "
        "ON CONFLICT(id) DO UPDATE SET payload = excluded.payload, finished_at = excluded.finished_at",
        (json.dumps(payload, ensure_ascii=False), time.time()),
    ), ("DELETE FROM scan_delta", ())])


def load_snapshot(library_database) -> dict | None:
    with closing(_connect(library_database)) as db:
        row = db.execute("SELECT payload, finished_at FROM scan_snapshot WHERE id = 1").fetchone()
        delta = db.execute("SELECT payload FROM scan_delta").fetchall()
    if not delta:
        return {**json.loads(row["payload"]), "finished_at": row["finished_at"]} if row else None
    # Android 中断时先恢复已入队的发现记录，随后 JobScheduler 会继续完整扫描。
    snapshot = json.loads(row["payload"]) if row else {"root": "", "roots": [], "ignored": [], "warnings": []}
    records = {record["path"]: record for record in snapshot.get("records", [])}
    for item in delta:
        record = json.loads(item["payload"])
        records[record["path"]] = record
    return {**snapshot, "records": list(records.values()), "finished_at": row["finished_at"] if row else 0}


# 识别结果 ---------------------------------------------------------------

def load_recognitions(library_database) -> dict[str, dict]:
    with closing(_connect(library_database)) as db:
        rows = db.execute("SELECT record_path, signature, payload FROM recognition").fetchall()
    return {row["record_path"]: {**json.loads(row["payload"]), "signature": row["signature"]} for row in rows}


def save_recognition(library_database, record_path: str, signature: str, payload: dict):
    _write(library_database, [(
        "INSERT INTO recognition (record_path, signature, payload, updated_at) VALUES (?, ?, ?, ?) "
        "ON CONFLICT(record_path) DO UPDATE SET signature = excluded.signature, "
        "payload = excluded.payload, updated_at = excluded.updated_at",
        (record_path, signature, json.dumps(payload, ensure_ascii=False), time.time()),
    )])


# 忽略列表 ---------------------------------------------------------------

def ignored_paths(library_database) -> dict[str, str]:
    with closing(_connect(library_database)) as db:
        return {row["path"]: row["name"] for row in db.execute("SELECT path, name FROM ignored_path ORDER BY ignored_at DESC")}


def set_ignored(library_database, path: str, name: str, ignored: bool):
    if ignored:
        _write(library_database, [("INSERT OR REPLACE INTO ignored_path (path, name, ignored_at) VALUES (?, ?, ?)",
                                   (path, name, time.time()))])
    else:
        _write(library_database, [("DELETE FROM ignored_path WHERE path = ?", (path,))])


# 名称别名（人工确认后学习）---------------------------------------------

def find_alias(library_database, alias: str) -> dict | None:
    with closing(_connect(library_database)) as db:
        row = db.execute("SELECT payload FROM name_alias WHERE alias = ?", (alias,)).fetchone()
    return json.loads(row["payload"]) if row else None


def save_alias(library_database, alias: str, title: dict):
    _write(library_database, [(
        "INSERT OR REPLACE INTO name_alias (alias, payload, updated_at) VALUES (?, ?, ?)",
        (alias, json.dumps(title, ensure_ascii=False), time.time()),
    )])


# 源文件健康状态 ---------------------------------------------------------

def save_health(library_database, rows: list[tuple[str, str, str]]):
    """rows: [(alist_path, title_id, status)]，status 为 ok 或 missing。"""
    now = time.time()
    _write(library_database, [(
        "INSERT OR REPLACE INTO media_health (alist_path, title_id, status, checked_at) VALUES (?, ?, ?, ?)",
        [(path, title_id, status, now) for path, title_id, status in rows],
    )])


def missing_media(library_database) -> list[dict]:
    with closing(_connect(library_database)) as db:
        return [dict(row) for row in db.execute(
            "SELECT alist_path, title_id, checked_at FROM media_health WHERE status = 'missing' ORDER BY alist_path")]


# TMDB 查询缓存（搜索结果、作品摘要）-------------------------------------

def cache_get(library_database, key: str):
    with closing(_connect(library_database)) as db:
        row = db.execute("SELECT payload FROM lookup_cache WHERE key = ? AND expires_at > ?", (key, time.time())).fetchone()
    return json.loads(row["payload"]) if row else None


def cache_get_stale(library_database, key: str) -> tuple[object | None, bool]:
    """读取缓存，即使已过期也返回旧值并标注 is_stale=True（供离线兜底使用）。"""
    with closing(_connect(library_database)) as db:
        row = db.execute("SELECT payload, expires_at FROM lookup_cache WHERE key = ?", (key,)).fetchone()
    if row is None:
        return None, False
    return json.loads(row["payload"]), row["expires_at"] <= time.time()


def cache_put(library_database, key: str, value, ttl: float):
    now = time.time()
    statements = [("INSERT OR REPLACE INTO lookup_cache (key, payload, expires_at) VALUES (?, ?, ?)",
                   (key, json.dumps(value, ensure_ascii=False), now + ttl))]
    if hash(key) % 200 == 0:  # 偶尔顺手清掉过期项，避免表无限增长
        statements.append(("DELETE FROM lookup_cache WHERE expires_at <= ?", (now,)))
    _write(library_database, statements)


# 云服务本机会话（仅存 local.db，不进入云端只读快照）-------------------

def consume_android_login(library_database, state: str) -> bool:
    """只消费匹配且未过期的请求，重复回跳和旧链接不能覆盖当前请求。"""
    with closing(_connect(library_database)) as db, db:
        result = db.execute(
            """DELETE FROM lookup_cache
                     WHERE key = 'cloud.android.login'
                       AND payload = ?
                       AND expires_at > ?""",
            (json.dumps(state), time.time()),
        )
        return result.rowcount == 1


def load_cloud_session(library_database) -> dict | None:
    with closing(_connect(library_database)) as db:
        row = db.execute(
            "SELECT gateway_url, device_id, device_token, account_json, synced_at, created_at "
            "FROM cloud_session WHERE id = 1"
        ).fetchone()
    if row is None:
        return None
    try:
        account = json.loads(row["account_json"])
    except (ValueError, TypeError):
        account = {}
    return {
        "gateway_url": row["gateway_url"],
        "device_id": row["device_id"],
        "device_token": row["device_token"],
        "account": account if isinstance(account, dict) else {},
        "synced_at": row["synced_at"],
        "created_at": row["created_at"],
    }


def save_cloud_session(
    library_database,
    *,
    gateway_url: str,
    device_id: str,
    device_token: str,
    account: dict,
    synced_at: float | None = None,
):
    now = time.time() if synced_at is None else float(synced_at)
    _write(library_database, [(
        "INSERT INTO cloud_session (id, gateway_url, device_id, device_token, account_json, synced_at, created_at) "
        "VALUES (1, ?, ?, ?, ?, ?, ?) "
        "ON CONFLICT(id) DO UPDATE SET "
        "gateway_url = excluded.gateway_url, device_id = excluded.device_id, "
        "device_token = excluded.device_token, account_json = excluded.account_json, "
        "synced_at = excluded.synced_at",
        (gateway_url, device_id, device_token, json.dumps(account, ensure_ascii=False), now, now),
    ), ("DELETE FROM lookup_cache WHERE key = 'cloud.android.login'", ())])


def update_cloud_account(library_database, account: dict, synced_at: float | None = None):
    now = time.time() if synced_at is None else float(synced_at)
    _write(library_database, [(
        "UPDATE cloud_session SET account_json = ?, synced_at = ? WHERE id = 1",
        (json.dumps(account, ensure_ascii=False), now),
    )])


def delete_cloud_session(library_database):
    _write(library_database, [
        ("DELETE FROM cloud_session WHERE id = 1", ()),
        ("DELETE FROM lookup_cache WHERE key = 'cloud.android.login'", ()),
    ])


def get_state(library_database, key: str, default: str = "") -> str:
    with closing(_connect(library_database)) as db:
        row = db.execute("SELECT value FROM local_state WHERE key = ?", (key,)).fetchone()
    return str(row["value"]) if row is not None else default


def set_state(library_database, key: str, value: str) -> None:
    _write(library_database, [(
        "INSERT INTO local_state (key, value, updated_at) VALUES (?, ?, ?) "
        "ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
        (key, value, time.time()),
    )])


def mark_guide_pending(library_database) -> None:
    """首次配置完成时置为 pending；若用户已看过（done）则不再重置。"""
    if get_state(library_database, "guide_state") != "done":
        set_state(library_database, "guide_state", "pending")
