"""剧集热度榜、权威获奖殿堂、详情页荣誉背书与统一抓取脚本测试。"""

from __future__ import annotations

import json
import os
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import Mock, patch

with patch.dict(os.environ, {"ALIST_AUTOSTART": "0", "MOVIEDB_AUTOSCAN_DISABLED": "1"}):
    import app as movie_app

from connectors import tmdb, tv_charts
from models import local_store
from services import tv_recommendations


class TvRecommendationsTest(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db_path = Path(self.tmpdir.name) / "library.db"
        self.local_db = Path(self.tmpdir.name) / "local.db"
        base = movie_app.BASE_DIR
        with closing(sqlite3.connect(self.db_path)) as db:
            db.executescript((base / "migrations" / "library_schema.sql").read_text(encoding="utf-8"))
            db.executescript((base / "tests" / "fixtures" / "library_fixture.sql").read_text(encoding="utf-8"))
            # 补充一部历届经典获奖剧集（绝命毒师），验证库内匹配与详情页荣誉背书
            db.execute(
                """
                INSERT INTO title_basic (
                    title_id, tmdb_id, title_type, primary_title, original_title,
                    original_language, display_title, start_year, end_year,
                    runtime_minutes, genres, overview, average_rating, num_votes
                ) VALUES (
                    'tt0903747', 1396, 'series', 'Breaking Bad', 'Breaking Bad',
                    'en', '绝命毒师', 2008, 2013,
                    47, 'Crime,Drama,Thriller', '高中化学老师走上制毒之路。', 9.5, 2200000
                )
                """
            )
            db.commit()
        self.prev_env = {k: os.environ.get(k) for k in ("MOVIEDB_LOCAL_DATABASE", "MOVIEDB_TV_CHARTS_OFFLINE")}
        os.environ["MOVIEDB_LOCAL_DATABASE"] = str(self.local_db)
        os.environ["MOVIEDB_TV_CHARTS_OFFLINE"] = "1"
        local_store.reset()
        self.prev_cfg = {k: movie_app.app.config.get(k) for k in ("DATABASE", "READ_ONLY", "TESTING")}
        movie_app.app.config.update(DATABASE=self.db_path, READ_ONLY=False, TESTING=True)
        movie_app.app.config.pop("LIBRARY_READY", None)
        self.client = movie_app.app.test_client()

    def tearDown(self):
        movie_app.app.config.update(self.prev_cfg)
        movie_app.app.config.pop("LIBRARY_READY", None)
        for key, value in self.prev_env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
        local_store.reset()
        self.tmpdir.cleanup()

    def test_awards_archive_and_official_logos_are_complete(self):
        archive = tv_recommendations.get_awards_archive()
        self.assertGreaterEqual(archive.get("schema_version", 1), 2)
        awards = archive["awards"]
        self.assertEqual([a["id"] for a in awards], ["emmy", "golden_globe", "bafta", "magnolia", "baeksang"])
        for award in awards:
            logo_file = movie_app.BASE_DIR / "static" / award["logo"]
            self.assertTrue(logo_file.is_file(), f"Missing logo: {logo_file}")
            keys = [ed["key"] for ed in award["editions"]]
            self.assertEqual(keys, ["2026", "2025", "classic"])
            for ed in award["editions"]:
                self.assertGreaterEqual(len(ed["entries"]), 7)
                flagships = [e for e in ed["entries"] if e.get("group") == "flagship"]
                people = [e for e in ed["entries"] if e.get("group") in ("leading", "supporting", "craft")]
                self.assertEqual(len(flagships), 3)
                self.assertGreaterEqual(len(people), 4)
                for entry in ed["entries"]:
                    self.assertTrue(entry["title"])
                    self.assertTrue(entry["category"])
                    self.assertTrue(entry.get("tmdb_id"), f"Missing tmdb_id for {entry['title']}")
                for person in people:
                    self.assertTrue(person.get("winner_name"), f"Missing winner_name for {person['category']}")

    def test_homepage_excludes_trending_and_awards_since_discover_owns_them(self):
        response = self.client.get("/")
        self.assertEqual(response.status_code, 200)
        html = response.get_data(as_text=True)
        self.assertIn('id="recent-added-heading"', html)
        self.assertIn('id="genres-heading"', html)
        self.assertNotIn('id="tv-trending-heading"', html)
        self.assertNotIn('id="tv-awards-heading"', html)
        self.assertNotIn('id="tv-preview-modal"', html)

        discover_charts = self.client.get("/discover")
        self.assertEqual(discover_charts.status_code, 200)
        self.assertIn('id="tv-preview-modal"', discover_charts.get_data(as_text=True))

        discover_awards = self.client.get("/discover?tab=awards")
        self.assertEqual(discover_awards.status_code, 200)
        awards_html = discover_awards.get_data(as_text=True)
        for name in ("艾美奖", "金球奖", "BAFTA", "白玉兰奖", "百想"):
            self.assertIn(name, awards_html)
        self.assertIn('id="tv-preview-modal"', awards_html)

    def test_preview_modal_sits_outside_isolated_main(self):
        for path in ("/discover", "/tv/charts", "/tv/awards"):
            with self.subTest(path=path):
                html = self.client.get(path).get_data(as_text=True)
                self.assertEqual(html.count('id="tv-preview-modal"'), 1)
                self.assertGreater(html.index('id="tv-preview-modal"'), html.index("</main>"))

    def test_award_stacks_pair_latest_shows_with_winners(self):
        from queries.recommendations import get_library_tv_index
        from viewmodels.recommendations import build_home_recommendations

        with movie_app.app.test_request_context("/"):
            db = movie_app.get_db()
            charts_bundle = tv_recommendations.get_charts_bundle(
                movie_app.app.config["DATABASE"], read_only=False
            )
            awards_archive = tv_recommendations.get_awards_archive()
            library_index = get_library_tv_index(db)
            rec = build_home_recommendations(charts_bundle, awards_archive, library_index, read_only=False)
        rows = rec["awards_wall"]["rows"]
        awards = tv_recommendations.get_awards_archive()["awards"]
        self.assertEqual(len(rows), len(awards))
        for row, award in zip(rows, awards):
            latest = award["editions"][0]
            self.assertEqual(row["id"], award["id"])
            self.assertEqual(row["english_name"], award["english_name"])
            self.assertEqual(row["introduction"], award["introduction"])
            shows = row["shows"]
            people = row["people"]
            self.assertEqual(len(shows), 3)
            self.assertEqual(len(people), 6)
            portraits = {e["person_profile_path"] for e in latest["entries"] if e.get("person_profile_path")}
            for show in shows:
                self.assertFalse(any((show.get("poster_url") or "").endswith(path) for path in portraits))
            for person in people:
                self.assertTrue(person.get("original_name"))
                self.assertTrue(person.get("portrait_url"))

    def test_awards_keep_each_prize_and_portrait_in_its_category(self):
        for award in tv_recommendations.get_awards_archive()["awards"]:
            for edition in award["editions"]:
                with self.subTest(award=award["id"], edition=edition["key"]):
                    response = self.client.get("/tv/awards", query_string={
                        "award": award["id"], "edition": edition["key"],
                    })
                    self.assertEqual(response.status_code, 200)
                    html = response.get_data(as_text=True)
                    people = [e for e in edition["entries"] if e["group"] != "flagship"]
                    self.assertEqual(html.count('class="tv-portrait-frame '), len(people))
                    self.assertEqual(html.count('class="tv-portrait-category"'), len(people))
                    self.assertEqual(html.count('class="tv-portrait-work"'), len(people))
                    self.assertNotIn('class="tv-portrait-wordmark', html)
                    self.assertNotIn('class="tv-portrait-logo', html)
                    for group in ("leading", "supporting", "craft"):
                        winners = [e for e in people if e["group"] == group]
                        if winners:
                            section = html.split(f'id="chapter-{group}"')[1].split("</section>")[0]
                            self.assertEqual(section.count('class="tv-portrait-name"'), len(winners))
                            for winner in winners:
                                self.assertIn(winner["category"], section)
                                self.assertIn(winner["winner_name"], section)
                    self.assertEqual(html.count('class="tv-triptych-still '), 3)

    def test_discover_and_charts_show_only_period_controls(self):
        for path in ("/discover", "/tv/charts?source=douban&period=week"):
            html = self.client.get(path).get_data(as_text=True)
            self.assertEqual(html.count('class="ranked-feature"'), 3)
            self.assertEqual(html.count('class="segmented-control text-nowrap flex-shrink-0"'), 2)
            self.assertEqual(html.count('class="btn btn-sm active"'), 2)
            self.assertIn('aria-label="切换榜单周期"', html)
            self.assertNotIn('切换榜单来源', html)
            self.assertNotIn('source=douban', html)
            self.assertNotIn('href="/top"', html)

    def test_picks_start_off_and_never_post(self):
        html = self.client.get("/discover?tab=picks").get_data(as_text=True)
        self.assertIn("data-picks-on", html)
        self.assertIn('data-picks-play hidden', html)
        script = (movie_app.BASE_DIR / "static/picks.js").read_text(encoding="utf-8")
        self.assertNotIn("POST", script)

    def test_picks_combine_sources_only_after_activation(self):
        with patch.object(movie_app, "get_library_media_index", side_effect=AssertionError):
            self.assertEqual(self.client.get("/discover?tab=picks").status_code, 200)
        with patch.dict(os.environ, {"MOVIEDB_TV_CHARTS_OFFLINE": "1"}):
            response = self.client.get("/api/discover/picks")
        self.assertEqual(response.status_code, 200)
        self.assertTrue(response.cache_control.no_store)
        cards = response.json["items"]
        self.assertEqual(len(cards), len({row["title_id"] for row in cards}))
        self.assertEqual({row["media_type"] for row in cards}, {"movie", "tv"})
        self.assertTrue(all(row["backdrop_url"] and isinstance(row["genres"], list) for row in cards))
        self.assertTrue(any(not row["in_library"] and row["enrich_url"] for row in cards))

    def test_picks_use_the_same_public_movie_chart_and_cache_it(self):
        rows = [{"id": 23, "title": "测试电影", "release_date": "2025-08-01",
                 "genre_ids": [28], "backdrop_path": "/sample.jpg"}]
        with patch.dict(os.environ, {"MOVIEDB_TV_CHARTS_OFFLINE": "0"}), patch.object(
                tv_charts, "_tmdb_get_with_fallback", return_value={"results": rows}) as fetch:
            for _ in range(2):
                cards = self.client.get("/api/discover/picks").json["items"]
                card = next(item for item in cards if item["title_id"] == "tmdb-movie-23")
                self.assertEqual(card["genres"], ["动作"])
                self.assertEqual(card["media_type"], "movie")
            fetch.assert_called_once_with("/trending/movie/week", {"language": tmdb.LANGUAGE, "page": 1})

    def test_ranked_logos_prefer_chinese_and_do_not_block_charts(self):
        rows = [{"tmdb_id": i} for i in range(1, 5)]
        other = [{"tmdb_id": 1}]
        responses = [
            {"logos": [{"iso_639_1": "en", "file_path": "/en.png"},
                       {"iso_639_1": "zh", "file_path": "/zh.png"}]},
            {"logos": []},
            ConnectionError("offline"),
        ]
        with patch.object(tv_charts, "_tmdb_get_with_fallback", side_effect=responses) as fetch:
            tv_charts.enrich_ranked_logos([rows, other])
        self.assertEqual(fetch.call_count, 3)
        self.assertEqual(rows[0]["logo_path"], "/zh.png")
        self.assertEqual(other[0]["logo_path"], "/zh.png")
        self.assertTrue(all("logo_path" not in row for row in rows[1:]))

    def test_charts_and_awards_pages_and_library_match(self):
        for period in ("day", "week"):
            res = self.client.get(f"/tv/charts?period={period}")
            self.assertEqual(res.status_code, 200)
            self.assertIn("剧集热度", res.get_data(as_text=True))

        res = self.client.get("/tv/awards?award=emmy&edition=classic")
        self.assertEqual(res.status_code, 200)
        html = res.get_data(as_text=True)
        # fixture 中包含绝命毒师 (tt0903747)，历届经典应准确识别为库内并直达详情页，同时呈现人像画廊
        self.assertIn("绝命毒师", html)
        self.assertIn("/title/tt0903747", html)
        self.assertIn("tv-triptych-grid", html)
        self.assertIn("tv-portrait-grid", html)
        self.assertIn("布莱恩·科兰斯顿", html)

        # 验证全部 5 个奖项的 2026 届页面均可正常渲染
        for aid in ("emmy", "golden_globe", "bafta", "magnolia", "baeksang"):
            r = self.client.get(f"/tv/awards?award={aid}&edition=2026")
            self.assertEqual(r.status_code, 200)
            self.assertIn("tv-hall-mast", r.get_data(as_text=True))

    def test_detail_page_displays_award_honors(self):
        res = self.client.get("/title/tt0903747")
        self.assertEqual(res.status_code, 200)
        html = res.get_data(as_text=True)
        self.assertNotIn("detail-honors-row", html)
        self.assertNotIn("tv-honor-chip", html)
        ratings = html.split('class="detail-ratings-row', 1)[1].split("</div>", 1)[0]
        self.assertIn('alt="IMDb"', ratings)
        self.assertEqual(ratings.count('class="detail-rating-item detail-award '), 1)
        self.assertIn("icons/awards/emmy.svg", ratings)
        self.assertIn("<span>最佳剧情剧集</span>", ratings)
        self.assertIn("/tv/awards?award=emmy&amp;edition=classic", ratings)

    def test_series_highlights_the_show_award_before_individual_wins(self):
        from viewmodels.recommendations import build_detail_honors

        honors = tv_recommendations.get_title_awards("tt7366338")
        with movie_app.app.test_request_context():
            selected = build_detail_honors(honors, series=True)
            self.assertEqual([(h["award_id"], h["category"]) for h in selected], [("bafta", "最佳限定剧")])
            self.assertEqual(build_detail_honors([], series=True), [])
            self.assertEqual(build_detail_honors(honors[:1], series=True)[0]["category"], "限定剧编剧")

    def test_api_charts_and_preview_endpoints(self):
        res = self.client.get("/api/tv/charts?source=global&period=week")
        self.assertEqual(res.status_code, 200)
        payload = res.get_json()
        self.assertEqual(payload["source"], "global")
        self.assertEqual(payload["period"], "week")
        self.assertIn("top3", payload["chart"])

        # 按已知获奖剧集查询预览
        prev = self.client.get("/api/tv/preview?tmdb_id=250307")
        self.assertEqual(prev.status_code, 200)
        preview = prev.get_json()["preview"]
        self.assertEqual(preview["title"], "匹兹堡医护前线")
        self.assertTrue(preview["honors"])

        bad = self.client.get("/api/tv/preview")
        self.assertEqual(bad.status_code, 400)

        invalid = self.client.get("/api/tv/preview?tmdb_id=250307&media_type=film")
        self.assertEqual(invalid.status_code, 400)
        self.assertIn("error", invalid.get_json())

    def test_movie_preview_is_distinct_from_tv_with_same_tmdb_id(self):
        with closing(sqlite3.connect(self.db_path)) as db:
            db.execute(
                """
                INSERT INTO title_basic (
                    title_id, tmdb_id, title_type, primary_title, original_title,
                    original_language, display_title, start_year, runtime_minutes,
                    genres, overview, average_rating, num_votes
                ) VALUES (
                    'tt9990001', 250307, 'movie', 'Same Number Film', 'Same Number Film',
                    'en', '同号电影', 2024, 135, 'Drama', '同号电影简介。', 7.1, 100
                )
                """
            )
            db.execute(
                """
                INSERT INTO title_basic (
                    title_id, tmdb_id, title_type, primary_title, original_title,
                    original_language, display_title, start_year, runtime_minutes,
                    genres, overview, average_rating, num_votes
                ) VALUES (
                    'tt9990002', 1330021, 'series', 'Same Number Show', 'Same Number Show',
                    'en', '同号剧集', 2024, 45, 'Drama', '同号剧集简介。', 7.2, 100
                )
                """
            )
            db.commit()

        tv = self.client.get("/api/tv/preview?tmdb_id=250307")
        self.assertEqual(tv.status_code, 200)
        tv_preview = tv.get_json()["preview"]
        self.assertEqual(tv_preview["title"], "匹兹堡医护前线")
        self.assertEqual(tv_preview["media_type"], "tv")
        self.assertFalse(tv_preview["in_library"])
        self.assertTrue(all("/tv/" in link["url"] for link in tv_preview["external_links"] if link["label"] == "TMDB"))

        movie_detail = {
            "media_type": "movie",
            "tmdb_id": 1330021,
            "imdb_id": "tt33100314",
            "title": "非凡生灵",
            "original_title": "Remarkably Bright Creatures",
            "year": 2026,
            "overview": "水族馆夜班清洁工与章鱼的故事。",
            "poster_path": "/qJPkSzyZPvDn3BsILd7po25uLdV.jpg",
            "backdrop_path": "/bVGHSe47W6oCQL1Q88pvRAet51A.jpg",
            "logo_path": "/cLe3l43nJHI7oA7kVsrvTWkKBao.png",
            "tmdb_rating": 8.3,
            "runtime_minutes": 135,
            "director": "Olivia Newman",
            "origin_country": ["US"],
            "genres": ["Drama"],
        }
        with patch.dict(os.environ, {"MOVIEDB_TV_CHARTS_OFFLINE": "0"}), \
                patch("connectors.tv_charts.fetch_tmdb_preview_detail", return_value=movie_detail) as fetch:
            movie = self.client.get("/api/tv/preview?tmdb_id=1330021&media_type=movie")
        self.assertEqual(movie.status_code, 200)
        preview = movie.get_json()["preview"]
        self.assertEqual(preview["media_type"], "movie")
        self.assertEqual(preview["title"], "非凡生灵")
        self.assertEqual(preview["runtime_label"], "2 小时 15 分")
        self.assertEqual(preview["director"], "Olivia Newman")
        self.assertIsNone(preview["seasons_count"])
        self.assertFalse(preview["in_library"])
        self.assertTrue(any(link["url"] == "https://www.themoviedb.org/movie/1330021" for link in preview["external_links"]))
        self.assertFalse(any("/tv/1330021" in link["url"] for link in preview["external_links"]))
        fetch.assert_called()
        self.assertEqual(fetch.call_args.args[1], "movie")

        with patch.dict(os.environ, {"MOVIEDB_TV_CHARTS_OFFLINE": "0"}), \
                patch("connectors.tv_charts.fetch_tmdb_preview_detail", return_value=None):
            degraded = self.client.get("/api/tv/preview?tmdb_id=424242&media_type=movie")
        self.assertEqual(degraded.status_code, 200)
        fallen = degraded.get_json()["preview"]
        self.assertEqual(fallen["media_type"], "movie")
        self.assertEqual(fallen["tmdb_id"], 424242)
        self.assertFalse(fallen["in_library"])

    def test_person_preview_endpoint_and_archive_fallback(self):
        missing = self.client.get("/recommendations/person")
        self.assertEqual(missing.status_code, 400)

        unknown = self.client.get("/recommendations/person?id=1")
        self.assertEqual(unknown.status_code, 404)

        ok = self.client.get("/recommendations/person?id=13526")
        self.assertEqual(ok.status_code, 200)
        person = ok.get_json()["person"]
        self.assertEqual(person["id"], 13526)
        self.assertEqual(person["name"], "诺亚·怀尔")
        self.assertTrue(person["awards"])
        self.assertEqual(person["awards"][0]["title"], "匹兹堡医护前线")

        with patch.dict(os.environ, {"MOVIEDB_TV_CHARTS_OFFLINE": "0"}), \
                patch("connectors.tmdb.fetch_person", side_effect=ConnectionError("offline")):
            fallback = self.client.get("/recommendations/person?id=13526")
        self.assertEqual(fallback.status_code, 200)
        fallen = fallback.get_json()["person"]
        self.assertEqual(fallen["name"], "诺亚·怀尔")
        self.assertTrue(fallen["portrait_url"])
        self.assertTrue(fallen["awards"])
        self.assertTrue(fallen["stale"])

    def test_person_credits_prefer_awarded_and_real_roles_over_guest_spots(self):
        from viewmodels.people import _collect_credits

        def credit(tmdb_id, character, votes, episodes, genres=(18,)):
            return {"media_type": "tv", "id": tmdb_id, "name": str(tmdb_id), "character": character,
                    "vote_count": votes, "episode_count": episodes, "genre_ids": list(genres)}

        cast = [credit(1, "Doctor", 9000, 1), credit(2, "Self - Guest", 8000, 9),
                credit(3, "", 7000, 9, (10767,)), credit(4, "Carter", 900, 254), credit(5, "Robby", 300, 30)]
        picked = _collect_credits({"combined_credits": {"cast": cast}}, {("tv", 5)})
        self.assertEqual([item["tmdb_id"] for item in picked], [5, 4])
        only_guest = _collect_credits({"combined_credits": {"cast": cast[:1]}})
        self.assertEqual([item["tmdb_id"] for item in only_guest], [1])

    def test_person_out_of_library_movies_include_preview_url(self):
        live = {
            "name": "诺亚·怀尔",
            "combined_credits": {
                "cast": [{
                    "media_type": "movie",
                    "id": 550,
                    "title": "搏击俱乐部",
                    "vote_count": 9000,
                    "genre_ids": [18],
                    "poster_path": "/pB8BM7pdSp6B6Ih7QZ4DrQ3PmJK.jpg",
                }],
                "crew": [],
            },
        }
        with patch.dict(os.environ, {"MOVIEDB_TV_CHARTS_OFFLINE": "0"}), \
                patch("connectors.tmdb.fetch_person", return_value=live):
            response = self.client.get("/recommendations/person?id=13526")
        self.assertEqual(response.status_code, 200)
        credits = response.get_json()["person"]["credits"]
        movie = next(item for item in credits if item["tmdb_id"] == 550)
        self.assertEqual(movie["media_type"], "movie")
        self.assertFalse(movie["in_library"])
        self.assertIn("media_type=movie", movie["preview_url"])
        self.assertIn("tmdb_id=550", movie["preview_url"])

    def test_person_cards_open_person_preview_and_show_cards_keep_tv_preview(self):
        html = self.client.get("/tv/awards?award=emmy&edition=2026").get_data(as_text=True)
        self.assertIn('data-tv-person=', html)
        self.assertIn('aria-label="查看人物《诺亚·怀尔》"', html)
        self.assertIn('aria-label="预览剧集《', html)
        flagship = html.split('aria-label="获奖剧集"', 1)[-1].split("tv-hall-awards", 1)[0]
        self.assertIn("data-tv-preview=", flagship)
        self.assertNotIn("data-tv-person=", flagship)
        person_section = html.split('id="chapter-leading"', 1)[1]
        self.assertIn("data-tv-person=", person_section)
        self.assertNotIn("data-tv-preview=", person_section)
        modal = html.split('id="tv-preview-modal"', 1)[1]
        self.assertNotIn("text-warning", modal)
        self.assertNotIn("btn-outline-secondary", modal)
        preview_js = (movie_app.BASE_DIR / "static" / "tv-preview.js").read_text(encoding="utf-8")
        self.assertNotIn("text-warning", preview_js)
        charts_html = self.client.get("/discover").get_data(as_text=True)
        self.assertNotIn("text-warning", charts_html)
        self.assertIn("tv-chart-poster-grid", charts_html)
        self.assertIn("tv-rank-mark", charts_html)

    def test_read_only_mode_allows_browsing_without_network(self):
        movie_app.app.config["READ_ONLY"] = True
        with patch.object(tv_charts, "fetch_tmdb_trending", side_effect=AssertionError("must not call network")):
            for path in (
                "/",
                "/tv/charts",
                "/tv/charts?source=douban&period=week",
                "/tv/awards",
                "/tv/awards?award=golden_globe&edition=2026",
                "/tv/awards?award=emmy&edition=2025",
                "/api/tv/charts?source=global&period=day&refresh=1",
                "/api/tv/preview?tmdb_id=250307",
                "/api/tv/preview?tmdb_id=1330021&media_type=movie",
                "/recommendations/person?id=13526",
            ):
                res = self.client.get(path)
                self.assertEqual(res.status_code, 200, f"Read-only failed for {path}")
        self.assertEqual(self.client.get("/recommendations/image?source=tmdb&ref=/abc12345.jpg").status_code, 503)

    def test_stale_cache_fallback_when_upstream_fails(self):
        # 写入一条已过期的本地缓存，断网刷新失败时应保留旧数据并标记 stale=True
        local_store.cache_put(
            self.db_path,
            "tv_charts:v3:global:day",
            {
                "source": "global",
                "period": "day",
                "items": [{"rank": 1, "tmdb_id": 999999, "title": "陈旧缓存测试剧", "year": 2026}],
                "updated_at": "2026-01-01T00:00:00Z",
                "origin": "live",
            },
            ttl=-60,
        )
        with patch.object(tv_charts, "fetch_tmdb_trending", side_effect=ConnectionError("offline")):
            chart = tv_recommendations.get_chart(self.db_path, "global", "day", force_refresh=True, allow_refresh=False)
        self.assertTrue(chart["stale"])
        self.assertEqual(chart["items"][0]["title"], "陈旧缓存测试剧")

    def test_cloud_gateway_400_falls_back_to_direct_tmdb(self):
        cloud_400 = Mock(status_code=400)
        direct_200 = Mock(status_code=200)
        direct_200.json.return_value = {
            "results": [
                {"id": 12345, "name": "直连回退测试剧", "original_name": "Fallback Show", "first_air_date": "2026-01-01", "vote_average": 8.2}
            ]
        }
        fake_session = Mock()
        fake_session._moviedb_cloud = True
        fake_session.__enter__ = Mock(return_value=fake_session)
        fake_session.__exit__ = Mock(return_value=False)
        fake_session.get.return_value = cloud_400

        with patch.object(tmdb, "_session", return_value=fake_session):
            with patch.object(tmdb, "using_cloud", return_value=True):
                with patch.object(tmdb, "cloud_api_origin", return_value="https://cloud.example/v1/tmdb/api"):
                    with patch.object(tmdb, "_direct_fallback_get", return_value=direct_200) as fallback:
                        items = tv_charts.fetch_tmdb_trending("day", limit=5)
        fallback.assert_called_once()
        self.assertEqual(len(items), 1)
        self.assertEqual(items[0]["title"], "直连回退测试剧")

    def test_trending_fetches_extra_pages_for_unique_top_100(self):
        def page(endpoint, params):
            self.assertEqual(endpoint, "/trending/tv/week")
            start = 1 + (params["page"] - 1) * 18
            return {"total_pages": 500, "results": [{"id": i} for i in range(start, start + 20)]}

        with patch.object(tv_charts, "_tmdb_get_with_fallback", side_effect=page) as fetch:
            rows = tv_charts.fetch_tmdb_trending("week")
        self.assertEqual(fetch.call_count, 6)
        self.assertEqual([(r["tmdb_id"], r["rank"]) for r in rows], [(i, i) for i in range(1, 101)])

    def test_chart_fallback_reuses_working_official_origin(self):
        alternate = tmdb.OFFICIAL_API_ORIGINS[1]
        with patch.object(tmdb, "user_token", return_value="test"), \
                patch.object(tmdb, "_active_origin", alternate), \
                patch.object(tmdb, "configured_api_origin", return_value=tmdb.DEFAULT_API_ORIGIN), \
                patch.object(tmdb.requests, "get", return_value=Mock(status_code=200)) as get:
            tmdb._direct_fallback_get("/discover/tv", {}, timeout=tv_charts.CHART_TIMEOUT, attempts=1)
        self.assertEqual(get.call_args.args[0], alternate + "/discover/tv")
        self.assertEqual(get.call_args.kwargs["timeout"], tv_charts.CHART_TIMEOUT)

    def test_snapshot_filters_keep_global_rank_across_web_and_native(self):
        from android.app.src.main.python import native_library

        with patch.object(tv_charts, "_tmdb_get_with_fallback", side_effect=AssertionError):
            for period in ("day", "week"):
                rows = tv_recommendations.get_chart(None, period=period)["items"]
                self.assertEqual(len({row["tmdb_id"] for row in rows}), 100)
                self.assertEqual([row["rank"] for row in rows], list(range(1, 101)))
                sample = next(r for r in rows[3:] if r["genre_ids"] and r["origin_country"])
                genre, country = sample["genre_ids"][-1], sample["origin_country"][0]
                query = f"?period={period}&genre={genre}&country={country}"
                expected = [r["rank"] for r in rows if genre in r["genre_ids"] and country in r["origin_country"]]
                web = self.client.get("/api/tv/charts" + query).get_json()
                native = json.loads(native_library.browse("/discover" + query))
                self.assertEqual(web["chart"]["total"], len(expected))
                self.assertEqual([r["rank"] for r in web["chart"]["items"]], expected[:20])
                self.assertEqual([r["rank"] for r in native["chart"]["top3"] + native["chart"]["rail"]],
                                 expected[:20])
                collected = list(expected[:20])
                next_url = web["next_url"]
                while next_url:
                    page = self.client.get("/api" + next_url).get_json()
                    collected.extend(r["rank"] for r in page["chart"]["items"])
                    next_url = page["next_url"]
                self.assertEqual(collected, expected)

    def test_day_week_pages_match_discover_loading_without_losing_full_chart(self):
        from android.app.src.main.python import native_library
        from viewmodels import recommendations

        with patch.object(tv_charts, "_tmdb_get_with_fallback", side_effect=AssertionError):
            for period in ("day", "week"):
                full = tv_recommendations.get_chart(None, period=period)["items"]
                self.assertEqual(len(full), 100)
                with patch.object(recommendations, "_build_tv_card", wraps=recommendations._build_tv_card) as build:
                    html = self.client.get(f"/tv/charts?period={period}").get_data(as_text=True)
                    self.assertEqual(build.call_count, 20)
                self.assertEqual(html.count('class="ranked-feature"'), 3)
                self.assertEqual(html.count("data-tv-id="), 20)
                self.assertIn("共 100 部剧集", html)
                self.assertIn("加载更多", html)
                self.assertNotIn("共 20 部剧集", html)

                seen = []
                url = f"/tv/charts?period={period}"
                for page in range(1, 6):
                    payload = self.client.get("/api" + url).get_json()
                    native = json.loads(native_library.browse(url))
                    items = payload["chart"]["items"]
                    self.assertEqual(payload["chart"]["total"], 100)
                    self.assertEqual(len(items), 20)
                    self.assertEqual([row["tmdb_id"] for row in items],
                                     [row["tmdb_id"] for row in native["chart"]["top3"] + native["chart"]["rail"]])
                    if page == 1:
                        self.assertEqual(len(payload["chart"]["top3"]), 3)
                        self.assertEqual(len(payload["chart"]["rail"]), 17)
                    else:
                        self.assertEqual(payload["chart"]["top3"], [])
                        self.assertEqual(len(payload["chart"]["rail"]), 20)
                        page_html = self.client.get(url).get_data(as_text=True)
                        self.assertEqual(page_html.count('class="ranked-feature"'), 0)
                        self.assertEqual(page_html.count("data-tv-id="), 20)
                    ids = [row["tmdb_id"] for row in items]
                    self.assertEqual(len(ids), len(set(ids)))
                    self.assertTrue(set(ids).isdisjoint(seen))
                    seen.extend(ids)
                    if page < 5:
                        self.assertTrue(payload["next_url"])
                        self.assertEqual(native["next_url"], payload["next_url"])
                        url = payload["next_url"]
                    else:
                        self.assertFalse(payload["next_url"])
                        self.assertFalse(native["next_url"])
                        last_html = self.client.get(url).get_data(as_text=True)
                        self.assertNotIn("data-chart-more", last_html)
                self.assertEqual(seen, [row["tmdb_id"] for row in full])

                last = full[-1]
                found = tv_recommendations.find_known_tv_item(None, tmdb_id=last["tmdb_id"], read_only=True)
                self.assertEqual(found["tmdb_id"], last["tmdb_id"])
                preview = self.client.get(f"/api/tv/preview?tmdb_id={last['tmdb_id']}")
                self.assertEqual(preview.status_code, 200)
                self.assertEqual(preview.get_json()["preview"]["tmdb_id"], last["tmdb_id"])

            movie_app.app.config["READ_ONLY"] = True
            snapshot = self.client.get("/tv/charts?period=day").get_data(as_text=True)
            self.assertEqual(snapshot.count("data-tv-id="), 100)
            self.assertIn("共 100 部剧集", snapshot)
            self.assertIn("data-chart-local-more", snapshot)
            self.assertEqual(snapshot.count(" hidden data-chart-deferred"), 80)
            movie_app.app.config["READ_ONLY"] = False

    def test_day_week_pagination_keeps_revision_across_background_refresh(self):
        bundled = tv_recommendations._load_bundled_charts()["charts"]
        first = self.client.get("/api/tv/charts?period=day").get_json()
        original = [row["tmdb_id"] for row in first["chart"]["items"]]
        next_url = first["next_url"]
        self.assertIn("rev=", next_url)
        self.assertEqual(original, [row["tmdb_id"] for row in bundled["global_day"][:20]])

        rotated = bundled["global_day"][11:] + bundled["global_day"][:11]
        tv_recommendations._store_bundle_to_cache(
            self.db_path,
            {"generated_at": "2099-01-01T00:00:00Z", "charts": {"global_day": rotated}},
        )

        seen = list(original)
        while next_url:
            payload = self.client.get("/api" + next_url).get_json()
            ids = [row["tmdb_id"] for row in payload["chart"]["items"]]
            self.assertTrue(set(ids).isdisjoint(seen))
            seen.extend(ids)
            next_url = payload["next_url"]
        self.assertEqual(seen, [row["tmdb_id"] for row in bundled["global_day"]])
        self.assertEqual(len(seen), 100)

        reopen = self.client.get("/api/tv/charts?period=day").get_json()
        self.assertEqual(reopen["chart"]["items"][0]["tmdb_id"], rotated[0]["tmdb_id"])
        week = self.client.get("/api/tv/charts?period=week").get_json()
        self.assertEqual(week["chart"]["items"][0]["tmdb_id"], bundled["global_week"][0]["tmdb_id"])

        filtered = self.client.get("/api/tv/charts?period=day&genre=16").get_json()
        expected = [row["tmdb_id"] for row in rotated if 16 in row.get("genre_ids", [])]
        collected = [row["tmdb_id"] for row in filtered["chart"]["items"]]
        next_url = filtered["next_url"]
        tv_recommendations._store_bundle_to_cache(
            self.db_path,
            {"generated_at": "2099-01-02T00:00:00Z", "charts": {"global_day": bundled["global_day"]}},
        )
        while next_url:
            payload = self.client.get("/api" + next_url).get_json()
            collected.extend(row["tmdb_id"] for row in payload["chart"]["items"])
            next_url = payload["next_url"]
        self.assertEqual(collected, expected)

        preview = self.client.get(f"/api/tv/preview?tmdb_id={bundled['global_day'][0]['tmdb_id']}")
        self.assertEqual(preview.status_code, 200)

    def test_discover_uses_server_filters_pages_and_cache(self):
        from datetime import date, timedelta
        from android.app.src.main.python import native_library

        def page(endpoint, params):
            self.assertEqual(endpoint, "/discover/tv")
            self.assertEqual((params["with_genres"], params["with_origin_country"]), (16, "JP"))
            return {"total_pages": 2, "results": [{"id": params["page"], "name": "测试动画"}]}

        with patch.dict(os.environ, {"MOVIEDB_TV_CHARTS_OFFLINE": "0"}), \
                patch.object(tv_charts, "_tmdb_get_with_fallback", side_effect=page) as fetch:
            for period in ("popular", "rated", "airing"):
                url = f"/tv/charts?period={period}&genre=16&country=JP"
                first = self.client.get("/api" + url).get_json()
                params = fetch.call_args.args[1]
                if period == "rated":
                    self.assertEqual((params["sort_by"], params["vote_count.gte"]), ("vote_average.desc", 200))
                else:
                    self.assertEqual(params["sort_by"], "popularity.desc")
                if period == "airing":
                    self.assertEqual(date.fromisoformat(params["air_date.lte"]) -
                                     date.fromisoformat(params["air_date.gte"]), timedelta(days=6))
                native = json.loads(native_library.browse(url))
                self.assertEqual(native["next_url"], first["next_url"])
                second = json.loads(native_library.browse(first["next_url"]))
                self.assertEqual(second["chart"]["rail"][0]["rank"], 21)
                self.assertFalse(second["next_url"])
            self.assertEqual(fetch.call_count, 6)

    def test_discover_offline_never_substitutes_another_filter_or_page(self):
        for period in ("popular", "rated", "airing"):
            for query in ("", "&country=JP", "&page=2"):
                result = self.client.get(f"/api/tv/charts?period={period}{query}").get_json()
                self.assertEqual(result["chart"]["unavailable"], bool(query))
                self.assertEqual(bool(result["chart"]["items"]), not query)
                self.assertFalse(result["next_url"])

    def test_old_chart_links_and_remote_bundles_use_only_tmdb(self):
        charts = {"global_week": [{"tmdb_id": i, "title": "全球周榜", "genre_ids": []} for i in range(1, 101)],
                  "douban_week": [{"douban_id": "321", "title": "旧榜单"}]}
        tv_recommendations._store_bundle_to_cache(self.db_path, {"charts": charts})
        self.assertIsNone(local_store.cache_get(self.db_path, "tv_charts:v3:douban:week"))
        result = self.client.get("/api/tv/charts?source=douban&period=week").get_json()
        self.assertEqual((result["source"], result["period"]), ("global", "week"))
        self.assertEqual(result["chart"]["items"][0]["title"], "全球周榜")
        self.assertNotIn("douban", result["all_url"])

    def test_image_proxy_rejects_ssrf_and_invalid_paths(self):
        self.assertIsNone(tv_charts.fetch_proxy_image("tmdb", "../../etc/passwd", "w500"))
        self.assertIsNone(tv_charts.fetch_proxy_image("tmdb", "/valid123.jpg", "original"))
        self.assertIsNone(tv_charts.fetch_proxy_image("douban", "http://127.0.0.1:5055/secret.jpg"))
        self.assertIsNone(tv_charts.fetch_proxy_image("douban", "https://evil.example/view/photo.jpg"))
        self.assertIsNone(tv_charts.fetch_proxy_image("unknown", "/abc.jpg"))
        self.assertEqual(self.client.get("/recommendations/image?source=douban&ref=http://127.0.0.1/a.jpg").status_code, 404)

    def test_fetch_tv_charts_script_builds_unified_bundle(self):
        import sys
        sys.path.insert(0, str(movie_app.BASE_DIR / "scripts"))
        import fetch_tv_charts

        sample_tmdb = [{"rank": 1, "source": "global", "tmdb_id": 1396, "imdb_id": "", "title": "绝命毒师", "year": 2008}]
        with patch.object(tv_charts, "fetch_tmdb_trending", return_value=sample_tmdb), \
                patch.object(tv_charts, "fetch_tmdb_discover", return_value={"items": sample_tmdb}):
            bundle = fetch_tv_charts.build_bundle(limit=1, enrich=False)
        self.assertEqual(bundle["schema_version"], 1)
        self.assertEqual(bundle["warnings"], [])
        self.assertEqual(set(bundle["charts"]), {"global_day", "global_week", "global_popular",
                                                  "global_rated", "global_airing"})
        self.assertEqual(len(bundle["charts"]["global_day"]), 1)
        self.assertEqual(len(bundle["charts"]["global_week"]), 1)

    def test_native_android_recommendations_and_detail_award(self):
        from android.app.src.main.python import native_library

        home = json.loads(native_library.home())
        self.assertNotIn("recommendations", home)
        self.assertEqual(home["top_movies"], [])

        showcase = json.loads(native_library.browse("/showcase"))
        self.assertIn("items", showcase)

        charts = json.loads(native_library.browse("/tv/charts?source=douban&period=week"))
        self.assertEqual(charts["source"], "global")
        self.assertNotIn("source_tabs", charts)
        self.assertEqual(charts["period"], "week")
        self.assertEqual(charts["discover_tab"], "charts")
        self.assertEqual(len(charts["chart"]["top3"]), 3)

        discover_charts = json.loads(native_library.browse("/discover"))
        self.assertEqual(discover_charts["discover_tab"], "charts")
        self.assertIn("chart", discover_charts)

        discover_awards = json.loads(native_library.browse("/discover?tab=awards&award=emmy&edition=classic"))
        self.assertEqual(discover_awards["discover_tab"], "awards")
        self.assertEqual(discover_awards["active_award_id"], "emmy")

        settings_payload = json.loads(native_library.management("/settings"))
        self.assertIn("sources", [s["id"] for s in settings_payload["sections"]])
        self.assertIn("sources", settings_payload)

        awards = json.loads(native_library.browse("/tv/awards?award=emmy&edition=classic"))
        self.assertEqual(awards["active_award_id"], "emmy")
        self.assertEqual(awards["active_edition"], "classic")
        self.assertEqual(awards["discover_tab"], "awards")
        self.assertEqual(len(awards["flagship"]), 3)
        self.assertTrue(any(item["in_library"] and item["detail_url"] == "/title/tt0903747" for item in awards["flagship"]))

        detail = json.loads(native_library.browse("/title/tt0903747"))
        badge = detail["award_badge"]
        self.assertIsNotNone(badge)
        self.assertEqual(badge["award_id"], "emmy")
        self.assertEqual(badge["category"], "最佳剧情剧集")
        self.assertIn("/tv/awards?award=emmy&edition=classic", badge["href"])

        movie = json.loads(native_library.browse("/title/tt0816692"))
        self.assertIsNone(movie["award_badge"])

    def test_discover_route_and_unified_sidebar_nav(self):
        home_html = self.client.get("/").get_data(as_text=True)
        for label in ("媒体库", "发现", "收藏", "个性化", "设置"):
            self.assertIn(f"<span>{label}</span>", home_html)
        for removed in ("<span>源数据</span>", "<span>类型筛选</span>", "<span>剧集热度</span>", "<span>权威获奖</span>"):
            self.assertNotIn(removed, home_html)

        res_charts = self.client.get("/discover")
        self.assertEqual(res_charts.status_code, 200)
        body_charts = res_charts.get_data(as_text=True)
        self.assertIn("发现", body_charts)
        self.assertIn("剧集热度", body_charts)
        self.assertIn("权威获奖", body_charts)

        res_awards = self.client.get("/discover?tab=awards&award=emmy&edition=2026")
        self.assertEqual(res_awards.status_code, 200)
        body_awards = res_awards.get_data(as_text=True)
        self.assertIn("发现", body_awards)
        self.assertIn("艾美奖", body_awards)


if __name__ == "__main__":
    unittest.main()
