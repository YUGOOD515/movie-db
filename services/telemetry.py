"""隐私优先的匿名遥测与主动诊断日志上报。

安全红线：
1. 自动遥测仅允许白名单结构化计数（版本号、系统架构、服务名、错误码、耗时），
   绝不采集文件名、片名、路径、网盘账号、Cookie、Token 或直链；设置页可一键关闭。
2. 主动诊断日志由用户显式点击触发，先展示完整脱敏预览，经确认后再上传并返回 6 位诊断码。
"""

from __future__ import annotations

import logging
import os
import re
import threading
import time
from pathlib import Path

import requests

from connectors import cloud_http
from services import cloud_account, paths

logger = logging.getLogger(__name__)

ALLOWED_EVENTS = frozenset({
    "app_start",
    "scan_done",
    "recognize_done",
    "import_done",
    "play_start",
    "play_error",
    "tmdb_req",
    "llm_req",
    "drive_error",
    "artwork_pick",
})
SAFE_TOKEN = re.compile(r"^[A-Za-z0-9._-]{0,32}$")
FLUSH_THRESHOLD = 20
FLUSH_INTERVAL = 300.0
MAX_PREVIEW_LINES = 250
MAX_LOG_BYTES = 120 * 1024

_lock = threading.Lock()
_buffer: dict[tuple[str, str, str], list[int]] = {}
_last_flush = time.monotonic()

# 主动日志脱敏规则：剥离凭据、Token、直链签名、本机用户名路径
_REDACTION_PATTERNS: tuple[tuple[re.Pattern, str], ...] = (
    (re.compile(r"(?i)(authorization\s*[:=]\s*bearer\s+)[A-Za-z0-9._~+/=-]+"), r"\1<REDACTED>"),
    (re.compile(r"(?i)(cookie\s*[:=]\s*)[^\r\n]+"), r"\1<REDACTED>"),
    (re.compile(r"\b(mdb_[0-9a-fA-F]{16,}|sk-[A-Za-z0-9_-]{12,}|eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,})\b"), "<REDACTED_TOKEN>"),
    (re.compile(r"(?i)([?&](?:api_key|apikey|token|access_token|refresh_token|sign|signature|auth|key)=)[^&\s\"']+"), r"\1<REDACTED>"),
    (re.compile(r"(?i)((?:TMDB_TOKEN|LLM_API_KEY|MDBLIST_APIKEY|MOVIEDB_SYNC_TOKEN|FLASK_SECRET_KEY|__puus|refresh_token|access_token|password)\s*[=:]\s*)[^\s,;\"']+"), r"\1<REDACTED>"),
    (re.compile(r"/stream/[A-Za-z0-9._~-]+/"), "/stream/<REDACTED>/"),
    (re.compile(r"(?i)[A-Z]:\\Users\\[^\\/\s]+\\"), r"C:\\Users\\<USER>\\"),
    (re.compile(r"/Users/[^/\s]+/"), "/Users/<USER>/"),
    (re.compile(r"/home/[^/\s]+/"), "/home/<USER>/"),
)


def enabled() -> bool:
    raw = os.environ.get("MOVIEDB_TELEMETRY", "1").strip().casefold()
    return raw not in ("0", "false", "no", "off")


def _clean_token(value: str | None) -> str:
    text = str(value or "").strip()[:32]
    return text if SAFE_TOKEN.fullmatch(text) else ""


def record(
    event_type: str,
    *,
    service: str = "",
    status_code: str | int = "",
    count: int = 1,
    latency_ms: int | float = 0,
) -> bool:
    """记录一条严格白名单匿名事件；关闭遥测或事件名非法时静默忽略。"""
    if not enabled() or not cloud_account.cloud_enabled() or event_type not in ALLOWED_EVENTS:
        return False
    svc = _clean_token(service)
    code = _clean_token(str(status_code))
    cnt = max(1, min(10000, int(count)))
    lat = max(0, min(3600000, int(latency_ms)))
    should_flush = False
    with _lock:
        key = (event_type, svc, code)
        entry = _buffer.get(key)
        if entry is None:
            _buffer[key] = [cnt, lat]
        else:
            entry[0] += cnt
            entry[1] += lat
        total = sum(v[0] for v in _buffer.values())
        if len(_buffer) >= FLUSH_THRESHOLD or total >= 100 or (time.monotonic() - _last_flush >= FLUSH_INTERVAL and _buffer):
            should_flush = True
    if should_flush:
        flush_async()
    return True


