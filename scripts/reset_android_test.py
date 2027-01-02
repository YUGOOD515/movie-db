"""清除指定设备上「MovieDB 测试」的全部应用数据，重新打开首次配置页。"""

import argparse
import os
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "io.moviedb.standalone.librarytest"
ACTIVITY = f"{PACKAGE}/io.moviedb.standalone.MainActivity"


def reset_test_app(serial: str) -> None:
    sdk = Path(os.environ.get("ANDROID_HOME") or ROOT / ".cache/android/sdk")
    adb = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")

    def shell(*args: str) -> str:
        return subprocess.check_output(
            [adb, "-s", serial, "shell", *args], encoding="utf-8"
        ).strip()

    user = shell("am", "get-current-user")
    if not user.isdecimal() or not shell("pm", "path", "--user", user, PACKAGE).startswith("package:"):
        raise RuntimeError("当前用户未安装独立的 MovieDB 测试版")
    if shell("pm", "clear", "--user", user, PACKAGE) != "Success":
        raise RuntimeError("未能确认测试版数据已清除")
    print("已清除 MovieDB 测试的全部应用数据。")
    if "Status: ok" not in shell("am", "start", "-W", "--user", user, "-n", ACTIVITY):
        raise RuntimeError("启动失败，请手动打开 MovieDB 测试")
    print("已重新启动 MovieDB 测试。")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="adb devices 显示的目标设备序列号")
    args = parser.parse_args()
    try:
        reset_test_app(args.serial)
    except (OSError, subprocess.CalledProcessError, RuntimeError) as error:
        raise SystemExit(f"请检查目标设备、测试版安装及 ADB。{error}") from error
