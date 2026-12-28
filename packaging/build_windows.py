"""组装 Windows 安装包：嵌入式 Python + 依赖 + ffprobe + mpv + 应用代码，再用 NSIS 打包。

界面用系统自带的 WebView2 显示（pywebview），不附带浏览器内核；依赖里用不到的部分由 slim.py 删除。
启动程序 runtime/python/MovieDB.exe 是 pythonw.exe 的副本，换上 MovieDB 的图标与名称（有 rcedit 时），
任务栏、任务管理器与“打开方式”里显示为 MovieDB 而不是 Python。

    uv run python packaging/build_windows.py              # 输出到 dist/
    uv run python packaging/build_windows.py --no-ffprobe # 不内置 ffprobe
    uv run python packaging/build_windows.py --ffprobe-dir <目录>
        # 使用 packaging/build_ffprobe.sh 编译的精简版 ffprobe（单文件约 8 MB，CI 默认）；
        # 不指定时下载 BtbN 的完整 LGPL 版（约 160 MB）
    uv run python packaging/build_windows.py --no-mpv     # 不内置 mpv
    uv run python packaging/build_windows.py --mpv-zip <路径>
        # 使用本地已下载的官方 mpv 发布包（CI 缓存或离线组装时使用）

Windows 与 Linux 上都能组装（依赖按 Windows 平台下载二进制 wheel）；有 makensis 时生成
MovieDB-Setup-<版本>.exe，否则只生成免安装的 zip。下载的文件缓存在 .cache/packaging/。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import ssl
import subprocess
import sys
import tomllib
import urllib.request
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from slim import slim_site_packages  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
PYTHON_VERSION = os.environ.get("MOVIEDB_PYTHON_VERSION", "3.13.16")
PYTHON_URL = f"https://www.python.org/ftp/python/{PYTHON_VERSION}/python-{PYTHON_VERSION}-embed-amd64.zip"
FFMPEG_RELEASE = "https://api.github.com/repos/BtbN/FFmpeg-Builds/releases/latest"
FFMPEG_FALLBACK = ("https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/"
                   "ffmpeg-n8.1-latest-win64-lgpl-shared-8.1.zip")
# 只取 ffprobe 及其依赖的动态库；LGPL 版本可随软件分发。
FFPROBE_FILES = re.compile(r"(ffprobe\.exe|(avcodec|avdevice|avfilter|avformat|avutil|swresample|swscale)-\d+\.dll)$", re.I)
MPV_VERSION = "0.42.0"
MPV_RELEASE = f"https://github.com/mpv-player/mpv/releases/download/v{MPV_VERSION}/"
MPV_WINDOWS_URL = MPV_RELEASE + f"mpv-v{MPV_VERSION}-x86_64-pc-windows-msvc.zip"
MPV_WINDOWS_SHA256 = "8dd69cbab079086765fa5d873c09513b2834b85d146c1301718a757e8c0595ef"
MPV_WINDOWS_FILES = ("mpv.exe", "vulkan-1.dll")
MPV_ASSETS = ROOT / "packaging" / "mpv"
# 仅桌面版需要：托盘图标、原生窗口（pywebview 使用系统自带的 WebView2 / WKWebView，不附带浏览器内核）
EXTRA_PACKAGES = ["pystray==0.19.5", "pywebview==6.2.1"]
SOURCE_ONLY = ["proxy_tools"]  # pywebview 的依赖，只发布了源码包（纯 Python）
RCEDIT_URL = "https://github.com/electron/rcedit/releases/download/v2.0.0/rcedit-x64.exe"
# 不随安装包分发的仓库内容：开发资料、测试、Android 工程与非运行时脚本（仅保留 scripts/publish_snapshot.py）。
EXCLUDED = (
    "android/", "cloud/", "docs/", "packaging/", "prompts/", "tests/",
    ".claude/", ".github/", ".planning/",
    "scripts/benchmark_stream_buffer.py", "scripts/build_icons.py",
    "scripts/capture_breaking_bad.py", "scripts/check_env.py",
    "scripts/evaluate_recognition.py", "scripts/local_test_api.py",
    "scripts/run_fresh.py", "scripts/task_center_demo.py",
    "AGENTS.md", "CHANGELOG.md", "README.md", "README.zh-CN.md",
    ".gitignore", ".python-version", "uv.lock",
)


def log(message: str) -> None:
    print(message, flush=True)


def _tls_context() -> ssl.SSLContext | None:
    """python.org 的 macOS 版 Python 默认没有根证书，有 certifi（requests 的依赖）时用它。"""
    try:
        import certifi
    except ImportError:
        return None
    return ssl.create_default_context(cafile=certifi.where())


def urlopen(request, timeout: int):
    return urllib.request.urlopen(request, timeout=timeout, context=_tls_context())


def download(url: str, target: Path) -> Path:
    if target.exists() and target.stat().st_size > 0:
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    log(f"下载 {url}")
    request = urllib.request.Request(url, headers={"User-Agent": "moviedb-packager"})
    temporary = target.with_suffix(target.suffix + ".part")
    with urlopen(request, timeout=120) as response, temporary.open("wb") as file:
        shutil.copyfileobj(response, file, 1024 * 1024)
    temporary.replace(target)
    return target


def ffmpeg_url() -> str:
    """BtbN 每日构建的最新 LGPL 共享库版本；查询失败时用固定地址。"""
    if os.environ.get("MOVIEDB_FFMPEG_URL"):
        return os.environ["MOVIEDB_FFMPEG_URL"]
    headers = {"User-Agent": "moviedb-packager", "Accept": "application/vnd.github+json"}
    if os.environ.get("GITHUB_TOKEN"):
        headers["Authorization"] = f"Bearer {os.environ['GITHUB_TOKEN']}"
    try:
        with urlopen(urllib.request.Request(FFMPEG_RELEASE, headers=headers), timeout=30) as response:
            assets = json.load(response).get("assets", [])
    except (OSError, ValueError):
        return FFMPEG_FALLBACK
    pattern = re.compile(r"ffmpeg-n(\d+)\.(\d+)-latest-win64-lgpl-shared-[\d.]+\.zip$")
    releases = [(tuple(map(int, match.groups())), asset["browser_download_url"])
                for asset in assets if (match := pattern.search(asset.get("name", "")))]
    return max(releases)[1] if releases else FFMPEG_FALLBACK


def project_version() -> str:
    return tomllib.loads((ROOT / "pyproject.toml").read_text(encoding="utf-8"))["project"]["version"]


def uv() -> str:
    found = shutil.which("uv") or str(Path(sys.executable).parent / ("uv.exe" if os.name == "nt" else "uv"))
    if not Path(found).exists() and not shutil.which(found):
        sys.exit("需要 uv：https://docs.astral.sh/uv/")
    return found


def install_python(target: Path, cache: Path) -> None:
    archive = download(PYTHON_URL, cache / f"python-{PYTHON_VERSION}-embed-amd64.zip")
    with zipfile.ZipFile(archive) as bundle:
        bundle.extractall(target)
    tag = "".join(PYTHON_VERSION.split(".")[:2])
    # 嵌入版默认不读 site-packages；._pth 指定模块搜索路径（相对 python.exe 所在目录）。
    (target / f"python{tag}._pth").write_text(
        f"python{tag}.zip\n.\nLib\\site-packages\n..\\..\\app\nimport site\n", encoding="utf-8")
    (target / "python.cat").unlink(missing_ok=True)  # 安装程序用的签名目录，运行时用不到


def make_launcher(python: Path, icon: Path, version: str, cache: Path) -> bool:
    """MovieDB.exe：pythonw.exe 的副本（同样读取 python3xx._pth），换上 MovieDB 的图标与版本信息。

    只能在 Windows 上改资源（rcedit）；改不了时仍复制，任务栏图标由窗口自己设置。返回是否改好了资源。
    """
    launcher = python / "MovieDB.exe"
    shutil.copy2(python / "pythonw.exe", launcher)
    if os.name != "nt":
        return False
    try:
        rcedit = download(os.environ.get("MOVIEDB_RCEDIT_URL", RCEDIT_URL), cache / "rcedit-x64.exe")
        subprocess.run([str(rcedit), str(launcher), "--set-icon", str(icon),
                        "--set-version-string", "FileDescription", "MovieDB",
                        "--set-version-string", "ProductName", "MovieDB",
                        "--set-version-string", "CompanyName", "YUGOOD515",
                        "--set-version-string", "InternalName", "MovieDB",
                        "--set-version-string", "OriginalFilename", "MovieDB.exe",
                        "--set-file-version", version, "--set-product-version", version],
                       check=True, capture_output=True)
        return True
    except (OSError, subprocess.CalledProcessError) as error:
        log(f"没能修改 MovieDB.exe 的图标（{error}），沿用 Python 的图标")
        return False


def install_packages(target: Path, cache: Path) -> None:
    requirements = cache / "requirements-windows.txt"
    exported = subprocess.run([uv(), "export", "--frozen", "--no-dev", "--no-hashes", "--no-emit-project",
                               "--no-header", "--no-annotate"], cwd=ROOT, check=True, capture_output=True,
                              text=True).stdout
    requirements.write_text(exported + "\n".join(EXTRA_PACKAGES) + "\n", encoding="utf-8")
    log("安装 Windows 依赖")
    subprocess.run([uv(), "pip", "install", "--quiet", "-r", str(requirements), "--target", str(target),
                    "--python-platform", "x86_64-pc-windows-msvc", "--python-version",
                    ".".join(PYTHON_VERSION.split(".")[:2]), *binary_only(), "--no-compile"],
                   cwd=ROOT, check=True)
    for path in list(target.rglob("__pycache__")):
        shutil.rmtree(path, ignore_errors=True)
    log(f"删去用不到的依赖部分，节省 {megabytes(slim_site_packages(target, 'windows', 'x64'))}")


def binary_only() -> list[str]:
    """只装预编译的 wheel（跨平台组装需要），只有源码包的纯 Python 依赖例外。"""
    return ["--only-binary", ":all:", *(arg for name in SOURCE_ONLY for arg in ("--no-binary", name))]


def install_slim_ffprobe(target: Path, source: Path) -> str:
    """复制精简版 ffprobe（静态单文件）及其许可证与编译说明。"""
    if not (source / "ffprobe.exe").is_file():
        sys.exit(f"{source} 中没有 ffprobe.exe")
    target.mkdir(parents=True, exist_ok=True)
    for name in ("ffprobe.exe", "LICENSE.txt", "SOURCE.txt"):
        if (source / name).is_file():
            shutil.copy2(source / name, target / name)
    first = ((source / "SOURCE.txt").read_text(encoding="utf-8").splitlines() or ["精简版"])[0] \
        if (source / "SOURCE.txt").is_file() else "精简版"
    match = re.search(r"FFmpeg ([0-9][0-9.]*)", first)
    return f"精简版 {match.group(1) if match else ''}".strip()


def install_ffprobe(target: Path, cache: Path) -> str:
    url = ffmpeg_url()
    archive = download(url, cache / Path(url).name)
    target.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive) as bundle:
        for member in bundle.namelist():
            name = member.rsplit("/", 1)[-1]
            if FFPROBE_FILES.search(name) or name == "LICENSE.txt":
                (target / name).write_bytes(bundle.read(member))
    if not (target / "ffprobe.exe").exists():
        sys.exit(f"{archive.name} 中没有 ffprobe.exe")
    (target / "SOURCE.txt").write_text(
        f"ffprobe 来自 FFmpeg（LGPL 2.1+）：{url}\n源码：https://github.com/FFmpeg/FFmpeg\n", encoding="utf-8")
    return Path(url).name


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for chunk in iter(lambda: file.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def verify_sha256(path: Path, expected: str, *, remove_on_mismatch: bool) -> str:
    actual = sha256_of(path)
    if actual != expected.lower():
        if remove_on_mismatch:
            path.unlink(missing_ok=True)
        sys.exit(f"{path.name} 校验失败：期望 {expected}，实际 {actual}")
    return actual


def write_mpv_extras(target: Path, source: str, sha256: str) -> None:
    """写入 MovieDB 自带的 mpv 配置、GPL 许可证、版权说明与来源信息。"""
    config = target / "config"
    config.mkdir(parents=True, exist_ok=True)
    shutil.copy2(MPV_ASSETS / "mpv.conf", config / "mpv.conf")
    for name in ("LICENSE.GPL", "Copyright"):
        shutil.copy2(MPV_ASSETS / name, target / name)
    (target / "SOURCE.txt").write_text(
        f"mpv {MPV_VERSION}（GPLv2+，见 LICENSE.GPL 与 Copyright）\n"
        f"下载：{source}\n"
        f"SHA-256：{sha256}\n"
        f"源码：https://github.com/mpv-player/mpv/tree/v{MPV_VERSION}\n",
        encoding="utf-8",
    )


def install_mpv(target: Path, cache: Path, archive: Path | None = None) -> str:
    if archive is None:
        zip_path = download(MPV_WINDOWS_URL, cache / Path(MPV_WINDOWS_URL).name)
        source = MPV_WINDOWS_URL
    else:
        if not archive.is_file():
            sys.exit(f"找不到 mpv 压缩包：{archive}")
        zip_path = archive
        source = archive.name
    sha256 = verify_sha256(zip_path, MPV_WINDOWS_SHA256, remove_on_mismatch=archive is None)
    with zipfile.ZipFile(zip_path) as bundle:
        names = set(bundle.namelist())
        missing = [name for name in MPV_WINDOWS_FILES if name not in names]
        if missing:
            sys.exit(f"{zip_path.name} 中缺少文件：{', '.join(missing)}")
        target.mkdir(parents=True, exist_ok=True)
        for name in MPV_WINDOWS_FILES:
            with bundle.open(name) as src, (target / name).open("wb") as dst:
                shutil.copyfileobj(src, dst, 1024 * 1024)
    write_mpv_extras(target, source, sha256)
    return MPV_VERSION


def tracked_files() -> list[str]:
    try:
        output = subprocess.run(["git", "ls-files", "-z"], cwd=ROOT, check=True, capture_output=True).stdout
        files = [name for name in output.decode("utf-8").split("\0") if name]
    except (OSError, subprocess.CalledProcessError):
        sys.exit("需要在 Git 仓库中运行（只打包已纳入版本管理的文件，避免带上本机数据）。")
    return [name for name in files if not name.startswith(EXCLUDED) and (ROOT / name).is_file()]


def copy_app(target: Path) -> int:
    count = 0
    for name in tracked_files():
        destination = target / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT / name, destination)
        count += 1
    count += write_builtin_token(target)
    return count


def write_builtin_token(target: Path) -> int:
    """CI 从仓库 Secret 传入 TMDB_BUILTIN_TOKEN 时写入内置密钥（该文件不进 git，见 connectors/tmdb.py）。"""
    token = os.environ.get("TMDB_BUILTIN_TOKEN", "").strip()
    if not token:
        log("未设置 TMDB_BUILTIN_TOKEN：安装包不含内置 TMDB 密钥，首次使用需要填写自己的。")
        return 0
    path = target / "connectors" / "tmdb_builtin.py"
    path.write_text(f'"""构建时由 CI 写入的 TMDB 内置密钥。"""\n\nTOKEN = {token!r}\n', encoding="utf-8")
    log("已写入内置 TMDB 密钥。")
    return 1


def write_icon(path: Path) -> None:
    sys.path.insert(0, str(ROOT))
    from desktop import make_icon

    make_icon(256).save(path, sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])


def write_uninstall_list(app: Path, target: Path) -> Path:
    """卸载时“保留数据”用的清单：逐个删除安装进来的程序文件，再由深到浅删除空目录。"""
    files = sorted(path.relative_to(app) for path in app.rglob("*") if path.is_file())
    folders = sorted({parent for path in files for parent in path.parents if parent != Path(".")},
                     key=lambda path: len(path.parts), reverse=True)
    lines = [f'Delete "$INSTDIR\\app\\{path}"' for path in map(_windows, files)]
    for folder in map(_windows, folders):  # 运行时生成的 __pycache__ 也属于程序文件
        lines += [f'RMDir /r "$INSTDIR\\app\\{folder}\\__pycache__"', f'RMDir "$INSTDIR\\app\\{folder}"']
    lines += ['RMDir /r "$INSTDIR\\app\\__pycache__"', 'RMDir "$INSTDIR\\app"']
    target.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return target


def _windows(path: Path) -> str:
    return str(path).replace("/", "\\")


def folder_size(path: Path) -> int:
    return sum(file.stat().st_size for file in path.rglob("*") if file.is_file())


def megabytes(size: int) -> str:
    return f"{size / 1024 / 1024:.1f} MB"


def main() -> int:
    for stream in (sys.stdout, sys.stderr):  # Windows 控制台重定向时默认不是 UTF-8
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--out", type=Path, default=ROOT / "dist")
    parser.add_argument("--cache", type=Path, default=ROOT / ".cache" / "packaging")
    parser.add_argument("--no-ffprobe", action="store_true", help="不内置 ffprobe")
    parser.add_argument("--ffprobe-dir", type=Path, help="使用 build_ffprobe.sh 编译的精简版 ffprobe 所在目录")
    mpv_group = parser.add_mutually_exclusive_group()
    mpv_group.add_argument("--no-mpv", action="store_true", help="不内置 mpv")
    mpv_group.add_argument("--mpv-zip", type=Path, help="使用本地的官方 mpv 发布包（CI 缓存或离线时使用）")
    parser.add_argument("--zip", action="store_true", help="同时生成免安装 zip（没有 makensis 时总会生成）")
    args = parser.parse_args()

    version = project_version()
    stage = args.out / "MovieDB"
    shutil.rmtree(stage, ignore_errors=True)
    stage.mkdir(parents=True)
    cache = args.cache.resolve()

    install_python(stage / "runtime" / "python", cache)
    install_packages(stage / "runtime" / "python" / "Lib" / "site-packages", cache)
    if args.no_ffprobe:
        ffmpeg = None
    elif args.ffprobe_dir:
        ffmpeg = install_slim_ffprobe(stage / "runtime" / "ffmpeg", args.ffprobe_dir.resolve())
    else:
        ffmpeg = install_ffprobe(stage / "runtime" / "ffmpeg", cache)
    mpv = None if args.no_mpv else install_mpv(
        stage / "runtime" / "mpv", cache, args.mpv_zip.resolve() if args.mpv_zip else None)
    count = copy_app(stage / "app")
    write_icon(stage / "moviedb.ico")
    branded = make_launcher(stage / "runtime" / "python", stage / "moviedb.ico", version, cache)
    (stage / "MovieDB.cmd").write_text(  # 免安装版的启动方式；安装版使用开始菜单快捷方式
        '@echo off\r\nstart "" "%~dp0runtime\\python\\MovieDB.exe" "%~dp0app\\desktop.py"\r\n', encoding="utf-8")
    (stage / "VERSION.txt").write_text(
        f"MovieDB {version}\nPython {PYTHON_VERSION}\nffprobe {ffmpeg or '未内置'}\nmpv {mpv or '未内置'}\n",
        encoding="utf-8")

    parts = {name: folder_size(stage / name) for name in ("runtime/python", "runtime/ffmpeg", "runtime/mpv", "app")}
    log(f"MovieDB.exe {'已换上 MovieDB 图标' if branded else '沿用 Python 图标'}")
    log(f"应用文件 {count} 个；Python 与依赖 {megabytes(parts['runtime/python'])}，"
        f"ffprobe {megabytes(parts['runtime/ffmpeg']) if ffmpeg else '未内置'}，"
        f"mpv {megabytes(parts['runtime/mpv']) if mpv else '未内置'}，应用 {megabytes(parts['app'])}，"
        f"合计 {megabytes(folder_size(stage))}")

    outputs = []
    makensis = shutil.which("makensis") or next(
        (str(path) for path in (Path(os.environ.get("ProgramFiles(x86)", "C:/Program Files (x86)")) / "NSIS" / "makensis.exe",
                                Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "NSIS" / "makensis.exe")
         if path.exists()), None)
    if makensis:
        installer = args.out / f"MovieDB-Setup-{version}.exe"
        filelist = write_uninstall_list(stage / "app", args.out / "uninstall_files.nsh")
        subprocess.run([makensis, "-V2", "-INPUTCHARSET", "UTF8", f"-DVERSION={version}", f"-DSTAGE={stage.resolve()}",
                        f"-DOUTFILE={installer.resolve()}", f"-DFILELIST={filelist.resolve()}",
                        *([] if ffmpeg else ["-DNO_FFPROBE"]),
                        *([] if mpv else ["-DNO_MPV"]),
                        str(ROOT / "packaging" / "moviedb.nsi")], check=True)
        outputs.append(installer)
    if args.zip or not makensis:
        # 免安装版把数据留在自己的文件夹里（见 services/paths.py），安装版不带这个标记
        (stage / "portable").write_text("有这个文件时，MovieDB 把媒体库与配置保存在本文件夹的 app\\ 中。\n",
                                        encoding="utf-8")
        archive = args.out / f"MovieDB-{version}-portable"
        outputs.append(Path(shutil.make_archive(str(archive), "zip", args.out, "MovieDB")))
        (stage / "portable").unlink()
    for output in outputs:
        log(f"输出 {output}（{megabytes(output.stat().st_size)}）")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as file:
            file.write("### MovieDB Windows 安装包\n\n| 文件 | 大小 |\n|---|---|\n")
            file.writelines(f"| {output.name} | {megabytes(output.stat().st_size)} |\n" for output in outputs)
            file.write(f"| 安装后占用 | {megabytes(folder_size(stage))} |\n")
            file.write(f"| 其中 Python 与依赖 | {megabytes(parts['runtime/python'])} |\n")
            if mpv:
                file.write(f"| 其中 mpv | {megabytes(parts['runtime/mpv'])} |\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
