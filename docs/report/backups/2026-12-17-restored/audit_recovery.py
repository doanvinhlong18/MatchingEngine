import collections
import hashlib
import json
import posixpath
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
BASE = Path("C:/Users/Admin/AppData/Local/Temp/browser-use/exports")
BEFORE = BASE / "Báo cáo đồ án tốt nghiệp-34418a8e-06a3-4de0-8fc8-7ee43768abe1.docx"
AFTER = BASE / "Báo cáo đồ án tốt nghiệp-046361e1-9e39-47db-9860-25e274754d38.docx"
NS = {
    "w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
    "r": "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
    "a": "http://schemas.openxmlformats.org/drawingml/2006/main",
    "wp": "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing",
}


def xml_text(node):
    return "".join(x.text or "" for x in node.findall(".//w:t", NS))


def canonical(node):
    return ET.canonicalize(ET.tostring(node, encoding="unicode"))


def load(path):
    archive = zipfile.ZipFile(path)
    root = ET.fromstring(archive.read("word/document.xml"))
    rels = {x.attrib["Id"]: dict(x.attrib) for x in ET.fromstring(archive.read("word/_rels/document.xml.rels"))}
    media = {
        n: hashlib.sha256(archive.read(n)).hexdigest()
        for n in archive.namelist()
        if n.startswith("word/media/")
    }
    ordered_images = []
    for node in root.findall(".//a:blip", NS):
        rel = rels[node.attrib[f"{{{NS['r']}}}embed"]]
        target = posixpath.normpath("word/" + rel["Target"]).lstrip("/")
        ordered_images.append(media.get(target, target))
    return archive, root, rels, media, ordered_images


az, ar, arels, amedia, aimages = load(BEFORE)
bz, br, brels, bmedia, bimages = load(AFTER)
report = {
    "before": str(BEFORE),
    "after": str(AFTER),
    "all_paragraph_text_equal": [xml_text(x) for x in ar.findall(".//w:p", NS)] == [xml_text(x) for x in br.findall(".//w:p", NS)],
    "media_content_equal": collections.Counter(amedia.values()) == collections.Counter(bmedia.values()),
    "image_order_equal": aimages == bimages,
    "image_sizes_equal": [x.attrib for x in ar.findall(".//wp:extent", NS)] == [x.attrib for x in br.findall(".//wp:extent", NS)],
    "tables_identical": [canonical(x) for x in ar.findall(".//w:tbl", NS)] == [canonical(x) for x in br.findall(".//w:tbl", NS)],
    "section_properties_equal": [canonical(x) for x in ar.findall(".//w:sectPr", NS)] == [canonical(x) for x in br.findall(".//w:sectPr", NS)],
    "paragraph_properties_equal": [canonical(x) for x in ar.findall(".//w:pPr", NS)] == [canonical(x) for x in br.findall(".//w:pPr", NS)],
}
report["changed_parts"] = [n for n in az.namelist() if n in bz.namelist() and az.read(n) != bz.read(n)]
report["part_names_equal"] = set(az.namelist()) == set(bz.namelist())
body_a = ar.find("w:body", NS)
body_b = br.find("w:body", NS)
report["body_block_count"] = [len(body_a), len(body_b)]
report["changed_body_blocks"] = []
for i, (a, b) in enumerate(zip(body_a, body_b)):
    if canonical(a) != canonical(b):
        report["changed_body_blocks"].append({"index": i, "tag": a.tag.rsplit("}", 1)[-1], "text": xml_text(a)[:160]})
report["external_links_before"] = sorted((v.get("Target"), v.get("TargetMode")) for v in arels.values() if v.get("TargetMode") == "External")
report["external_links_after"] = sorted((v.get("Target"), v.get("TargetMode")) for v in brels.values() if v.get("TargetMode") == "External")
report["external_links_equal"] = report["external_links_before"] == report["external_links_after"]
report["internal_links_equal"] = [x.attrib.get(f"{{{NS['w']}}}anchor") for x in ar.findall(".//w:hyperlink", NS)] == [x.attrib.get(f"{{{NS['w']}}}anchor") for x in br.findall(".//w:hyperlink", NS)]


def resolve_export_image_names(root, rels, archive):
    root = ET.fromstring(ET.tostring(root))
    for node in root.iter():
        if node.tag.rsplit("}", 1)[-1] in ("docPr", "cNvPr"):
            node.attrib.pop("name", None)
        for key in list(node.attrib):
            if key.startswith("{" + NS["r"] + "}") and node.attrib[key] in rels:
                rel = rels[node.attrib[key]]
                target = rel["Target"]
                part = posixpath.normpath("word/" + target).lstrip("/")
                node.attrib[key] = hashlib.sha256(archive.read(part)).hexdigest() if part in archive.namelist() else target
    return canonical(root)


report["document_xml_identical_except_export_image_names"] = resolve_export_image_names(ar, arels, az) == resolve_export_image_names(br, brels, bz)
for part in ("word/styles.xml", "word/numbering.xml", "word/comments.xml", "word/commentsExtended.xml", "word/commentsExtensible.xml", "word/commentsIds.xml"):
    if part in az.namelist() and part in bz.namelist():
        report[part + "_identical"] = az.read(part) == bz.read(part)
report["headers_footers_identical"] = all(az.read(n) == bz.read(n) for n in az.namelist() if n.startswith(("word/header", "word/footer")))
report["remaining_figure_list_page_numbers"] = []
for table in br.findall(".//w:body/w:tbl", NS):
    if "Hình 1.1." in xml_text(table):
        for row in table.findall("w:tr", NS):
            cells = [xml_text(cell) for cell in row.findall("w:tc", NS)]
            if cells and cells[0].startswith("Hình 5."):
                report["remaining_figure_list_page_numbers"].append(cells)
output = Path(__file__).with_name("recovery-audit.json")
output.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
display = {k: v for k, v in report.items() if not k.startswith("external_links_") or k == "external_links_equal"}
print(json.dumps(display, ensure_ascii=False, indent=2))
