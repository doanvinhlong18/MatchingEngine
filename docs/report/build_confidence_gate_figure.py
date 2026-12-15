"""Build the thesis routing figure; measurements and the checkpoint are untouched."""
from pathlib import Path
import sys

sys.path.insert(0, r"D:\Work\MaterialGoodsMatchingInference\reports\visual-report-20261215\.packages")
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib import font_manager
from matplotlib.patches import Rectangle, FancyBboxPatch, FancyArrowPatch, Polygon

ROOT = Path(__file__).parent / "figures"
ROOT.mkdir(parents=True, exist_ok=True)
for filename in ("times.ttf", "timesbd.ttf", "timesi.ttf"):
    font_manager.fontManager.addfont(str(Path(r"C:\Windows\Fonts") / filename))
plt.rcParams.update({"font.family": "Times New Roman", "svg.fonttype": "none", "savefig.facecolor": "white"})
fig, ax = plt.subplots(figsize=(6.45, 6.0))
ax.set(xlim=(0, 100), ylim=(0, 100))
ax.axis("off")
fig.subplots_adjust(left=.018, right=.982, bottom=.018, top=.982)
LINE, INK, ACCENT = "#3C4A57", "#202830", "#E4EBF1"


def node(x, y, w, h, text, kind="process", accent=False, fs=11.4):
    if kind == "decision":
        patch = Polygon([(x, y+h/2), (x+w/2, y), (x, y-h/2), (x-w/2, y)], closed=True)
    elif kind == "io":
        patch = Polygon([(x-w/2+2, y+h/2), (x+w/2, y+h/2), (x+w/2-2, y-h/2), (x-w/2, y-h/2)], closed=True)
    elif kind == "terminal":
        patch = FancyBboxPatch((x-w/2, y-h/2), w, h, boxstyle="round,pad=0,rounding_size=3")
    else:
        patch = Rectangle((x-w/2, y-h/2), w, h)
    patch.set(facecolor=ACCENT if accent else "white", edgecolor=LINE, linewidth=1.05, zorder=3)
    ax.add_patch(patch)
    ax.text(x, y, text, ha="center", va="center", fontsize=fs, color=INK, linespacing=1.15, zorder=5)


def edge(points, label=None, at=None):
    for a, b in zip(points[:-2], points[1:-1]):
        ax.plot([a[0], b[0]], [a[1], b[1]], color=LINE, lw=1.05, zorder=1)
    ax.add_patch(FancyArrowPatch(points[-2], points[-1], arrowstyle="-|>", mutation_scale=10, lw=1.05, color=LINE, zorder=1))
    if label:
        ax.text(*at, label, ha="center", va="center", fontsize=10.3, color=INK,
                bbox=dict(facecolor="white", edgecolor="none", pad=1.5), zorder=6)


node(50, 94, 49, 8, "Chuẩn hóa, BM25 + E5\nRRF và kiểm tra thuộc tính → Top-5")
node(50, 79, 40, 16, "Đủ 5 ứng viên?", "decision")
edge([(50, 90), (50, 87)])
node(50, 62.5, 49, 9, "ConfidenceGate\nSoftmax (T = 0,05) và entropy H", accent=True)
edge([(50, 71), (50, 67)], "Có", (55, 69))
node(50, 45, 48, 20, "Exact hợp lệ\nhoặc H ≤ 0,74?", "decision", accent=True)
edge([(50, 58), (50, 55)])
node(20, 27, 32, 10, "Giữ baseline")
edge([(30, 79), (2, 79), (2, 11.5), (5, 11.5)], "Không", (15, 81.5))
edge([(26, 45), (20, 45), (20, 32)], "Có", (16, 39))
node(80, 27, 32, 10, "mmBERT 1:5\nChọn mã hoặc NONE")
edge([(74, 45), (80, 45), (80, 32)], "Không", (87, 39))
node(80, 11.5, 32, 10, "Kiểm tra phản hồi\nvà điều kiện chấp nhận", fs=10.6)
edge([(80, 22), (80, 16.5)])
node(20, 11.5, 32, 10, "Gợi ý / Chưa chọn", "io")
edge([(20, 22), (20, 16.5)])
edge([(64, 11.5), (36, 11.5)], "Mã / NONE", (50, 15))
node(50, 3.2, 54, 6, "Kế toán kiểm tra và xác nhận", "terminal", fs=11)
edge([(20, 6.5), (20, 3.2), (23, 3.2)])
for ext in ("png", "svg", "pdf"):
    fig.savefig(ROOT / f"fig-5-3-confidence-gate.{ext}", dpi=400, bbox_inches="tight", pad_inches=.08)
plt.close(fig)
