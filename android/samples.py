"""Generate reproducible, non-personal test signals for the smoke APK only."""
from pathlib import Path
import subprocess
import sys

out = Path(sys.argv[1])
out.mkdir(exist_ok=True, parents=True)
for width, seconds in [(1920, 150), (3840, 24)]:
    height = width * 9 // 16
    source = "testsrc2=size=1920x1080" if height == 2160 else "testsrc=size=640x360"
    rate = (["-b:v", "19M", "-maxrate", "24M", "-bufsize", "38M"]
            if height == 2160 else ["-crf", "24"])
    subprocess.run([
        "ffmpeg", "-loglevel", "error", "-nostdin", "-y",
        "-f", "lavfi", "-i", f"{source}:rate=24:duration={seconds}",
        "-f", "lavfi", "-i", f"sine=frequency=440:sample_rate=48000:duration={seconds}",
        "-map", "0:v", "-map", "1:a", "-map", "1:a",
        "-metadata:s:a:0", "title=测试音轨 A", "-metadata:s:a:1", "title=测试音轨 B",
        "-vf", f"scale={width}:{height},format=yuv420p10le",
        "-c:v", "libx265", "-preset", "ultrafast", *rate,
        "-x265-params", "log-level=error:pools=6:keyint=48:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc",
        "-af", "volume=0.08", "-c:a", "eac3", "-ac", "6", "-b:a", "384k",
        "-c:a:1", "aac", "-ac:a:1", "2", "-b:a:1", "128k",
        out / f"Test-{height}p.mkv",
    ], check=True)
    transfer = subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
        "stream=color_transfer", "-of", "csv=p=0", out / f"Test-{height}p.mkv",
    ], text=True).strip()
    if transfer != "smpte2084":
        raise RuntimeError(f"缺少 PQ 标记，ffprobe 读到 {transfer}")
