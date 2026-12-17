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


node(50, 96, 55, 6, "Chuẩn hóa, BM25 + E5\nRRF và kiểm tra thuộc tính", fs=11)
node(50, 83, 55, 9, "ConfidenceGate\nSoftmax (T = 0,05) và entropy H", accent=True)
edge([(50, 93), (50, 87.5)])
node(50, 66, 52, 20, "Khớp nguyên văn hợp lệ\nhoặc entropy hợp lệ\nvới H ≤ 0,74?", "decision", accent=True, fs=10.8)
edge([(50, 78.5), (50, 76)])
node(18, 46, 30, 9, "Giữ kết quả cơ sở", fs=10.8)
edge([(24, 66), (18, 66), (18, 50.5)], "Có", (13, 59))
node(82, 47, 32, 14, "Đủ 5\nứng viên?", "decision", fs=10.8)
edge([(76, 66), (82, 66), (82, 54)], "Không", (89, 60))
node(82, 29, 32, 9, "mmBERT 1:5\nChọn mã hoặc NONE", fs=10.8)
edge([(82, 40), (82, 33.5)], "Có", (87, 37))
node(82, 13.5, 32, 9, "Kiểm tra phản hồi\nvà điều kiện chấp nhận", fs=10.5)
edge([(82, 24.5), (82, 18)])
node(18, 13.5, 30, 9, "Gợi ý / Chưa chọn", "io", fs=10.8)
edge([(18, 41.5), (18, 18)])
edge([(66, 47), (56, 47), (56, 36), (18, 36)], "Không", (47, 39))
edge([(66, 13.5), (33, 13.5)], "Mã / NONE", (50, 17))
node(50, 3.2, 54, 6, "Kế toán kiểm tra và xác nhận", "terminal", fs=11)
edge([(18, 9), (18, 3.2), (23, 3.2)])
for ext in ("png", "svg", "pdf"):
    destination = ROOT / f"fig-5-3-confidence-gate.{ext}"
    fig.savefig(destination, dpi=400, bbox_inches="tight", pad_inches=.08)
    if ext == "svg":
        destination.write_text("\n".join(line.rstrip() for line in destination.read_text(encoding="utf-8").splitlines()) + "\n", encoding="utf-8")
plt.close(fig)
