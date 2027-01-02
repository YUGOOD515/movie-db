"""首页：三页电影海报引导状态持久化与极简空库落点页。"""
import tempfile
import unittest
from pathlib import Path

from models import local_store
from viewmodels.home import build_home_viewmodel

EMPTY = {"featured": [], "recent_watch": [], "collections": [], "recent_added": [], "genre_titles": [],
         "unwatched": [], "top_movies": []}


class EmptyHomeTest(unittest.TestCase):
    def test_empty_library_flag(self):
        vm = build_home_viewmodel(EMPTY, empty_state_kind="no_root", show_guide=True)
        self.assertTrue(vm["empty_library"])
        self.assertTrue(vm["show_guide"])
        self.assertEqual(vm["empty_state_kind"], "no_root")

    def test_poster_guide_renders_three_step_flow(self):
        import app as module
        with module.app.test_request_context("/"):
            html = module.render_template(
                "index.html",
                page=build_home_viewmodel(EMPTY, empty_state_kind="no_drive", show_guide=True),
                first_run=True,
            )
        self.assertIn("data-poster-guide-root", html)
        self.assertIn("侧边栏", html)
        self.assertIn("下一步", html)
        self.assertNotIn("data-task-center", html)

    def test_empty_fallback_renders_after_guide_done(self):
        import app as module
        with module.app.test_request_context("/"):
            html = module.render_template(
                "index.html",
                page=build_home_viewmodel(EMPTY, empty_state_kind="no_drive", show_guide=False),
            )
        self.assertIn("data-empty-fallback", html)
        self.assertIn("还没有连接网盘", html)
        self.assertNotIn('class="empty-fall-wrap is-preparing"', html)
        self.assertIn("/settings#sources", html)
        self.assertIn("/discover", html)
        self.assertNotIn("尚无播放记录", html)

    def test_empty_fallback_renders_importing_without_error_flash(self):
        import app as module
        with module.app.test_request_context("/"):
            html = module.render_template(
                "index.html",
                page=build_home_viewmodel(EMPTY, empty_state_kind="importing", show_guide=False),
            )
        self.assertIn("data-empty-fallback", html)
        self.assertIn("正在准备你的媒体库", html)
        self.assertIn('class="empty-fall-wrap is-preparing"', html)
        self.assertIn('class="preparing-posters"', html)
        self.assertNotIn("loader-circle", html)
        self.assertNotIn("需要你确认", html)
        self.assertNotIn("没有找到可导入的影片", html)

    def test_empty_shelves_are_inline_hints_only(self):
        import app as module
        with module.app.test_request_context("/"):
            page = build_home_viewmodel({**EMPTY, "recent_added": [
                {"title_id": "tt1234567", "title_type": "movie", "display_title": "首部影片"}
            ]})
            html = module.render_template("index.html", page=page)
        self.assertIn("首部影片", html)
        self.assertIn("library-section--empty", html)
        self.assertIn("在作品详情页点爱心即可收藏", html)
        self.assertNotIn("empty-state squircle-card", html)
        self.assertNotIn("data-empty-fallback", html)

    def test_guide_state_persists_across_clear(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = Path(tmp) / "library.db"
            local_store.reset()
            self.assertEqual(local_store.get_state(db_path, "guide_state"), "")
            local_store.mark_guide_pending(db_path)
            self.assertEqual(local_store.get_state(db_path, "guide_state"), "pending")
            local_store.set_state(db_path, "guide_state", "done")
            local_store.mark_guide_pending(db_path)
            self.assertEqual(local_store.get_state(db_path, "guide_state"), "done")
            local_store.clear(db_path)
            self.assertEqual(local_store.get_state(db_path, "guide_state"), "done")
            local_store.reset()


if __name__ == "__main__":
    unittest.main()


class EmptyOverviewTest(unittest.TestCase):
    def render(self, query="", title_type="all"):
        import app as module
        from viewmodels.manager import build_manager_viewmodel
        overview = build_manager_viewmodel({"titles": [], "artwork": [], "query": query, "title_type": title_type})
        self.assertEqual(overview["filtered"], bool(query) or title_type != "all")
        return overview

    def test_filter_flag(self):
        self.render()
        self.render(query="沙丘")
        self.render(title_type="movie")
