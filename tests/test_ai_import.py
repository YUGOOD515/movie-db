"""测试无 IMDb 兜底入库、无限量受保护 AI 通道与 AI 导入决策卡/轻对话服务。"""

from __future__ import annotations

from contextlib import closing
import sqlite3
import tempfile
import unittest
from pathlib import Path
import re
from unittest.mock import MagicMock, patch

import app as movie_app
from connectors import llm, tmdb
from models import database, library
from models.identifiers import (
    is_imdb_id,
    is_local_id,
    is_tmdb_fallback_id,
    is_valid_title_id,
    local_episode_id,
    local_title_id,
    tmdb_episode_id,
    tmdb_movie_id,
    tmdb_series_id,
)
from services import ai_import_advisor, cloud_account, media_discovery, media_import


FORBIDDEN_JARGON = (
    "SQL", "sql", "title_id", "title_relation", "title_basic", "ffprobe", "主键", "外键", "正则",
    "外站季集目录", "外站档案", "分集档案", "对应集号", "自动顺延", "本地独立入库", "不依赖外站", "不查外站",
)
SCHEMA_PATH = Path(__file__).resolve().parents[1] / "migrations" / "library_schema.sql"


def _init_db(db_path: Path, schema_sql: str | None = None) -> None:
    sql = schema_sql if schema_sql is not None else SCHEMA_PATH.read_text(encoding="utf-8")
    with closing(sqlite3.connect(db_path)) as db:
        db.executescript(sql)
        db.commit()


