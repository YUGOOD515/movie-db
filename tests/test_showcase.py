"""沉浸式海报墙（全库横版背景图查询、五星换算与 /api/showcase 接口）测试。"""

from __future__ import annotations

import os
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

with patch.dict(os.environ, {"ALIST_AUTOSTART": "0", "MOVIEDB_AUTOSCAN_DISABLED": "1"}):
    import app as movie_app

from queries.showcase import get_showcase_titles
from viewmodels.showcase import build_showcase_viewmodel


class ShowcaseTest(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db_path = Path(self.tmpdir.name) / "library.db"
        base = movie_app.BASE_DIR
        with closing(sqlite3.connect(self.db_path)) as db:
            db.executescript((base / "migrations" / "library_schema.sql").read_text(encoding="utf-8"))
            # 插入 8 部带横版背景图的作品（超过首页 6 部 featured 上限）、1 部无横版图的作品、1 集单集
            for i in range(1, 9):
                tid = f"tt{9000000 + i}"
                rating = 9.0 if i == 1 else (None if i == 2 else 7.4)
                douban = 8.6 if i in (1, 2) else None
                db.execute(
                    """
                    INSERT INTO title_basic (
                        title_id, title_type, display_title, start_year,
                        average_rating, num_votes, douban_rating, douban_votes,
                        rt_critics_score, metacritic_score
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        tid,
                        "series" if i % 2 == 0 else "movie",
                        f"测试作品 {i}",
                        2020 + (i % 5),
                        rating,
                        10000 if rating else None,
                        douban,
                        5000 if douban else None,
                        92 if i == 1 else None,
                        85 if i == 1 else None,
                    ),
                )
                db.execute(
                    """
                    INSERT INTO title_artwork (title_id, artwork_type, position, local_path)
                    VALUES (?, 'landscape_poster', 1, ?)
                    """,
                    (tid, f"images/backdrop_{i}.jpg"),
                )
                if i == 1:
                    db.execute(
                        """
                        INSERT INTO title_artwork (title_id, artwork_type, position, local_path)
                        VALUES (?, 'logo', 1, 'images/logo_1.png')
                        """,
                        (tid,),
                    )
            # 无横版背景图的作品不应出现在海报墙中
            db.execute(
                """
                INSERT INTO title_basic (title_id, title_type, display_title, start_year)
                VALUES ('tt9990001', 'movie', '仅竖版海报', 2024)
                """
            )
            db.execute(
                """
                INSERT INTO title_artwork (title_id, artwork_type, position, local_path)
                VALUES ('tt9990001', 'poster', 1, 'images/poster_only.jpg')
                """
            )
            # 单集不应出现在海报墙中
            db.execute(
                """
                INSERT INTO title_basic (title_id, title_type, display_title, start_year)
                VALUES ('tt9990002', 'episode', '第一集', 2024)
                """
            )
            db.execute(
                """
                INSERT INTO title_artwork (title_id, artwork_type, position, local_path)
                VALUES ('tt9990002', 'landscape_poster', 1, 'images/ep_still.jpg')
                """
            )
            db.commit()

        self.prev_cfg = {k: movie_app.app.config.get(k) for k in ("DATABASE", "READ_ONLY", "TESTING")}
        movie_app.app.config.update(DATABASE=self.db_path, READ_ONLY=False, TESTING=True)
        movie_app.app.config.pop("LIBRARY_READY", None)
        self.client = movie_app.app.test_client()

    def tearDown(self):
        movie_app.app.config.update(self.prev_cfg)
        movie_app.app.config.pop("LIBRARY_READY", None)
        self.tmpdir.cleanup()

    def test_query_returns_all_library_backdrops_beyond_featured_cap(self):
        with closing(sqlite3.connect(self.db_path)) as db:
            db.row_factory = sqlite3.Row
            rows = get_showcase_titles(db)
        ids = {row["title_id"] for row in rows}
        self.assertEqual(len(rows), 8)
        self.assertNotIn("tt9990001", ids)
        self.assertNotIn("tt9990002", ids)

    def test_viewmodel_computes_stars_and_display_only_ratings(self):
        with closing(sqlite3.connect(self.db_path)) as db:
            db.row_factory = sqlite3.Row
            rows = get_showcase_titles(db)
        with movie_app.app.test_request_context("/api/showcase"):
            items = build_showcase_viewmodel(rows, static_urls=True)
        by_id = {item["title_id"]: item for item in items}

        first = by_id["tt9000001"]
        self.assertEqual(first["stars"], 4.5)
        self.assertEqual(first["logo_url"], "/static/images/logo_1.png")
        self.assertEqual(first["backdrop_url"], "/static/images/backdrop_1.jpg")
        self.assertEqual([r["key"] for r in first["ratings"]], ["imdb", "douban", "rt_critics", "metacritic"])
        for rating in first["ratings"]:
            self.assertNotIn("url", rating)
            self.assertTrue(rating["icon_url"].startswith("/static/"))

        # 无 IMDb 时回退豆瓣换算星级：8.6 / 2 = 4.3 -> 4.5
        second = by_id["tt9000002"]
        self.assertEqual(second["stars"], 4.5)
        self.assertEqual([r["key"] for r in second["ratings"]], ["douban"])

    def test_api_showcase_and_homepage_trigger(self):
        res = self.client.get("/api/showcase")
        self.assertEqual(res.status_code, 200)
        data = res.get_json()
        self.assertEqual(data["total"], 8)
        self.assertEqual(len(data["items"]), 8)

        # 只读模式下同样可读取全库海报墙
        movie_app.app.config["READ_ONLY"] = True
        ro_res = self.client.get("/api/showcase")
        self.assertEqual(ro_res.status_code, 200)
        self.assertEqual(ro_res.get_json()["total"], 8)

        # 首页渲染海报墙入口与全屏容器
        home_html = self.client.get("/").get_data(as_text=True)
        self.assertIn("data-showcase-open", home_html)
        self.assertIn("data-cinema-showcase", home_html)
        self.assertIn("data-showcase-exit", home_html)
        self.assertNotIn("tv-trending-heading", home_html)
        self.assertNotIn("tv-awards-heading", home_html)


if __name__ == "__main__":
    unittest.main()
