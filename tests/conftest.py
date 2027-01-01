import os
import tempfile
from pathlib import Path
from urllib.parse import urlparse

import pytest
import requests

# 收集用例时就会导入 app 并初始化数据库，等 autouse fixture 执行已经太晚。
# 同时隔离 Android 主题文件（数据目录的上一级）和开发环境指定的数据库。
_test_root = tempfile.TemporaryDirectory(prefix="moviedb-pytest-")
os.environ["MOVIEDB_DATA_DIR"] = str(Path(_test_root.name) / "data")
for key in ("MOVIEDB_DATABASE", "MOVIEDB_LOCAL_DATABASE", "MOVIEDB_DISCOVERY_DATABASE"):
    os.environ.pop(key, None)
for task in ("KEEPALIVE", "AUTOSCAN", "IMPORTS", "TONES"):
    os.environ[f"MOVIEDB_{task}_DISABLED"] = "1"
# 离线单测默认不主动走免登录云端 AI 反代，云服务专项测试会自行显式开启。
os.environ.setdefault("MOVIEDB_CLOUD_AI_DISABLED", "1")

from connectors import throttle
from services import import_runtime


@pytest.fixture(autouse=True)
def fast_throttle(monkeypatch, tmp_path):
    """测试中不真正限速：保留重试 / 熔断逻辑，但去掉令牌桶等待与退避睡眠。"""
    fast = {name: throttle.Policy(rate=1e6, burst=1e6, concurrency=16, max_wait=policy.max_wait,
                                  attempts=policy.attempts)
            for name, policy in throttle._policies().items()}
    monkeypatch.setattr(throttle, "_policies", lambda: fast)
    monkeypatch.setattr(throttle, "_backoff", lambda attempt: 0.0)
    monkeypatch.setenv("MOVIEDB_LOCAL_DATABASE", str(tmp_path / "local.db"))
    from services import imdb_identity
    monkeypatch.setattr(imdb_identity, "index_path", lambda: tmp_path / "imdb" / "index.sqlite3")
    # 部分桌面端点用例会暂时关闭 TESTING，仍不能启动真实的下载调度线程。
    monkeypatch.setattr(imdb_identity, "start_scheduler", lambda database: None)
    monkeypatch.setattr(imdb_identity, "wake_scheduler", lambda database: None)
    def unexpected_network(*args, **kwargs):
        url = kwargs.get("url") or (args[2] if len(args) > 2 else "")
        if urlparse(url).hostname in ("localhost", "127.0.0.1", "::1"):
            raise requests.ConnectionError("Local services are offline in tests")
        raise AssertionError("External HTTP requests must be mocked in tests")
    monkeypatch.setattr(requests.sessions.Session, "request", unexpected_network)
    throttle.reset()
    from services import media_source
    media_source.forget()
    # 豆瓣默认开启：测试里关掉，避免录入用例真的访问豆瓣（需要的用例自行开启并打桩）
    monkeypatch.setenv("DOUBAN_ENABLED", "0")
    yield
    import_runtime.reset()
    throttle.reset()
    media_source.forget()
