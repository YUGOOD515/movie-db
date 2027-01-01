"""抓取 TMDB 日周趋势与人气、高分、在播首页，可推送到云端共享。

用法：
    uv run python scripts/fetch_tv_charts.py
    uv run python scripts/fetch_tv_charts.py --output data/tv_charts.json
    uv run python scripts/fetch_tv_charts.py --push-url https://example.com/tv-charts --push-token <token>
    uv run python scripts/fetch_tv_charts.py --no-enrich  # 跳过逐条补全 TMDB 详情与 IMDb ID（更快）

可挂到定时任务（如每 6 小时或每日一次）统一抓取并发布，所有桌面 / 网页 / 移动端与只读快照
共用同一份标准 JSON，保证排名与内容完全一致。
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(BASE_DIR))

from connectors import tv_charts  # noqa: E402
from queries.recommendations import lookup_local_imdb_ratings  # noqa: E402
from services import paths  # noqa: E402


def _load_env(env_file: Path | None = None) -> None:
    try:
        from dotenv import load_dotenv
    except ImportError:
        return
    target = env_file or paths.ENV_PATH
    if target.is_file():
        load_dotenv(target, override=False)


def _enrich_tmdb_items(items: list[dict], *, limit_enrich: int = 12) -> list[dict]:
    """为前排 TMDB 热播条目补齐 imdb_id、季数、播出网与本地 IMDb 评分。"""
    imdb_ids: list[str] = []
    for item in items[:limit_enrich]:
        tid = item.get("tmdb_id")
        if not tid:
            continue
        detail = tv_charts.fetch_tmdb_preview_detail(int(tid))
        if not detail:
            continue
        for field in ("imdb_id", "seasons_count", "network", "overview", "backdrop_path", "poster_path"):
            if detail.get(field) and not item.get(field):
                item[field] = detail[field]
        if detail.get("imdb_id"):
            imdb_ids.append(detail["imdb_id"])
        time.sleep(0.05)

    local_ratings = lookup_local_imdb_ratings(imdb_ids)
    for item in items:
        iid = str(item.get("imdb_id") or "").lower()
        if iid and iid in local_ratings:
            item["imdb_rating"] = local_ratings[iid]
    return items


def build_bundle(*, limit: int = 100, enrich: bool = True) -> dict:
    charts: dict[str, list[dict]] = {}
    warnings: list[str] = []

    for period in ("day", "week", "popular", "rated", "airing"):
        key = f"global_{period}"
        try:
            if period in ("day", "week"):
                items = tv_charts.fetch_tmdb_trending(period=period, limit=limit)
                if len(items) < limit:
                    raise ValueError(f"趋势榜不足 {limit} 部")
                if enrich:
                    items = _enrich_tmdb_items(items)
            else:
                items = tv_charts.fetch_tmdb_discover(period)["items"]
            charts[key] = items
        except Exception as error:
            warnings.append(f"{key}: {type(error).__name__}")
            charts[key] = []

    if enrich:
        tv_charts.enrich_ranked_logos(list(charts.values()))

    return {
        "schema_version": 1,
        "generated_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "warnings": warnings,
        "charts": charts,
    }


def push_bundle(bundle: dict, url: str, token: str = "") -> int:
    import requests

    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    response = requests.put(
        url,
        data=json.dumps(bundle, ensure_ascii=False).encode("utf-8"),
        headers=headers,
        timeout=30,
    )
    response.raise_for_status()
    return response.status_code


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument(
        "--output",
        type=Path,
        default=BASE_DIR / "data" / "tv_charts.json",
        help="输出标准榜单 JSON 的路径（默认 data/tv_charts.json）",
    )
    parser.add_argument("--env-file", type=Path, default=None, help="可选 .env 路径（默认读取当前数据目录 .env）")
    parser.add_argument("--limit", type=int, default=100, choices=range(1, 101), metavar="1–100",
                        help="日榜和周榜抓取条数（默认 100）")
    parser.add_argument("--no-enrich", action="store_true", help="跳过逐条补全 TMDB 详情与 IMDb ID")
    parser.add_argument("--push-url", default="", help="可选：抓取完成后 PUT 推送到云端共享地址")
    parser.add_argument("--push-token", default="", help="可选：推送认证 Bearer Token（也可通过 TV_CHARTS_PUSH_TOKEN 设置）")
    args = parser.parse_args()

    _load_env(args.env_file)
    bundle = build_bundle(limit=args.limit, enrich=not args.no_enrich)

    # 若某个维度本次抓取失败且旧文件里有数据，保留旧维度数据，避免覆盖成空榜单。
    if args.output.is_file():
        try:
            previous = json.loads(args.output.read_text(encoding="utf-8"))
            prev_charts = previous.get("charts") or {}
            for key, items in list(bundle["charts"].items()):
                if not items and prev_charts.get(key):
                    bundle["charts"][key] = prev_charts[key]
        except (OSError, ValueError):
            pass

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(bundle, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    push_url = args.push_url.strip() or os.environ.get("TV_CHARTS_PUSH_URL", "").strip()
    push_token = args.push_token.strip() or os.environ.get("TV_CHARTS_PUSH_TOKEN", "").strip()
    pushed_status = None
    if push_url:
        pushed_status = push_bundle(bundle, push_url, push_token)

    summary = {
        "output": str(args.output),
        "generated_at": bundle["generated_at"],
        "counts": {key: len(items) for key, items in bundle["charts"].items()},
        "warnings": bundle["warnings"],
        "pushed_status": pushed_status,
    }
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
