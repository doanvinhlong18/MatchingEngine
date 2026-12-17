"""Redraw the report figures as accessible, monochrome HTML/SVG sources."""
from pathlib import Path
import hashlib
import html
import json
import re
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parents[2]
SOURCE = REPO / "benchmark/reports/adaptive-local/report-confidence-gate-20261215/docs-after.docx"
NS = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}
PAPER, INK, MUTED, SOFT, ACCENT = "#f7f7f4", "#2b2b2b", "#4a4a4a", "#5c5c5c", "#111111"
SANS = "'Geist', system-ui, sans-serif"
MONO = "'Geist Mono', ui-monospace, monospace"
FONT_LINK = "https://fonts.googleapis.com/css2?family=Instrument+Serif:ital@0;1&family=Geist:wght@400;500;600&family=Geist+Mono:wght@400;500;600&display=swap"


def esc(value):
    return html.escape(str(value), quote=True)


def vn(value, places=1):
    return f"{value:,.{places}f}".replace(",", "_").replace(".", ",").replace("_", ".")


def number(value):
    return float(value.replace(".", "").replace(",", ".").replace("%", ""))


def text(x, y, content, size=12, weight=400, anchor="middle", fill=INK, mono=False, **attrs):
    extra = " ".join(f'{key.replace("_", "-")}="{esc(value)}"' for key, value in attrs.items())
    return f'<text x="{x:g}" y="{y:g}" fill="{fill}" font-size="{size}" font-weight="{weight}" font-family="{esc(MONO if mono else SANS)}" text-anchor="{anchor}" {extra}>{esc(content)}</text>'


def rect(x, y, w, h, fill="none", stroke=MUTED, sw=1, radius=0, **attrs):
    extra = " ".join(f'{key.replace("_", "-")}="{esc(value)}"' for key, value in attrs.items())
    return f'<rect x="{x:g}" y="{y:g}" width="{w:g}" height="{h:g}" rx="{radius}" fill="{fill}" stroke="{stroke}" stroke-width="{sw}" {extra}/>'


def line(x1, y1, x2, y2, stroke=MUTED, sw=1, dash=None, marker=False):
    extra = (f' stroke-dasharray="{dash}"' if dash else "") + (' marker-end="url(#arrow)"' if marker else "")
    return f'<line x1="{x1:g}" y1="{y1:g}" x2="{x2:g}" y2="{y2:g}" stroke="{stroke}" stroke-width="{sw}"{extra}/>'


def path(points, dash=None):
    """Round every orthogonal elbow; no connector is routed behind another node."""
    if len(points) == 2:
        return line(*points[0], *points[1], dash=dash, marker=True)
    result = [f"M {points[0][0]:g} {points[0][1]:g}"]
    for a, p, b in zip(points, points[1:], points[2:]):
        la, lb = abs(p[0]-a[0])+abs(p[1]-a[1]), abs(b[0]-p[0])+abs(b[1]-p[1])
        radius = min(8, la/2, lb/2)
        before = (p[0]+(a[0]-p[0])/la*radius, p[1]+(a[1]-p[1])/la*radius)
        after = (p[0]+(b[0]-p[0])/lb*radius, p[1]+(b[1]-p[1])/lb*radius)
        result.append(f"L {before[0]:g} {before[1]:g} Q {p[0]:g} {p[1]:g} {after[0]:g} {after[1]:g}")
    result.append(f"L {points[-1][0]:g} {points[-1][1]:g}")
    extra = f' stroke-dasharray="{dash}"' if dash else ""
    return f'<path d="{" ".join(result)}" fill="none" stroke="{MUTED}" stroke-width="1.2" marker-end="url(#arrow)"{extra}/>'


def mask_label(x, y, content, w=40):
    # Baseline y; 12px mask. The caller leaves an 8px clear gap to its stroke.
    return rect(x-w/2, y-10, w, 12, PAPER, "none") + text(x, y, content, 8, mono=True, fill=MUTED)


