"""Verify the exported live Docs changed only the two approved paragraphs and figure 5.3."""
from pathlib import Path
import argparse
import hashlib
import json
import zipfile
import xml.etree.ElementTree as ET

NS = {
    "w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
    "a": "http://schemas.openxmlformats.org/drawingml/2006/main",
    "r": "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
}


def contents(path):
    with zipfile.ZipFile(path) as archive:
        root = ET.fromstring(archive.read("word/document.xml"))
        targets = {r.attrib["Id"]: "word/" + r.attrib["Target"]
                   for r in ET.fromstring(archive.read("word/_rels/document.xml.rels"))}
        paragraphs = ["".join(p.itertext()) for p in root.findall(".//w:p", NS)]
        tables = [ET.tostring(t) for t in root.findall(".//w:tbl", NS)]
        media = {p: hashlib.sha256(archive.read(p)).hexdigest()
                 for p in archive.namelist() if p.startswith("word/media/")}
        figure = None
        previous_image = None
        for paragraph in root.findall(".//w:body/w:p", NS):
            blip = paragraph.find(".//a:blip", NS)
            if blip is not None:
                previous_image = targets[blip.attrib[f"{{{NS['r']}}}embed"]]
            if "".join(paragraph.itertext()).startswith("Hình 5.3.") and previous_image:
                figure = previous_image
        return paragraphs, tables, media, figure


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    before, after = contents(args.before), contents(args.after)
    changes = json.loads((Path(__file__).parent / "confidence-gate-updates.json").read_text(encoding="utf-8"))
    replacements = {item["before"]: item["after"] for item in changes}
    expected = [replacements.get(paragraph, paragraph) for paragraph in before[0]]
    for text in replacements:
        assert before[0].count(text) == 1, "Expected original paragraph missing or duplicated"
    assert expected == after[0], "Unexpected report text change"
    assert before[1] == after[1], "A report table changed"
    assert len(before[2]) == len(after[2]), "An image was added or lost"
    old_figure_hash, new_figure_hash = before[2][before[3]], after[2][after[3]]
    assert old_figure_hash != new_figure_hash, "Figure 5.3 was not replaced"
    old_other_images = sorted(h for p, h in before[2].items() if p != before[3])
    new_other_images = sorted(h for p, h in after[2].items() if p != after[3])
    assert old_other_images == new_other_images, "An unrelated image/latency chart changed"
    result = {
        "verified": True,
        "paragraph_count": len(after[0]),
        "changed_paragraphs": len(changes),
        "table_count": len(after[1]),
        "all_tables_unchanged": True,
        "image_count": len(after[2]),
        "only_figure_5_3_changed": True,
        "other_images_and_latency_charts_unchanged": True,
        "before_sha256": hashlib.sha256(args.before.read_bytes()).hexdigest(),
        "after_sha256": hashlib.sha256(args.after.read_bytes()).hexdigest(),
        "gate_policy": {"temperature": 0.05, "max_normalized_entropy": 0.74, "calibration": "synthetic-dev"},
    }
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(result, ensure_ascii=True, indent=2))


if __name__ == "__main__":
    main()
