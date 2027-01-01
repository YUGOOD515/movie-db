"""首页：新装还没有作品时展示建库进度与新手导览台。"""
import unittest

from viewmodels.home import build_home_viewmodel

EMPTY = {"featured": [], "recent_watch": [], "collections": [], "recent_added": [], "genre_titles": [],
         "unwatched": [], "top_movies": []}


class EmptyHomeTest(unittest.TestCase):
    def test_empty_library_flag(self):
        vm = build_home_viewmodel(EMPTY, empty_state_kind="no_root")
        self.assertTrue(vm["empty_library"])
        self.assertEqual(vm["empty_state_kind"], "no_root")

    def test_empty_home_page_links_to_association(self):
        import app as module
        with module.app.test_request_context("/"):
            html = module.render_template("index.html", page=build_home_viewmodel(EMPTY, empty_state_kind="no_drive"))
        self.assertIn("data-empty-guide", html)
        self.assertIn('data-empty-kind="no_drive"', html)
        self.assertIn("/settings#sources", html)
        self.assertIn("/discover", html)
        self.assertIn("侧边栏", html)
        self.assertIn("AI 导入助手", html)
        self.assertIn("个性化", html)
        self.assertNotIn("尚无播放记录", html)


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
