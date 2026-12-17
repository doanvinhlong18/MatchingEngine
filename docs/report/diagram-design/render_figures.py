"""Use the skill's exporters with the Chrome browser already provisioned on this host."""
from pathlib import Path
import importlib.util
import json
import sys

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parents[2]
SKILL = Path(r"C:\Users\Admin\.codex\plugins\cache\diagram-design\diagram-design\2.6.259\skills\diagram-design")
sys.path.insert(0, str(REPO / "target/diagram-design-deps"))
from playwright.sync_api import BrowserType

# Host Chrome is already installed; do not download another browser. The skill's
# exporter still owns navigation, font readiness, static framing and SVG capture.
original_launch = BrowserType.launch


def host_launch(self, *args, **kwargs):
    kwargs.setdefault("channel", "chrome")
    return original_launch(self, *args, **kwargs)


BrowserType.launch = host_launch
spec = importlib.util.spec_from_file_location("diagram_design_export_png", SKILL / "scripts/export_png.py")
png = importlib.util.module_from_spec(spec)
spec.loader.exec_module(png)
preview = REPO / "target/diagram-design-review"
preview.mkdir(exist_ok=True)
mode = sys.argv[1] if len(sys.argv) > 1 else "preview"
for item in json.loads((ROOT / "manifest.json").read_text(encoding="utf-8"))["figures"]:
    slug = item["slug"]
    destination = preview / f"{slug}.png" if mode == "preview" else ROOT / f"{slug}.png"
    png.rasterize(ROOT / f"{slug}.html", destination, 1 if mode == "preview" else 3)
    print(f"{mode}: {slug}", flush=True)