def node(x, y, w, h, lines, kind="process", focal=False, badge=None):
    stroke, sw = (ACCENT, 1.8) if focal else (INK, 1)
    fill = "rgba(17,17,17,0.08)" if focal else PAPER
    if kind == "decision":
        cx, cy = x+w/2, y+h/2
        shape = f'<polygon points="{cx:g},{y:g} {x+w:g},{cy:g} {cx:g},{y+h:g} {x:g},{cy:g}" fill="{fill}" stroke="{stroke}" stroke-width="{sw}"/>'
    elif kind == "store":
        shape = rect(x, y, w, h, "rgba(26,26,26,0.04)", stroke, sw, 6)
        shape += line(x+12, y+12, x+w-12, y+12, SOFT, .8)
    elif kind == "terminal":
        shape = rect(x, y, w, h, fill, stroke, sw, 20)
    else:
        shape = rect(x, y, w, h, fill, stroke, sw, 6)
    if badge:
        shape += rect(x+8, y+8, 20, 16, PAPER, "none", radius=2)
        shape += text(x+18, y+19, badge, 8, 500, mono=True, fill=SOFT)
    center = y+h/2 + (8 if badge else 0)
    first = center - (len(lines)-1)*8 + 4
    for index, value in enumerate(lines):
        shape += text(x+w/2, first+index*16, value, 12, 600)
    return shape


def chart_grid(x0, y0, width, height, ticks, ceiling, decimals=0):
    parts = []
    for tick in ticks:
        y = y0+height-height*tick/ceiling
        parts.append(line(x0, y, x0+width, y, "rgba(26,26,26,0.12)", .8))
        parts.append(text(x0-8, y+3, vn(tick, decimals), 9, anchor="end", mono=True, fill=MUTED))
    parts.append(line(x0, y0, x0, y0+height, SOFT, .8))
    parts.append(line(x0, y0+height, x0+width, y0+height, SOFT, 1))
    return "".join(parts)


def legend(y, first=152, second=352, bars=False):
    parts = [line(40, y-24, 600, y-24, "rgba(26,26,26,0.12)", .8)]
    if bars:
        parts += [rect(first, y-10, 16, 12, "rgba(74,74,74,0.15)", MUTED), rect(second, y-10, 16, 12, ACCENT, INK)]
    else:
        parts += [line(first, y-4, first+24, y-4, MUTED, 1.2), line(second, y-4, second+24, y-4, ACCENT, 1.8, "5,4")]
        parts += [f'<circle cx="{first+12}" cy="{y-4}" r="3" fill="{PAPER}" stroke="{MUTED}"/>', rect(second+9, y-7, 6, 6, ACCENT, INK)]
    parts += [text(first+32, y, "Baseline", 11, anchor="start"), text(second+32, y, "Baseline + mmBERT", 11, anchor="start")]
    return "".join(parts)


FIGURES = []


def save(slug, title, description, width, height, markup, kind, fidelity):
    # The minimal-light template is adapted to the chosen mono-print profile.
    page = f'''<!DOCTYPE html>
<html lang="vi"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>{esc(title)}</title>
<link href="{esc(FONT_LINK)}" rel="stylesheet">
<style>*{{box-sizing:border-box;margin:0;padding:0}}:root{{--color-paper:{PAPER};--color-ink:{INK};--color-muted:{MUTED};--color-accent:{ACCENT};--font-sans:{SANS};--font-serif:'Instrument Serif',serif;--font-mono:{MONO}}}body{{font-family:var(--font-sans);background:var(--color-paper);color:var(--color-ink);padding:24px}}.frame{{width:100%;max-width:{width}px;min-width:0;margin:auto}}h1{{font-family:var(--font-serif);font-size:28px;font-weight:400;margin-bottom:24px}}.diagram-container{{width:100%;overflow-x:auto}}svg{{width:100%;min-width:{width}px;display:block}}@media print{{.diagram-container{{overflow-x:visible}}svg{{min-width:0}}body{{padding:0}}}}</style></head>
<body><main class="frame"><h1>{esc(title)}</h1><div class="diagram-container"><svg viewBox="0 0 {width} {height}" xmlns="http://www.w3.org/2000/svg" role="img" aria-labelledby="{slug}-title {slug}-desc">
<title id="{slug}-title">{esc(title)}</title><desc id="{slug}-desc">{esc(description)}</desc>
<defs><marker id="arrow" markerWidth="8" markerHeight="6" refX="7" refY="3" orient="auto"><polygon points="0 0, 8 3, 0 6" fill="{MUTED}"/></marker></defs>
<rect width="100%" height="100%" fill="{PAPER}"/>{markup}</svg></div></main></body></html>'''
    (ROOT / f"{slug}.html").write_text(page, encoding="utf-8")
    FIGURES.append({"slug": slug, "title": title, "visual_type": kind, "size": "fit", "viewBox": [0, 0, width, height], "detail": "faithful", "audience": "engineer", "fidelity": fidelity})