class FallbackIdentifierAndMigrationTests(unittest.TestCase):
    def test_identifier_helpers_and_validation(self):
        self.assertTrue(is_imdb_id("tt1234567"))
        self.assertTrue(is_valid_title_id("tt1234567"))
        self.assertTrue(is_valid_title_id(tmdb_movie_id(42)))
        self.assertTrue(is_valid_title_id(tmdb_series_id(99)))
        self.assertTrue(is_valid_title_id(tmdb_episode_id(99, 1, 2)))
        lid = local_title_id("/share/冷门短剧")
        lep = local_episode_id(lid, 1, 3)
        self.assertTrue(is_local_id(lid))
        self.assertTrue(is_valid_title_id(lid))
        self.assertTrue(is_valid_title_id(lep))
        self.assertTrue(is_tmdb_fallback_id(tmdb_series_id(99)))
        self.assertFalse(is_valid_title_id("invalid-id"))
        self.assertFalse(is_valid_title_id("tt"))

    def test_upgrade_library_relaxes_legacy_imdb_only_check_preserving_fk_rows(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = Path(tmp) / "legacy.db"
            schema = SCHEMA_PATH.read_text(encoding="utf-8")
            # 构造老版本严格限制仅 tt[0-9]* 的表结构
            legacy_schema, replaced = re.subn(
                r"CHECK\s*\([^)]*title_id\s+GLOB\s+'tt\[0-9\]\*'[^)]*\)",
                "CHECK (title_id GLOB 'tt[0-9]*')",
                schema,
                count=1,
            )
            self.assertEqual(replaced, 1)
            _init_db(db_path, legacy_schema)
            with closing(sqlite3.connect(db_path)) as db:
                db.execute(
                    "INSERT INTO title_basic (title_id, title_type, primary_title, display_title) VALUES (?, ?, ?, ?)",
                    ("tt0111161", "movie", "The Shawshank Redemption", "肖申克的救赎"),
                )
                db.execute(
                    "INSERT INTO media_file (title_id, alist_path) VALUES (?, ?)",
                    ("tt0111161", "/share/shawshank.mkv"),
                )
                db.commit()
                # 迁移前插入 tmdb-* 会触发 CHECK 失败
                with self.assertRaises(sqlite3.IntegrityError):
                    db.execute(
                        "INSERT INTO title_basic (title_id, title_type, primary_title, display_title) VALUES (?, ?, ?, ?)",
                        ("tmdb-tv-9988", "series", "No IMDb Show", "无编号剧集"),
                    )

            # 执行迁移后，原有外键关联行完整保留且允许插入 tmdb-* 与 local-*
            upgraded = library.upgrade_library(db_path)
            self.assertIn("title_basic_id_format", upgraded)
            with closing(sqlite3.connect(db_path)) as db:
                db.execute("PRAGMA foreign_keys = ON")
                db.execute(
                    "INSERT INTO title_basic (title_id, title_type, primary_title, display_title) VALUES (?, ?, ?, ?)",
                    ("tmdb-tv-9988", "series", "No IMDb Show", "无编号剧集"),
                )
                db.execute(
                    "INSERT INTO title_basic (title_id, title_type, primary_title, display_title) VALUES (?, ?, ?, ?)",
                    (local_title_id("custom-work"), "movie", "本地冷门片", "本地冷门片"),
                )
                db.commit()
                rows = db.execute("SELECT title_id FROM title_basic ORDER BY title_id").fetchall()
                files = db.execute("SELECT title_id, alist_path FROM media_file").fetchall()
                self.assertEqual(len(rows), 3)
                self.assertEqual(files, [("tt0111161", "/share/shawshank.mkv")])

    def test_tmdb_summary_and_episodes_fallback_without_imdb(self):
        tmdb._cache.clear()
        self.addCleanup(tmdb._cache.clear)
        fake_show = {
            "id": 77889,
            "name": "无外站编号的剧集",
            "original_name": "No IMDb Series",
            "first_air_date": "2025-02-01",
            "overview": "一部在 IMDb 尚未建档的冷门新剧。",
            "genres": [{"id": 18, "name": "Drama"}],
            "external_ids": {},
            "seasons": [{"season_number": 1, "episode_count": 2}],
        }
        fake_episodes = [
            {"id": 1001, "season_number": 1, "episode_number": 1, "name": "第一集", "air_date": "2025-02-01", "runtime": 45},
            {"id": 1002, "season_number": 1, "episode_number": 2, "name": "第二集", "air_date": "2025-02-08", "runtime": 45},
        ]

        def fake_detail(session, media_type, tmdb_id, append=""):
            if append.startswith("images") or append == "external_ids":
                return fake_show
            if append == "season/1":
                return {"season/1": {"episodes": fake_episodes}}
            return {key: {"imdb_id": ""} for key in append.split(",") if key}

        with tempfile.TemporaryDirectory() as tmp:
            db_path = Path(tmp) / "library.db"
            _init_db(db_path)
            with patch.object(tmdb, "_session", return_value=MagicMock()), \
                 patch.object(tmdb, "_get", return_value=fake_show), \
                 patch.object(tmdb, "fetch_detail", side_effect=fake_detail):
                summary = tmdb.fetch_title_summary("tv", 77889)
                self.assertEqual(summary["title_id"], "tmdb-tv-77889")
                self.assertFalse(summary["has_imdb_id"])

                with closing(database.connect_writable(db_path)) as db:
                    catalog = media_import.load_title_catalog(
                        db,
                        "tmdb-tv-77889",
                        custom_title={"extra_episodes": [[1, 3, "加更特别篇"]]},
                    )
                self.assertEqual(catalog["metadata"]["title_basic"]["title_id"], "tmdb-tv-77889")
                positions = {(ep["season_number"], ep["episode_number"]): ep["title_id"] for ep in catalog["episodes"]}
                self.assertEqual(positions[(1, 1)], "tmdb-ep-77889-s1e1")
                self.assertEqual(positions[(1, 2)], "tmdb-ep-77889-s1e2")
                self.assertEqual(positions[(1, 3)], "tmdb-ep-77889-s1e3")

    def test_build_local_catalog_without_any_external_source(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = Path(tmp) / "library.db"
            _init_db(db_path)
            root_id = local_title_id("/share/冷门自录合集")
            with closing(database.connect_writable(db_path)) as db:
                catalog = media_import.build_local_catalog(
                    db,
                    root_id,
                    {
                        "display_title": "冷门自录合集",
                        "media_type": "tv",
                        "year": 2024,
                        "episodes": [[1, 1, "开篇"], [1, 2, "续篇"]],
                    },
                )
            self.assertEqual(catalog["metadata"]["title_basic"]["title_id"], root_id)
            self.assertEqual(catalog["metadata"]["title_basic"]["title_type"], "series")
            self.assertEqual(len(catalog["episodes"]), 2)
            self.assertTrue(all(is_valid_title_id(ep["title_id"]) for ep in catalog["episodes"]))


class UnlimitedCloudAiFallbackTests(unittest.TestCase):
    def test_anonymous_client_id_and_unlimited_mode_when_logged_out(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = Path(tmp) / "library.db"
            _init_db(db_path)
            with patch.dict("os.environ", {"MOVIEDB_CLOUD_AI_DISABLED": "0"}, clear=False), \
                 patch.object(llm, "has_user_config", return_value=False), \
                 patch.object(cloud_account, "active_session", return_value=None):
                cid1 = cloud_account.anonymous_client_id(db_path)
                cid2 = cloud_account.anonymous_client_id(db_path)
                self.assertEqual(cid1, cid2)
                self.assertGreaterEqual(len(cid1), 16)
                self.assertTrue(cloud_account.can_use_llm_cloud(db_path))
                self.assertEqual(cloud_account.llm_cloud_mode(db_path), "unlimited_free")


class AiImportAdvisorTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = Path(self.tmp.name) / "library.db"
        self.img_root = Path(self.tmp.name) / "images"
        self.img_root.mkdir()
        _init_db(self.db_path)
        movie_app.app.config["TESTING"] = True
        movie_app.app.config["DATABASE"] = self.db_path
        movie_app.app.config["IMAGE_ROOT"] = self.img_root
        movie_app.app.config["READ_ONLY"] = False
        self.client = movie_app.app.test_client()
        ai_import_advisor.clear_deferred(self.db_path)

    def tearDown(self):
        ai_import_advisor.clear_deferred(self.db_path)
        self.tmp.cleanup()

    def _assert_no_jargon(self, card: dict):
        texts = [card.get("diagnosis", ""), card.get("short_status", "")]
        for opt in card.get("options", []):
            texts.append(opt.get("label", ""))
            # 每个操作按钮仅保留一句话，不再堆叠冗余 summary/effect
            self.assertNotIn("summary", opt)
            self.assertNotIn("effect", opt)
        joined = " ".join(texts)
        for bad in FORBIDDEN_JARGON:
            self.assertNotIn(bad, joined, f"发现禁止的技术术语 {bad!r}：{joined}")

    def test_diagnosis_and_three_options_across_all_scenarios(self):
        fake_scan = {
            "status": "complete",
            "done": 4,
            "total": 4,
            "recognized": 4,
            "to_recognize": 4,
            "roots": [{"path": "/share/剧集", "auto_import": False}],
            "pending_paths": [],
            "records": [
                # 1. 网盘漏集（缺少第 2 集）
                {
                    "path": "/share/剧集/漏集剧",
                    "name": "漏集剧",
                    "root": "/share/剧集",
                    "files": [
                        {"path": "/share/剧集/漏集剧/S01E01.mkv", "name": "S01E01.mkv", "size": 900_000_000},
                        {"path": "/share/剧集/漏集剧/S01E03.mkv", "name": "S01E03.mkv", "size": 920_000_000},
                    ],
                    "recognition": {
                        "status": "ready",
                        "title": {"title_id": "tt1000001", "name": "漏集剧", "year": 2024, "media_type": "tv"},
                        "positions": {
                            "/share/剧集/漏集剧/S01E01.mkv": [1, 1],
                            "/share/剧集/漏集剧/S01E03.mkv": [1, 3],
                        },
                    },
                },
                # 2. 混入预告片/损坏小文件
                {
                    "path": "/share/剧集/带样片剧",
                    "name": "带样片剧",
                    "root": "/share/剧集",
                    "files": [
                        {"path": "/share/剧集/带样片剧/S01E01.mkv", "name": "S01E01.mkv", "size": 800_000_000},
                        {"path": "/share/剧集/带样片剧/S01E02.mkv", "name": "S01E02.mkv", "size": 810_000_000},
                        {"path": "/share/剧集/带样片剧/trailer_sample.mp4", "name": "trailer_sample.mp4", "size": 4_000_000},
                    ],
                    "recognition": {
                        "status": "review",
                        "title": {"title_id": "tt1000002", "name": "带样片剧", "year": 2023, "media_type": "tv"},
                        "positions": {
                            "/share/剧集/带样片剧/S01E01.mkv": [1, 1],
                            "/share/剧集/带样片剧/S01E02.mkv": [1, 2],
                        },
                    },
                },
                # 3. 外站无 IMDb 编号的冷门剧
                {
                    "path": "/share/剧集/冷门剧",
                    "name": "冷门剧",
                    "root": "/share/剧集",
                    "files": [
                        {"path": "/share/剧集/冷门剧/EP01.mkv", "name": "EP01.mkv", "size": 500_000_000},
                    ],
                    "recognition": {
                        "status": "review",
                        "title": {"title_id": "tmdb-tv-5566", "name": "冷门剧", "year": 2025, "media_type": "tv"},
                        "positions": {"/share/剧集/冷门剧/EP01.mkv": [1, 1]},
                    },
                },
                # 4. 防和谐改名大体积 4K 电影（即使识别标了 not_media 也不应误判成教程/素材）
                {
                    "path": "/share/剧集/【合.力.变.神.计.划】4K REMUX",
                    "name": "【合.力.变.神.计.划】4K REMUX",
                    "root": "/share/剧集",
                    "files": [
                        {"path": "/share/剧集/【合.力.变.神.计.划】4K REMUX/2026.2160p.REMUX.mkv", "name": "2026.2160p.REMUX.mkv", "size": 49_000_000_000},
                    ],
                    "recognition": {"status": "unknown", "title": None, "alternatives": [], "not_media": True},
                },
                # 5. 真正的软件教程（非影视）
                {
                    "path": "/share/剧集/安装教程【必看】",
                    "name": "安装教程【必看】",
                    "root": "/share/剧集",
                    "files": [
                        {"path": "/share/剧集/安装教程【必看】/Win通用安装教程.mp4", "name": "Win通用安装教程.mp4", "size": 35_000_000},
                    ],
                    "recognition": {"status": "unknown", "title": None, "alternatives": [], "not_media": True},
                },
            ],
        }

        with patch.object(media_discovery, "scan_status", return_value=fake_scan), \
             patch.object(ai_import_advisor.import_jobs, "status", return_value={"jobs": []}):
            overview = ai_import_advisor.build_overview(self.db_path)
            self.assertTrue(overview["ok"])
            self.assertEqual(overview["issue_count"], 5)
            by_name = {item["name"]: item for item in overview["issues"]}

            self.assertEqual(by_name["漏集剧"]["category"], "missing_episodes")
            self.assertIn("第 2 集", by_name["漏集剧"]["diagnosis"])
            self.assertEqual(by_name["带样片剧"]["category"], "damaged_or_sample")
            self.assertEqual(len(by_name["带样片剧"]["options"][0]["action"]["items"]), 2)
            self.assertEqual(by_name["冷门剧"]["category"], "missing_source_data")
            self.assertEqual(by_name["【合.力.变.神.计.划】4K REMUX"]["category"], "obfuscated_movie")
            self.assertIn("4K", by_name["【合.力.变.神.计.划】4K REMUX"]["short_status"])
            self.assertEqual(by_name["安装教程【必看】"]["category"], "non_media")

            for card in overview["issues"]:
                self.assertEqual(len(card["options"]), 3, f"{card['name']} 必须固定给出 3 套方案")
                self.assertTrue(card.get("display_title"))
                self.assertTrue(card.get("short_status"))
                self._assert_no_jargon(card)

    def test_routes_overview_apply_defer_and_chat_scan(self):
        fake_scan = {
            "status": "complete",
            "done": 1,
            "total": 1,
            "recognized": 1,
            "to_recognize": 1,
            "roots": [{"path": "/share/电影", "auto_import": False}],
            "pending_paths": [],
            "records": [
                {
                    "path": "/share/电影/小众纪录片",
                    "name": "小众纪录片",
                    "root": "/share/电影",
                    "files": [{"path": "/share/电影/小众纪录片/doc.mkv", "name": "doc.mkv", "size": 600_000_000}],
                    "recognition": {"status": "unknown", "title": None, "alternatives": []},
                }
            ],
        }
        headers = {"Origin": "http://localhost"}
        with patch.object(media_discovery, "scan_status", return_value=fake_scan), \
             patch.object(ai_import_advisor.import_jobs, "status", return_value={"jobs": []}), \
             patch.object(ai_import_advisor.import_jobs, "submit", return_value={"jobs": [{"id": "j1"}]}) as mock_submit, \
             patch.object(ai_import_advisor.import_jobs, "submit_ready", return_value=[]), \
             patch.object(media_discovery, "start_scan", return_value=fake_scan) as mock_scan:
            res = self.client.get("/api/ai-import/overview")
            self.assertEqual(res.status_code, 200)
            data = res.get_json()
            self.assertEqual(data["issue_count"], 1)
            issue = data["issues"][0]
            # 方案 1 聚焦片名输入，方案 2 是本地直接入库（local-* 主键）
            self.assertEqual(issue["options"][0]["action"]["kind"], "focus_hint")
            local_opt = issue["options"][1]
            self.assertEqual(local_opt["action"]["kind"], "import_custom")
            self.assertTrue(is_local_id(local_opt["action"]["title_id"]))

            apply_res = self.client.post(
                "/api/ai-import/apply",
                json={"issue_id": issue["id"], "option_id": local_opt["id"]},
                headers=headers,
            )
            self.assertEqual(apply_res.status_code, 200)
            self.assertTrue(apply_res.get_json()["ok"])
            mock_submit.assert_called_once()
            submitted_sel = mock_submit.call_args[0][2][0]
            self.assertTrue(is_local_id(submitted_sel["title_id"]))
            self.assertIn("custom_title", submitted_sel)

            # 轻对话触发网盘更新
            chat_res = self.client.post(
                "/api/ai-import/chat",
                json={"message": "网盘新存了内容，帮我更新一下"},
                headers=headers,
            )
            self.assertEqual(chat_res.status_code, 200)
            chat_data = chat_res.get_json()
            self.assertEqual(chat_data["intent"], "scan_all")
            mock_scan.assert_called_once()

            # /manager/tasks 包含 pending_issues
            tasks_res = self.client.get("/manager/tasks")
            self.assertEqual(tasks_res.status_code, 200)
            self.assertEqual(tasks_res.get_json()["pending_issues"], 1)


if __name__ == "__main__":
    unittest.main()
