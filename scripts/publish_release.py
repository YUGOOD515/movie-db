"""先发布 Windows 与 Android，再为同一提交补齐 macOS 安装包。"""

import argparse
import json
import os
import subprocess
import tomllib
from pathlib import Path


def publish(stage, version, sha):
    tag = f"v{version}"
    names = {
        "primary": [
            f"MovieDB-Setup-{version}.exe",
            f"MovieDB-{version}-portable.zip",
            f"MovieDB-{version}-Android-arm64-v8a.apk",
            f"MovieDB-{version}-Android-x86_64.apk",
        ],
        "macos": [f"MovieDB-{version}-macOS-{arch}.dmg" for arch in ("arm64", "x86_64")],
    }[stage]
    files = [Path("dist") / name for name in names]
    for path in files:
        if not path.is_file() or not path.stat().st_size:
            raise SystemExit(f"安装包缺失或为空：{path}")

    # 远端查询出错时直接失败，不能把网络故障当成“版本不存在”。
    ref = f"refs/tags/{tag}"
    refs = subprocess.check_output(["git", "ls-remote", "origin", ref, ref + "^{}"], text=True)
    if not refs:
        if stage != "primary":
            raise SystemExit(f"未找到主发布标签 {tag}")
        log = Path("CHANGELOG.md").read_text(encoding="utf-8")
        notes = log.partition(f"\n## {tag}\n")[2].partition("\n## ")[0].strip()
        if not notes:
            raise SystemExit(f"CHANGELOG.md 缺少 {tag} 发行说明")
        subprocess.run(
            ["gh", "release", "create", tag, *files, "--target", sha,
             "--title", f"MovieDB {tag}", "--notes-file", "-"],
            input=notes, encoding="utf-8", check=True,
        )
        return

    commits = {name: commit for commit, name in (line.split() for line in refs.splitlines())}
    if commits.get(ref + "^{}", commits[ref]) != sha:
        print(f"::notice::{tag} 属于另一个提交，仅保留本次构建产物。")
        return

    # 重试时可能已有部分文件。只补缺失项，永不覆盖已发布的同名安装包。
    release = json.loads(subprocess.check_output(
        ["gh", "release", "view", tag, "--json", "assets,isDraft"]
    ))
    if release["isDraft"]:
        raise SystemExit(f"{tag} 仍为草稿，请检查发布状态")
    uploaded = set()
    for asset in release["assets"]:
        if asset["name"] in names and asset["state"] != "uploaded":
            raise SystemExit(f"已有同名文件未上传完成，请检查：{asset['name']}")
        uploaded.add(asset["name"])
    missing = [path for path in files if path.name not in uploaded]
    if missing:
        subprocess.run(["gh", "release", "upload", tag, *missing], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", choices=("primary", "macos"))
    args = parser.parse_args()
    if os.environ.get("GITHUB_REF") != "refs/heads/main":
        raise SystemExit("仅允许从主干发布")
    version = tomllib.loads(Path("pyproject.toml").read_text(encoding="utf-8"))["project"]["version"]
    publish(args.stage, version, os.environ["GITHUB_SHA"])