def pipeline(slug, title, labels, focal):
    coords = [(40, 56), (240, 56), (440, 56), (440, 200), (240, 200), (40, 200)]
    arrows = [path([(200, 92), (240, 92)]), path([(400, 92), (440, 92)]), path([(520, 128), (520, 200)]), path([(440, 236), (400, 236)]), path([(240, 236), (200, 236)])]
    boxes = [node(x, y, 160, 72, words, "terminal" if i in (0, 5) else "process", i == focal, f"{i+1:02}") for i, ((x, y), words) in enumerate(zip(coords, labels))]
    save(slug, title, "Sáu bước xử lý được giữ nguyên theo thứ tự trong báo cáo.", 640, 312, "".join(arrows+boxes), "Flowchart", "Giữ đủ sáu bước; chỉ rút gọn nhãn, không thay đổi thứ tự.")


def main():
    with zipfile.ZipFile(SOURCE) as archive:
        body = ET.fromstring(archive.read("word/document.xml")).find("w:body", NS)
    tables, caption = {}, None
    paragraphs = []
    for element in body:
        content = "".join(element.itertext())
        if element.tag == f"{{{NS['w']}}}p":
            paragraphs.append(content)
            if content.startswith("Bảng "):
                caption = content
        elif element.tag == f"{{{NS['w']}}}tbl":
            tables[caption] = [["".join(cell.itertext()) for cell in row.findall("w:tc", NS)] for row in element.findall("w:tr", NS)]
    def table(prefix):
        return next(value for key, value in tables.items() if key and key.startswith(prefix))
    latency = [{"batch": int(row[0]), "configuration": row[1], "requests": int(row[2].replace(".", "")), "p50_ms": number(row[3]), "p95_ms": number(row[4])} for row in table("Bảng 5.4.")[1:]]
    load = [{"concurrency": int(row[0]), "configuration": row[1], "completed_total": row[2], "query_s": number(row[3]), "p95_ms": number(row[4]), "fallback_pct": number(row[5])} for row in table("Bảng 5.5.")[1:]]
    feature_values = [number(part.strip()) for row in table("Bảng 2.4.") if row[0].startswith("Bao phủ") for part in row[1].split("/")]
    feature_names = ["Token", "Bigram", "Số", "Số kèm đơn vị", "Mã", "Đơn vị"]
    macro = next(p for p in paragraphs if "Với K = 16, 32, 64" in p and "macro coverage" in p)
    ks = [int(item.replace(".", "")) for item in re.search(r"Với K = (.+?), điểm", macro).group(1).replace(" và ", ", ").split(", ")]
    coverage = [number(value) for value in re.findall(r"(\d+,\d+)%", macro)]
    assert len(latency) == len(load) == len(feature_values) == 6 and len(ks) == len(coverage) == 7
    data = {"source_sha256": hashlib.sha256(SOURCE.read_bytes()).hexdigest(), "latency": latency, "load": load, "feature_coverage": list(zip(feature_names, feature_values)), "macro_coverage": list(zip(ks, coverage))}
    (ROOT / "data.json").write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")

    pipeline("fig-2-1-catalog-flow", "Quy trình xây dựng danh mục chuẩn", [["Chuẩn hóa", "dữ liệu nguồn"], ["E5 và", "chỉ mục lai"], ["Phân cụm", "K = 256"], ["Phân bổ", "số đại diện"], ["Chọn bản ghi", "đại diện"], ["Kiểm tra, xuất", "50.000 mục"]], 4)
    pipeline("fig-5-1-invoice-flow", "Luồng gợi ý vật tư trên hóa đơn", [["Đồng bộ", "hóa đơn"], ["Lưu và chọn", "hóa đơn"], ["Gửi yêu cầu", "gợi ý"], ["Hiển thị", "kết quả"], ["Xác nhận vật tư", "và đơn vị"], ["Lập", "chứng từ"]], 4)

    # Architecture: nine existing components; runtime calls and catalog updates stay distinct.
    arrows = [path([(160, 108), (208, 108)]), path([(320, 108), (368, 108)]), path([(480, 108), (528, 108)]), path([(264, 136), (264, 208)]), path([(576, 136), (576, 176), (440, 176), (440, 208)]), path([(624, 136), (624, 208)]), path([(672, 108), (696, 108), (696, 344), (672, 344)]), path([(264, 264), (264, 320)], "5,4"), path([(464, 320), (464, 264)], "5,4")]
    labels = [mask_label(184, 98, "REST"), mask_label(504, 98, "gRPC"), mask_label(670, 288, "HTTP")]
    boxes = [node(48, 80, 112, 56, ["Angular"]), node(208, 80, 112, 56, ["Backend"]), node(368, 80, 112, 56, ["dbtservice"]), node(528, 80, 144, 56, ["Matching Engine"], focal=True), node(208, 208, 112, 56, ["SQL Server"], "store"), node(368, 208, 144, 56, ["Elasticsearch"], "store"), node(544, 208, 128, 56, ["E5 / GTE"]), node(208, 320, 304, 56, ["CDC → Kafka → Indexer"]), node(544, 320, 128, 56, ["mmBERT"])]
    notes = line(48, 400, 696, 400, "rgba(26,26,26,0.12)", .8)+text(48, 424, "Nét liền: gọi dịch vụ   ·   Nét đứt: cập nhật catalog   ·   E5/GTE: tùy cấu hình", 9, anchor="start", fill=MUTED)
    save("fig-5-2-architecture", "Kiến trúc các thành phần đối sánh", "Các thành phần nghiệp vụ, truy hồi và mô hình được nối theo đúng luồng tích hợp hiện có.", 744, 464, "".join(arrows+labels+boxes)+notes, "Architecture", "Giữ đủ chín thành phần, giao thức và chiều kết nối; CDC/Kafka/Indexer tiếp tục gộp như hình cũ.")

    # Routing: policy values are inherited from synthetic-dev; no latency claim is added.
    arrows = [path([(320, 104), (320, 128)]), path([(320, 208), (320, 240)]), path([(208, 168), (40, 168), (40, 528), (64, 528)]), path([(320, 288), (320, 312)]), path([(192, 352), (160, 352), (160, 416)]), path([(448, 352), (480, 352), (480, 416)]), path([(160, 464), (160, 504)]), path([(480, 464), (480, 504)]), path([(384, 528), (256, 528)]), path([(160, 552), (160, 612), (192, 612)])]
    labels = [mask_label(344, 228, "CÓ", 32), mask_label(112, 158, "KHÔNG", 48), mask_label(132, 390, "CÓ", 40), mask_label(512, 390, "KHÔNG", 48), mask_label(320, 518, "MÃ / NONE", 64)]
    boxes = [node(192, 40, 256, 64, ["Truy hồi, kiểm tra thuộc tính", "BM25 + E5 → RRF → Top-5"]), node(208, 128, 224, 80, ["Đủ 5 ứng viên?"], "decision"), node(192, 240, 256, 48, ["ConfidenceGate", "T = 0,05; entropy H"], focal=True), node(192, 312, 256, 80, ["Exact hợp lệ", "hoặc H ≤ 0,74?"], "decision"), node(64, 416, 192, 48, ["Giữ baseline"]), node(384, 416, 192, 48, ["mmBERT 1:5", "Chọn mã hoặc NONE"]), node(64, 504, 192, 48, ["Gợi ý / Chưa chọn"]), node(384, 504, 192, 48, ["Kiểm tra phản hồi", "và điều kiện chấp nhận"]), node(192, 588, 256, 48, ["Kế toán kiểm tra và xác nhận"], "terminal")]
    save("fig-5-3-confidence-gate", "Định tuyến bằng ConfidenceGate", "ConfidenceGate giữ baseline đủ điều kiện và chuyển các trường hợp còn lại đủ năm ứng viên sang mmBERT.", 640, 680, "".join(arrows+labels+boxes), "Flowchart", "Giữ chín khối và hai quyết định; thiếu năm ứng viên không gọi mô hình; không thêm số đo hoặc kết quả calibration.")

    # Feature coverage: a common zero-based scale and printed exact percentages.
    marks = []
    for tick in (0, 20, 40, 60, 80, 100):
        x = 156+396*tick/100
        marks += [line(x, 48, x, 248, "rgba(26,26,26,0.12)", .8), text(x, 272, str(tick), 9, mono=True, fill=MUTED)]
    for i, (name, value) in enumerate(zip(feature_names, feature_values)):
        y = 56+i*32
        marks += [rect(156, y, value*3.96, 24, "rgba(74,74,74,0.15)", MUTED), text(140, y+16, name, 11, 600, anchor="end"), text(164+value*3.96, y+16, vn(value, 2)+"%", 10, anchor="start", mono=True)]
    marks.append(text(354, 304, "Độ bao phủ đặc trưng (%)", 11))
    save("fig-2-2-feature-coverage", "Độ bao phủ các nhóm đặc trưng", "Sáu tỷ lệ bao phủ giữ nguyên số liệu trong Bảng 2.4 trên trục từ không đến một trăm phần trăm.", 640, 344, "".join(marks), "Bar", "Giữ sáu nhóm, thứ tự và toàn bộ tỷ lệ; trục giá trị bắt đầu từ 0.")

    # Macro coverage retains the declared focused 50–55% axis.
    marks = []
    for tick in range(50, 56):
        y = 248-(tick-50)*40
        marks += [line(72, y, 584, y, "rgba(26,26,26,0.12)", .8), text(64, y+3, str(tick), 9, anchor="end", mono=True, fill=MUTED)]
    points = [(72+i*512/6, 248-(value-50)*40) for i, value in enumerate(coverage)]
    marks.append(f'<polyline points="{" ".join(f"{x:g},{y:g}" for x,y in points)}" fill="none" stroke="{MUTED}" stroke-width="1.2"/>')
    for k, value, (x, y) in zip(ks, coverage, points):
        focal = k == 256
        marks += [f'<circle cx="{x:g}" cy="{y:g}" r="{4 if focal else 3}" fill="{ACCENT if focal else PAPER}" stroke="{INK}"/>', text(x, y-12, vn(value, 2)+"%", 10, mono=True, fill=ACCENT if focal else MUTED), text(x, 272, f"{k:,}".replace(",", "."), 10, 600, fill=ACCENT if focal else INK)]
    marks += [text(72, 28, "Macro coverage (%)", 11, anchor="start"), text(328, 300, "Số cụm K (các mức tăng gấp đôi)", 11), text(328, 324, "Trục tung: 50–55%; điểm tô đặc là K = 256.", 9, fill=MUTED)]
    save("fig-2-3-macro-coverage", "Macro coverage theo số cụm", "Bảy mức K và tỷ lệ macro coverage giữ nguyên, với K bằng 256 được đánh dấu là cấu hình đã chọn.", 640, 364, "".join(marks), "Line", "Giữ bảy điểm và miền trục tung 50–55%; ghi rõ miền trục để không phóng đại khác biệt.")

    # Request latency: three small multiples, each with two percentile groups.
    marks = [text(72, 40, "Độ trễ / request (ms)", 11, anchor="start")]
    for panel, (batch, ceiling) in enumerate(((1, 400), (5, 1600), (20, 6000))):
        x0, top, height = 72+panel*192, 88, 160
        marks.append(text(x0+72, 64, f"Batch {batch}", 14, 600))
        marks.append(chart_grid(x0, top, 144, height, [ceiling*i/4 for i in range(5)], ceiling))
        for group, metric in enumerate(("p50_ms", "p95_ms")):
            cx = x0+44+group*64
            marks.append(text(cx, 272, "P50" if group == 0 else "P95", 11, 600))
            for series, configuration in enumerate(("Baseline", "Baseline + mmBERT")):
                value = next(row[metric] for row in latency if row["batch"] == batch and row["configuration"] == configuration)
                bar_x, bar_h = cx-22+series*24, value/ceiling*height
                marks += [rect(bar_x, top+height-bar_h, 20, bar_h, "rgba(74,74,74,0.15)" if series == 0 else ACCENT, MUTED if series == 0 else INK), text(bar_x+10, top+height-bar_h-8, vn(value), 9.5, mono=True)]
    marks.append(legend(324, 124, 340, bars=True))
    save("fig-5-4-latency", "Độ trễ P50 và P95 theo batch", "Hai luồng được so sánh theo P50 và P95 ở batch một, năm và hai mươi với toàn bộ số đo giữ nguyên.", 640, 364, "".join(marks), "Grouped bar", "Giữ 12 số đo, đơn vị ms, ba batch và hai cấu hình; các trục con đều bắt đầu từ 0 và in đầy đủ mốc riêng.")

    # Load: two units remain in separate panels; only the original three levels are plotted.
    marks = []
    for panel, (metric, ceiling, title, decimals) in enumerate((("query_s", 80, "Query hoàn tất / giây", 2), ("p95_ms", 5000, "P95 / request (ms)", 1))):
        x0, top, height = 64+panel*320, 80, 192
        marks.append(text(x0+108, 48, title, 14, 600))
        marks.append(chart_grid(x0, top, 216, height, [ceiling*i/4 for i in range(5)], ceiling))
        for series, configuration in enumerate(("Baseline", "Baseline + mmBERT")):
            rows = [row for row in load if row["configuration"] == configuration]
            points = [(x0+(row["concurrency"]-1)/3*216, top+height-row[metric]/ceiling*height) for row in rows]
            dash = ' stroke-dasharray="5,4"' if series else ""
            marks.append(f'<polyline points="{" ".join(f"{x:g},{y:g}" for x,y in points)}" fill="none" stroke="{ACCENT if series else MUTED}" stroke-width="{1.8 if series else 1.2}"{dash}/>')
            for index, (row, (x, y)) in enumerate(zip(rows, points)):
                if series:
                    marks.append(rect(x-3, y-3, 6, 6, ACCENT, INK))
                else:
                    marks.append(f'<circle cx="{x:g}" cy="{y:g}" r="3" fill="{PAPER}" stroke="{MUTED}"/>')
                anchor = "start" if index == 0 else "end" if index == len(rows)-1 else "middle"
                label_x = x+8 if index == 0 else x-8 if index == len(rows)-1 else x
                marks.append(text(label_x, y-12, vn(row[metric], decimals), 10, anchor=anchor, mono=True))
        for concurrency in (1, 2, 4):
            marks.append(text(x0+(concurrency-1)/3*216, 296, str(concurrency), 11, 600))
        marks.append(text(x0+108, 320, "Mức đồng thời", 11))
    marks.append(legend(372, 124, 340))
    save("fig-5-5-load", "Thông lượng và P95 theo mức tải", "Thông lượng hoàn tất và P95 giữ nguyên số đo tại ba mức đồng thời, mỗi request có năm query.", 640, 412, "".join(marks), "Line", "Giữ 12 giá trị và ba mức đồng thời; không thêm điểm nội suy, không gộp hai đơn vị vào một trục.")

    manifest = {"profile": "mono-print", "source": str(SOURCE), "source_sha256": data["source_sha256"], "technical_content_changed": False, "measurement_values_changed": False, "figures": FIGURES}
    (ROOT / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Built {len(FIGURES)} HTML figures from the verified report")


if __name__ == "__main__":
    main()
