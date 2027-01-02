"""Exercise release creation and retries without writing to GitHub."""

import json
from pathlib import Path
from unittest.mock import Mock

import pytest

from scripts import publish_release


PRIMARY = [
    "MovieDB-Setup-1.2.3.exe", "MovieDB-1.2.3-portable.zip",
    "MovieDB-1.2.3-Android-arm64-v8a.apk", "MovieDB-1.2.3-Android-x86_64.apk",
]
MAC = ["MovieDB-1.2.3-macOS-arm64.dmg", "MovieDB-1.2.3-macOS-x86_64.dmg"]
REF = "abc123\trefs/tags/v1.2.3\n"


@pytest.fixture
def cli(tmp_path, monkeypatch):
    monkeypatch.chdir(tmp_path)
    Path("dist").mkdir()
    for name in PRIMARY + MAC:
        (Path("dist") / name).write_bytes(b"package")
    Path("CHANGELOG.md").write_text(
        "## 未发布\n\n## v1.2.3\n\n本次更新\n\n## v1.2.2\n旧版\n", encoding="utf-8"
    )
    cli = Mock()
    monkeypatch.setattr(publish_release, "subprocess", cli)
    return cli


def test_primary_uses_only_verified_platforms_and_current_notes(cli):
    cli.check_output.return_value = ""
    publish_release.publish("primary", "1.2.3", "abc123")
    cli.run.assert_called_once_with(
        ["gh", "release", "create", "v1.2.3", *(Path("dist") / name for name in PRIMARY),
         "--target", "abc123", "--title", "MovieDB v1.2.3", "--notes-file", "-"],
        input="本次更新", encoding="utf-8", check=True,
    )


@pytest.mark.parametrize("existing", [0, 1, 2])
def test_mac_retry_only_adds_missing_images(cli, existing):
    assets = [{"name": name, "state": "uploaded"} for name in PRIMARY + MAC[:existing]]
    cli.check_output.side_effect = [REF, json.dumps({"isDraft": False, "assets": assets})]
    publish_release.publish("macos", "1.2.3", "abc123")
    if existing == 2:
        cli.run.assert_not_called()
    else:
        cli.run.assert_called_once_with(
            ["gh", "release", "upload", "v1.2.3", *(Path("dist") / name for name in MAC[existing:])],
            check=True,
        )


@pytest.mark.parametrize("stage", ["primary", "macos"])
def test_build_from_another_commit_never_changes_a_release(cli, stage):
    cli.check_output.return_value = REF
    publish_release.publish(stage, "1.2.3", "def456")
    cli.run.assert_not_called()


def test_macos_cannot_create_a_release_or_publish_incomplete_artifacts(cli):
    cli.check_output.return_value = ""
    with pytest.raises(SystemExit, match="未找到主发布标签"):
        publish_release.publish("macos", "1.2.3", "abc123")
    (Path("dist") / MAC[0]).write_bytes(b"")
    with pytest.raises(SystemExit, match="安装包缺失或为空"):
        publish_release.publish("macos", "1.2.3", "abc123")
    cli.run.assert_not_called()


def test_incomplete_remote_upload_is_not_treated_as_success(cli):
    asset = {"name": MAC[0], "state": "starter"}
    cli.check_output.side_effect = [REF, json.dumps({"isDraft": False, "assets": [asset]})]
    with pytest.raises(SystemExit, match="同名文件未上传完成"):
        publish_release.publish("macos", "1.2.3", "abc123")
    cli.run.assert_not_called()
