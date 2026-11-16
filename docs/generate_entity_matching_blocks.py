from dataclasses import dataclass
from math import atan2, cos, hypot, sin
from pathlib import Path
import xml.etree.ElementTree as ElementTree

from PIL import Image, ImageDraw, ImageFont


SVG_NAMESPACE = "http://www.w3.org/2000/svg"
ElementTree.register_namespace("", SVG_NAMESPACE)
BACKGROUND = "#F5F7FC"
INK = "#18243B"
MUTED = "#5B6A83"
BLUE = "#3569DD"
PURPLE = "#7953CA"
GREEN = "#13866C"
AMBER = "#C17B13"


def svg_element(parent, tag, **attributes):
    return ElementTree.SubElement(
        parent,
        f"{{{SVG_NAMESPACE}}}{tag}",
        {key.replace("_", "-"): str(value) for key, value in attributes.items()},
    )


def font_path(bold):
    filename = "seguisb.ttf" if bold else "segoeui.ttf"
    fallback = "DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf"
    candidates = [
        Path("C:/Windows/Fonts") / filename,
        Path("/usr/share/fonts/truetype/dejavu") / fallback,
    ]
    for candidate in candidates:
        if candidate.is_file():
            return str(candidate)
    raise RuntimeError("Segoe UI or DejaVu Sans is required to render the diagram.")


class Diagram:
    def __init__(self, width, height):
        self.width = width
        self.height = height
        self.image = Image.new("RGB", (width, height), BACKGROUND)
        self.draw = ImageDraw.Draw(self.image)
        self.fonts = {}
        self.svg = ElementTree.Element(
            f"{{{SVG_NAMESPACE}}}svg",
            {"width": str(width), "height": str(height),
             "viewBox": f"0 0 {width} {height}", "role": "img",
             "aria-labelledby": "diagram-title diagram-description"},
        )
        svg_element(self.svg, "title", id="diagram-title").text = (
            "Entity Matching: 10 tầng từ raw data đến Python serving"
        )
        svg_element(self.svg, "desc", id="diagram-description").text = (
            "Ba khối Data and Label Factory, Offline Learning, Online Serving. "
            "Mỗi block ghi nhiệm vụ, công nghệ và đầu ra. Feedback quay lại QA."
        )
        definitions = svg_element(self.svg, "defs")
        for marker_id, color in [("arrow", MUTED), ("feedback", AMBER)]:
            marker = svg_element(
                definitions, "marker", id=marker_id, markerWidth=12,
                markerHeight=12, refX=10, refY=6, orient="auto",
                markerUnits="userSpaceOnUse",
            )
            svg_element(marker, "path", d="M 0 1 L 10 6 L 0 11 Z", fill=color)
        self.rectangle(0, 0, width, height, BACKGROUND)

    def rectangle(self, left, top, width, height, fill, outline=None, radius=0):
        attributes = dict(x=left, y=top, width=width, height=height,
                          fill=fill, rx=radius)
        if outline:
            attributes.update(stroke=outline, stroke_width=1)
        svg_element(self.svg, "rect", **attributes)
        self.draw.rounded_rectangle(
            (left, top, left + width, top + height), radius=radius,
            fill=fill, outline=outline, width=1,
        )

    def text(self, left, baseline, content, size=16, color=INK,
             bold=False, anchor="start", max_width=None):
        cache_key = (size, bold)
        if cache_key not in self.fonts:
            self.fonts[cache_key] = ImageFont.truetype(font_path(bold), size)
        font = self.fonts[cache_key]
        text_width = self.draw.textlength(content, font=font)
        if max_width is not None and text_width > max_width:
            raise ValueError(f"Text exceeds block width: {content}")
        pillow_anchor = {"start": "ls", "middle": "ms", "end": "rs"}[anchor]
        bounds = self.draw.textbbox((left, baseline), content,
                                    font=font, anchor=pillow_anchor)
        if bounds[0] < 0 or bounds[1] < 0 or bounds[2] > self.width or bounds[3] > self.height:
            raise ValueError(f"Text exceeds image bounds: {content}")
        element = svg_element(
            self.svg, "text", x=left, y=baseline, fill=color, font_size=size,
            font_family="Segoe UI, DejaVu Sans, sans-serif",
            font_weight="600" if bold else "400", text_anchor=anchor,
        )
        element.text = content
        self.draw.text((left, baseline), content, font=font, fill=color,
                       anchor=pillow_anchor)

    def arrow(self, points, feedback=False):
        color = AMBER if feedback else MUTED
        attributes = dict(
            points=" ".join(f"{left},{top}" for left, top in points),
            fill="none", stroke=color, stroke_width=3,
            stroke_linejoin="round", stroke_linecap="round",
            marker_end=f"url(#{'feedback' if feedback else 'arrow'})",
        )
        if feedback:
            attributes["stroke_dasharray"] = "9 7"
        svg_element(self.svg, "polyline", **attributes)
        for start, end in zip(points, points[1:]):
            delta_x, delta_y = end[0] - start[0], end[1] - start[1]
            distance = hypot(delta_x, delta_y)
            if feedback:
                offset = 0
                while offset < distance:
                    stop = min(offset + 9, distance)
                    segment_start = (start[0] + delta_x * offset / distance,
                                     start[1] + delta_y * offset / distance)
                    segment_end = (start[0] + delta_x * stop / distance,
                                   start[1] + delta_y * stop / distance)
                    self.draw.line((segment_start, segment_end), fill=color, width=3)
                    offset += 16
            else:
                self.draw.line((start, end), fill=color, width=3)
        previous, tip = points[-2:]
        angle = atan2(tip[1] - previous[1], tip[0] - previous[0])
        base = (tip[0] - 10 * cos(angle), tip[1] - 10 * sin(angle))
        self.draw.polygon(
            [tip, (base[0] - 5 * sin(angle), base[1] + 5 * cos(angle)),
             (base[0] + 5 * sin(angle), base[1] - 5 * cos(angle))], fill=color,
        )

    def save(self, output_directory):
        output_directory.mkdir(parents=True, exist_ok=True)
        image_path = output_directory / "entity-matching-layer-blocks.png"
        svg_path = output_directory / "entity-matching-layer-blocks.svg"
        self.image.save(image_path, optimize=True)
        ElementTree.indent(self.svg, space="  ")
        ElementTree.ElementTree(self.svg).write(
            svg_path, encoding="utf-8", xml_declaration=True,
        )
        print(f"Generated {image_path}")
        print(f"Generated {svg_path}")


