"""Build a small libavformat binding using the very same shared objects as libmpv."""
import hashlib
from pathlib import Path
import platform
import subprocess
import sys
import tarfile
import urllib.request
import zipfile

SHA256 = "8c3850283eb25fa026482078a04051e0be17347b09ef81a0849bec15a96e002e"
work, ndk, aar = map(Path, sys.argv[1:])
work.mkdir(parents=True, exist_ok=True)
archive = work / "ffmpeg-9.0.2.tar.xz"
if not archive.exists():
    urllib.request.urlretrieve("https://ffmpeg.org/releases/" + archive.name, archive)
if hashlib.sha256(archive.read_bytes()).hexdigest() != SHA256:
    raise ValueError(f"FFmpeg 校验失败，请重新下载 {archive}")
headers = work / "ffmpeg-9.0.2"
with tarfile.open(archive) as package:
    for item in package:
        if item.isfile() and item.name.endswith(".h"):
            package.extract(item, work, filter="data")
# Both supported ABIs are little-endian and support fast unaligned accesses.
(headers / "libavutil/avconfig.h").write_text(
    "#define AV_HAVE_BIGENDIAN 0\n#define AV_HAVE_FAST_UNALIGNED 1\n", encoding="ascii", newline="\n"
)
host = {"Darwin": "darwin", "Windows": "windows", "Linux": "linux"}[platform.system()]
clang = ndk / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin/clang"
with zipfile.ZipFile(aar) as bundle:
    for abi, arch in (("x86_64", "x86_64"), ("arm64-v8a", "aarch64")):
        libs = work / "jni" / abi
        for lib in ("avformat", "avcodec", "avutil"):
            bundle.extract(f"jni/{abi}/lib{lib}.so", work)
        out = work.parent / "generated/native" / abi
        out.mkdir(parents=True, exist_ok=True)
        subprocess.run([
            clang, f"--target={arch}-linux-android28", "-shared", "-fPIC", "-O2", "-Wall",
            "-Wl,-z,max-page-size=16384", "-Wl,--no-undefined", "-I", headers,
            Path(__file__).with_name("probe.c"), "-L", libs, "-lavformat", "-lavcodec", "-lavutil",
            "-o", out / "libmovieprobe.so",
        ], check=True)
