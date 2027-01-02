"""Build the local Lucide subset: uv run python scripts/build_icons.py [--check]."""

from __future__ import annotations

import argparse
import base64
import hashlib
import io
from pathlib import Path
import tarfile
import urllib.request
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
VERSION = "1.63.0"
INTEGRITY = "rTBVdPw3vlBsjxfdqm5Tvaa0jI8TMlVAeGefHRIvzUBnEyUE866zSZN34FwpJkXiGN8ER+sy1JCB0XOBEe/QgA=="
# Include template icons, viewmodel values and every dynamic JavaScript state.
ICONS = tuple(sorted("""
activity arrow-down-wide-narrow arrow-left arrow-left-right arrow-right ban
bookmark chart-column check chevron-down chevron-left chevron-right chevron-up
circle-alert circle-check circle-help circle-play circle-x clapperboard clock
cloud-check cloud-off cloud-upload compass database download drama ellipsis
external-link eye eye-off file file-code file-video files film fingerprint folder folder-search
gauge hard-drive heart history hourglass image images inbox info key laugh layout-grid
library lightbulb link list-todo loader-circle maximize-2 menu message-square-quote monitor
moon music network palette pencil play plug plus radar refresh-cw rocket
rotate-cw search settings shield-check sliders-horizontal sparkles square-pen
star sun tag trash-2 triangle-alert tv type undo-2 upload user-round
user-round-check users volume wand-sparkles x zap
""".split()))

ANDROID_ICONS = frozenset("""
activity audio-lines bookmark captions chart-column check chevron-down chevron-left chevron-right
chevron-up circle-alert circle-check circle-play clock cloud-upload compass database download ellipsis external-link eye-off file-video-camera film folder folder-search hard-drive heart
hourglass image layout-grid library link list list-todo maximize-2 minimize-2 moon network palette pause pencil plus
picture-in-picture-2 play plug refresh-cw rotate-ccw rotate-cw rotate-cw-square
search settings sparkles star trash-2 triangle-alert tv undo-2 user-round x
""".split())
DRAWABLE = ROOT / "android/app/src/main/res/drawable"


def path_data(node: ET.Element) -> str:
    """Convert the basic shapes used by this Lucide subset to Android pathData."""
    tag = node.tag.split("}")[-1]
    if tag == "path":
        return node.attrib["d"]
    if tag == "line":
        return "M{x1} {y1}L{x2} {y2}".format(**node.attrib)
    if tag in ("circle", "ellipse"):
        x, y = float(node.attrib["cx"]), float(node.attrib["cy"])
        rx = float(node.get("r") or node.attrib["rx"])
        ry = float(node.get("r") or node.attrib["ry"])
        return (f"M{x-rx:g} {y:g}a{rx:g} {ry:g} 0 1 0 {2*rx:g} 0"
                f"a{rx:g} {ry:g} 0 1 0 {-2*rx:g} 0Z")
    if tag == "rect":
        x, y = float(node.attrib["x"]), float(node.attrib["y"])
        w, h = float(node.attrib["width"]), float(node.attrib["height"])
        r = float(node.attrib["rx"])
        if float(node.get("ry", r)) != r:
            raise ValueError("Unsupported elliptical rect corners")
        arc = f"a{r:g} {r:g} 0 0 1"
        return (f"M{x+r:g} {y:g}h{w-2*r:g}{arc} {r:g} {r:g}v{h-2*r:g}{arc} {-r:g} {r:g}"
                f"h{-w+2*r:g}{arc} {-r:g} {-r:g}v{-h+2*r:g}{arc} {r:g} {-r:g}Z")
    raise ValueError(f"Unsupported Lucide element: {tag}")


def android_vector(name: str, svg: ET.Element) -> bytes:
    if svg.get("viewBox") != "0 0 24 24":
        raise ValueError(f"Unexpected viewport: {name}")
    lines = [
        f'<!-- Lucide {VERSION} · {name} · scripts/build_icons.py · static/vendor/lucide/LICENSE -->',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        '    android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">',
    ]
    for node in svg:
        if "transform" in node.attrib:
            raise ValueError(f"Unexpected transform: {name}")
        if name in ("play", "pause"):
            style = 'android:fillColor="#111111"'
        else:
            style = ('android:strokeColor="#ffffff" android:strokeWidth="2" '
                     'android:strokeLineCap="round" android:strokeLineJoin="round"')
            if node.get("fill") == "currentColor":
                style += ' android:fillColor="#ffffff"'
        lines.append(f'    <path {style}\n        android:pathData="{path_data(node)}" />')
    return ("\n".join(lines) + "\n</vector>\n").encode()


def build(archive: bytes) -> dict[Path, bytes]:
    if base64.b64encode(hashlib.sha512(archive).digest()).decode() != INTEGRITY:
        raise ValueError("Lucide package integrity does not match the pinned release")
    symbols = []
    outputs = {}
    with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as package:
        for name in sorted(set(ICONS) | ANDROID_ICONS):
            svg = ET.fromstring(package.extractfile(f"package/icons/{name}.svg").read())
            if name in ANDROID_ICONS:
                outputs[DRAWABLE / f"lucide_{name.replace('-', '_')}.xml"] = android_vector(name, svg)
            if name not in ICONS:
                continue
            symbol = ET.Element("symbol", id=name, viewBox=svg.attrib["viewBox"])
            for child in svg:
                for node in child.iter():
                    node.tag = node.tag.removeprefix("{http://www.w3.org/2000/svg}")
                    node.tail = None
                symbol.append(child)
            symbols.append(ET.tostring(symbol, encoding="unicode"))
        license_text = package.extractfile("package/LICENSE").read().decode("utf-8")
    sprite = (f'<!-- lucide-static {VERSION}; generated by scripts/build_icons.py; see LICENSE. -->\n'
              '<svg xmlns="http://www.w3.org/2000/svg">\n' + "\n".join(symbols) + "\n</svg>\n")
    vendor = ROOT / "static/vendor/lucide"
    outputs[vendor / "sprite.svg"] = sprite.encode()
    outputs[vendor / "LICENSE"] = license_text.replace("\r\n", "\n").encode()
    return outputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Verify generated files without changing them")
    args = parser.parse_args()
    cache = ROOT / ".cache" / "icons" / f"lucide-static-{VERSION}.tgz"
    if not cache.is_file():
        url = f"https://registry.npmjs.org/lucide-static/-/lucide-static-{VERSION}.tgz"
        with urllib.request.urlopen(url, timeout=60) as response:
            archive = response.read()
        # Verify before retaining the download.
        outputs = build(archive)
        cache.parent.mkdir(parents=True, exist_ok=True)
        cache.write_bytes(archive)
    else:
        outputs = build(cache.read_bytes())
    for path, data in outputs.items():
        if args.check:
            if not path.is_file() or path.read_bytes() != data:
                raise SystemExit(f"Outdated: {path.relative_to(ROOT)}; run scripts/build_icons.py")
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
    print(f"Lucide {VERSION}: {len(ICONS)} web, {len(ANDROID_ICONS)} Android; "
          + ("verified" if args.check else "generated"))


if __name__ == "__main__":
    main()
