"""Stage only the distribution TMDB token, using the desktop package writer."""
import ast
import os
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parent
SETTINGS = ROOT / "local.properties"


def local_builtin():
    """Optional path to a desktop distribution module. Never execute it."""
    if not SETTINGS.is_file():
        return ""
    for line in SETTINGS.read_text(encoding="utf-8").splitlines():
        key, _, value = line.partition("=")
        if key.strip() != "moviedb.tmdbBuiltinModule":
            continue
        try:
            # Android properties escape the drive separator in Windows paths.
            path = value.strip().replace(r"\:", ":").replace("\\\\", "\\")
            module = ast.parse(Path(path).read_text(encoding="utf-8-sig"))
        except (OSError, SyntaxError, ValueError):
            raise SystemExit("无法读取指定的桌面内置 TMDB 模块。") from None
        for node in module.body:
            if (isinstance(node, ast.Assign) and len(node.targets) == 1
                    and isinstance(node.targets[0], ast.Name) and node.targets[0].id == "TOKEN"
                    and isinstance(node.value, ast.Constant) and isinstance(node.value.value, str)
                    and node.value.value.strip()):
                return node.value.value.strip()
        raise SystemExit("指定模块没有有效的 TOKEN 字符串。")
    return ""


def main(target):
    sys.path.insert(0, str(ROOT.parent / "packaging"))
    from build_windows import write_builtin_token

    (target / "connectors").mkdir(parents=True, exist_ok=True)
    if not os.environ.get("TMDB_BUILTIN_TOKEN", "").strip():
        os.environ["TMDB_BUILTIN_TOKEN"] = local_builtin()
    if not write_builtin_token(target):
        # Android extracts each update over the previous backend directory.
        # An explicit empty module also clears a previously bundled fallback.
        (target / "connectors/tmdb_builtin.py").write_text('TOKEN = ""\n', encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