@dataclass(frozen=True)
class Layer:
    number: int
    title: tuple
    responsibility: str
    technologies: tuple
    output: str
    left: int
    top: int
    width: int = 440
    color: str = BLUE


def draw_layer(diagram, layer):
    left, top, width = layer.left, layer.top, layer.width
    diagram.rectangle(left, top, width, 250, "#FFFFFF", "#DBE3F1", 16)
    diagram.rectangle(left, top + 15, 5, 220, layer.color, radius=2)
    diagram.rectangle(left + 18, top + 18, 46, 34, layer.color, radius=8)
    diagram.text(left + 41, top + 42, f"L{layer.number}", 18,
                 "#FFFFFF", bold=True, anchor="middle")
    for line_number, title_line in enumerate(layer.title):
        diagram.text(left + 80, top + 35 + line_number * 25,
                     title_line, 20, bold=True, max_width=width - 98)
    diagram.text(left + 22, top + 88, layer.responsibility, 15,
                 MUTED, max_width=width - 44)
    diagram.text(left + 22, top + 117, "CÔNG NGHỆ", 11, layer.color, bold=True)
    diagram.rectangle(left + 20, top + 128, width - 40, 53, "#F3F6FB", radius=8)
    for line_number, technology in enumerate(layer.technologies):
        diagram.text(left + 32, top + 149 + line_number * 22,
                     technology, 15, max_width=width - 64)
    diagram.text(left + 22, top + 208, "ĐẦU RA", 11, MUTED, bold=True)
    diagram.text(left + 22, top + 231, layer.output, 16,
                 bold=True, max_width=width - 44)