def pending_payload() -> dict | None:
    """取出当前待上报批次（仅含白名单聚合字段，绝无敏感信息）。"""
    global _last_flush
    with _lock:
        if not _buffer:
            return None
        items = dict(_buffer)
        _buffer.clear()
        _last_flush = time.monotonic()
    meta = cloud_account.environment_summary()
    events = [
        {
            "event_type": event_type,
            "service": service,
            "status_code": status_code,
            "count": values[0],
            "latency_ms": values[1],
        }
        for (event_type, service, status_code), values in items.items()
    ]
    return {
        "app_version": meta["app_version"],
        "os": meta["os"],
        "arch": meta["arch"],
        "events": events[:50],
    }


def flush(*, timeout: float = 4.0) -> bool:
    """同步发送当前缓冲的匿名事件；任何网络错误静默丢弃，绝不影响主流程。"""
    if not enabled() or not cloud_account.cloud_enabled():
        with _lock:
            _buffer.clear()
        return False
    payload = pending_payload()
    if not payload:
        return False
    try:
        resp = cloud_http.post(
            f"{cloud_account.gateway_url()}/v1/telemetry/batch",
            json=payload,
            headers=cloud_account.device_headers(),
            timeout=(min(3.0, timeout), timeout),
        )
        return resp.status_code == 200
    except requests.RequestException:
        return False


def flush_async() -> None:
    threading.Thread(target=flush, name="moviedb-telemetry", daemon=True).start()


def reset() -> None:
    global _last_flush
    with _lock:
        _buffer.clear()
        _last_flush = time.monotonic()


def sanitize_log(text: str) -> tuple[str, int]:
    """对日志文本做全面脱敏，返回 (脱敏文本, 替换次数)。"""
    redacted = 0
    current = text or ""
    for pattern, replacement in _REDACTION_PATTERNS:
        current, count = pattern.subn(replacement, current)
        redacted += count
    return current, redacted


def preview_diagnostics(log_path: Path | None = None, *, max_lines: int = MAX_PREVIEW_LINES) -> dict:
    """生成可供用户审查的脱敏诊断包预览（未上传）。"""
    source = Path(log_path) if log_path is not None else paths.LOG_PATH
    raw = ""
    if source.is_file():
        try:
            content = source.read_text(encoding="utf-8", errors="replace")
            lines = content.splitlines()[-max_lines:]
            raw = "\n".join(lines)[-MAX_LOG_BYTES:]
        except OSError:
            raw = ""
    clean, redactions = sanitize_log(raw)
    meta = cloud_account.environment_summary()
    return {
        "app_version": meta["app_version"],
        "os": meta["os"],
        "arch": meta["arch"],
        "log_text": clean,
        "log_bytes": len(clean.encode("utf-8")),
        "redactions": redactions,
    }


def upload_diagnostics(
    *,
    note: str = "",
    samples: list[str] | None = None,
    include_log: bool = True,
    log_path: Path | None = None,
) -> dict:
    """在用户确认后上传脱敏诊断包，返回 6 位诊断码（如 MB-XXXXXX）。"""
    preview = preview_diagnostics(log_path) if include_log else {
        **cloud_account.environment_summary(),
        "log_text": "",
    }
    clean_samples = [
        sanitize_log(str(item).strip())[0][:300]
        for item in (samples or [])
        if str(item).strip()
    ][:30]
    clean_note = sanitize_log(str(note or "").strip())[0][:1000]
    if not preview["log_text"] and not clean_note and not clean_samples:
        raise cloud_account.CloudError("请填写问题描述、勾选样本或附带日志后再提交。", code="empty_diagnostic", status=400)
    try:
        response = cloud_http.post(
            f"{cloud_account.gateway_url()}/v1/diagnostics/upload",
            json={
                "app_version": preview["app_version"],
                "os": preview["os"],
                "arch": preview["arch"],
                "note": clean_note,
                "samples": clean_samples,
                "log_text": preview["log_text"],
            },
            headers=cloud_account.device_headers(),
            timeout=(6, 15),
        )
    except requests.RequestException as error:
        raise cloud_account.CloudError("无法连接云端诊断服务，请检查网络后重试。", code="network_error", status=502) from error
    if response.status_code not in (200, 201):
        try:
            payload = response.json()
            msg = payload.get("message") or f"上传失败（HTTP {response.status_code}）。"
        except ValueError:
            msg = f"上传失败（HTTP {response.status_code}）。"
        raise cloud_account.CloudError(msg, code=f"http_{response.status_code}", status=response.status_code)
    data = response.json()
    return {
        "ok": True,
        "code": data.get("code") or "",
        "expires_at": data.get("expires_at"),
    }
