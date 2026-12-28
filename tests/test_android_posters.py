from pathlib import Path
from unittest.mock import patch

import pytest
from flask import Flask

from connectors import tmdb


def test_association_poster_uses_desktop_thumbnail_and_validates_ids(monkeypatch):
    monkeypatch.syspath_prepend(str(Path(__file__).resolve().parents[1] / "android/app/src/main/python"))
    from native_library import association_poster

    with patch.object(tmdb, "chinese_search_poster", return_value="/poster.jpg") as lookup:
        assert association_poster("movie", "42") == f"{tmdb.image_origin()}/w185/poster.jpg"
        assert association_poster("unknown", "42") == ""
        assert association_poster("tv", "tt123") == ""
        assert association_poster("movie", "0") == ""
        lookup.assert_called_once_with("movie", 42)
        lookup.return_value = None
        assert association_poster("tv", "123") == ""


def test_only_unlabelled_portraits_are_layered(tmp_path):
    images = [
        {"iso_639_1": "zh", "width": 500, "height": 750, "file_path": "/printed.jpg"},
        {"iso_639_1": None, "width": 750, "height": 500, "file_path": "/wide.jpg"},
        {"width": 500, "height": 750, "file_path": "/unknown.jpg"},
    ]
    path = tmp_path / "cover.jpg"
    with patch.object(tmdb, "_session"), patch.object(tmdb, "_fetch_image") as fetch, \
            patch.object(tmdb, "_get", return_value={"posters": images}):
        assert not tmdb.download_textless_poster("movie", 42, path)
        fetch.assert_not_called()
        images.append({"iso_639_1": None, "width": 500, "height": 750, "file_path": "/clean.jpg"})
        assert tmdb.download_textless_poster("movie", 42, path)
        assert fetch.call_args.args[1].endswith("/w780/clean.jpg")


@pytest.fixture
def portrait_client(tmp_path, monkeypatch):
    monkeypatch.syspath_prepend(str(Path(__file__).resolve().parents[1] / "android/app/src/main/python"))
    import android_posters

    app = Flask(__name__)
    monkeypatch.setattr(android_posters, "get_db", lambda: None)
    titles = {"tt1": {"title_type": "series", "tmdb_id": 42},
              "tt2": {"title_type": "movie", "tmdb_id": 42}}
    monkeypatch.setattr(android_posters, "get_title", lambda db, key: titles.get(key))
    android_posters.register_posters(app, tmp_path)
    return app.test_client()


def test_poster_cache_is_local_and_separates_movies_and_series(portrait_client, monkeypatch):
    calls = []

    def download(kind, number, path):
        calls.append((kind, number))
        path.write_bytes(kind.encode())
        return True

    monkeypatch.setattr(tmdb, "download_textless_poster", download)
    for key, expected in [("tt1", b"tv"), ("tt1", b"tv"), ("tt2", b"movie")]:
        with portrait_client.get("/android/portrait/" + key) as response:
            assert response.data == expected
    assert portrait_client.get("/android/portrait/missing").status_code == 404
    assert calls == [("tv", 42), ("movie", 42)]


@pytest.mark.parametrize("offline", [False, True])
def test_misses_and_offline_requests_do_not_block_subsequent_views(portrait_client, offline):
    with patch.object(tmdb, "download_textless_poster", return_value=False,
                      side_effect=OSError("offline") if offline else None) as fetch:
        for _ in range(2):
            assert portrait_client.get("/android/portrait/tt1").status_code == 204
        assert fetch.call_count == 1
        if offline:
            assert portrait_client.get("/android/portrait/tt2").status_code == 204
            assert fetch.call_count == 1