def main():
    diagram = Diagram(1720, 1840)
    diagram.text(60, 59, "ENTITY MATCHING", 38, bold=True)
    diagram.text(60, 94, "Kiến trúc block từ raw VTHH đến model mapping", 24, MUTED)
    diagram.text(1600, 54, "THIẾT KẾ ĐỀ XUẤT / MVP", 15, BLUE, bold=True, anchor="end")
    diagram.text(1600, 88, "10 tầng · 3 khối vận hành", 16, MUTED, anchor="end")
    diagram.text(60, 126, "Dữ liệu có provenance  /  Nhãn có QA  /  Model có version", 16, MUTED)

    for top, height, fill, title, subtitle, color in [
        (150, 800, "#EDF3FE", "01 / DATA & LABEL FACTORY",
         "Raw → chuẩn hóa → tạo cặp → nhãn → review → snapshot", BLUE),
        (980, 360, "#F2EEFC", "02 / OFFLINE LEARNING",
         "Training và evaluation tách khỏi request serving", PURPLE),
        (1400, 360, "#EAF6F2", "03 / ONLINE SERVING",
         "Python thay TEI · giữ Java/gRPC và Elasticsearch", GREEN),
    ]:
        diagram.rectangle(40, top, 1600, height, fill, "#DCE4F1", 22)
        diagram.text(80, top + 38, title, 18, color, bold=True, max_width=330)
        diagram.text(1600, top + 38, subtitle, 15, MUTED, anchor="end")

    layers = [
        Layer(0, ("TIẾP NHẬN DỮ LIỆU",), "Import · quyền dùng · giữ nguyên raw",
              ("Python CLI · CSV / JSONL / XLSX", "SHA-256 · immutable raw files"),
              "Raw snapshot + ingest manifest", 80, 230),
        Layer(1, ("CHUẨN HÓA &", "TRÍCH THUỘC TÍNH"), "Profile · normalize · lineage / split",
              ("pandas · Pydantic", "Regex · domain config"),
              "Entities + quality report", 620, 230),
        Layer(2, ("TẠO CẶP ỨNG VIÊN",), "Tìm các cặp đáng xét · không tự gán nhãn",
              ("Elasticsearch BM25 / vector", "Sentence Transformers · frozen encoder"),
              "Candidate groups + evidence", 1160, 230),
        Layer(3, ("ĐỀ XUẤT NHÃN &", "AUGMENTATION"), "Weak labels · sinh và kiểm tra biến thể",
              ("Python LFs · LLM adapter · validator", "Ý tưởng LEMONADE · Snorkel tùy chọn"),
              "Weak proposals + synthetic lineage", 1160, 600, color=PURPLE),
        Layer(4, ("REVIEW & KIỂM SOÁT", "CHẤT LƯỢNG"), "Human review · adjudication · random audit",
              ("Streamlit UI · FastAPI", "PostgreSQL · label revisions"),
              "Verified labels + QA report", 620, 600, color=AMBER),
        Layer(5, ("KHÓA DATASET", "THEO VERSION / RUN"), "Kiểm tra leakage · export bất biến",
              ("JSONL / Parquet · PyArrow", "Manifest · hashes · split invariants"),
              "Gold / Silver / Unlabeled snapshots", 80, 600, color=GREEN),
        Layer(6, ("TRAINING BÁN GIÁM SÁT",), "Warm-start → teacher–student · Gold + Silver + Unlabeled",
              ("PyTorch · Transformers · EMA teacher", "MLflow · dataset và config đã khóa"),
              "Candidate model + tokenizer + artifact manifest", 80, 1045, 700, PURPLE),
        Layer(7, ("ĐÁNH GIÁ & DUYỆT MODEL",), "Baseline · held-out test · quality / latency / release gates",
              ("scikit-learn · pandas · pytest", "MLflow tracking / registry · approval"),
              "Evaluation report + promotion decision", 900, 1045, 700, PURPLE),
        Layer(8, ("PYTHON MODEL SERVICE",), "Embed · score pairs · tích hợp Java/gRPC + Elasticsearch",
              ("FastAPI · Uvicorn · Sentence Transformers / PyTorch", "Frozen embedding encoder + trained pair matcher"),
              "Versioned inference API · thay TEI trong target runtime", 80, 1465, 700, GREEN),
        Layer(9, ("FEEDBACK & GIÁM SÁT",), "Thu evidence · phân tích lỗi / drift · tạo review tasks",
              ("Java logs / Micrometer · Python logs", "PostgreSQL · exposure và model versions"),
              "Review tasks + drift / error reports", 900, 1465, 700, GREEN),
    ]

    for points in [
        [(520, 355), (620, 355)],
        [(1060, 355), (1160, 355)],
        [(1380, 480), (1380, 600)],
        [(1160, 725), (1060, 725)],
        [(620, 725), (520, 725)],
        [(300, 850), (300, 930), (430, 930), (430, 1045)],
        [(780, 1170), (900, 1170)],
        [(1250, 1295), (1250, 1370), (430, 1370), (430, 1465)],
        [(780, 1590), (900, 1590)],
    ]:
        diagram.arrow(points)
    diagram.arrow([(1600, 1590), (1670, 1590), (1670, 900), (840, 900), (840, 850)], feedback=True)

    for layer in layers:
        draw_layer(diagram, layer)

    for left, top, text in [
        (570, 337, "entities"), (1110, 337, "Top-K"),
        (1110, 707, "audit"), (570, 707, "duyệt"),
        (840, 1150, "checkpoint"), (840, 1570, "events"),
    ]:
        diagram.text(left, top, text, 12, MUTED, anchor="middle")
    diagram.text(1402, 545, "candidates", 13, MUTED)
    diagram.text(840, 1359, "Approved model + decision policy", 14, PURPLE, anchor="middle")
    diagram.text(1240, 885, "Feedback → review · KHÔNG auto-train", 15, AMBER, bold=True, anchor="middle")
    diagram.text(60, 1804, "GUARDRAILS", 13, BLUE, bold=True)
    diagram.text(190, 1804, "Gold test độc lập  ·  Version dữ liệu / model  ·  Feedback phải qua QA", 16, MUTED)
    diagram.save(Path(__file__).resolve().parent / "images")


if __name__ == "__main__":
    main()
