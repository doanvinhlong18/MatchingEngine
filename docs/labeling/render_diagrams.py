from dataclasses import dataclass
from pathlib import Path
from xml.etree import ElementTree

SVG_NAMESPACE = "http://www.w3.org/2000/svg"
ElementTree.register_namespace("", SVG_NAMESPACE)


@dataclass(frozen=True)
class Card:
    name: str
    fields: tuple[str, ...]
    left: int
    top: int
    color: str = "#3569DD"
    width: int = 440
    height: int = 180


@dataclass(frozen=True)
class Edge:
    source: str
    target: str
    points: tuple[tuple[int, int], ...] = ()
    label: str = ""
    label_at: tuple[int, int] | None = None


def element(parent, tag, **attributes):
    return ElementTree.SubElement(
        parent,
        f"{{{SVG_NAMESPACE}}}{tag}",
        {key.replace("_", "-"): str(value) for key, value in attributes.items()},
    )


def text(parent, left, baseline, content, size=16, color="#18243B", bold=False, mono=False):
    node = element(
        parent,
        "text",
        x=left,
        y=baseline,
        fill=color,
        font_size=size,
        font_family="Consolas, monospace" if mono else "Segoe UI, Arial, sans-serif",
        font_weight="600" if bold else "400",
    )
    node.text = content


def default_route(source, target):
    if source.left == target.left:
        center = source.left + source.width // 2
        if source.top < target.top:
            return ((center, source.top + source.height), (center, target.top))
        return ((center, source.top), (center, target.top + target.height))
    if source.top == target.top:
        baseline = source.top + source.height // 2
        if source.left < target.left:
            return ((source.left + source.width, baseline), (target.left, baseline))
        return ((source.left, baseline), (target.left + target.width, baseline))
    raise ValueError(f"Explicit route required: {source.name} -> {target.name}")


def render(filename, title, subtitle, cards, edges, height=1220):
    width = 1660
    root = ElementTree.Element(
        f"{{{SVG_NAMESPACE}}}svg",
        {"width": str(width), "height": str(height), "viewBox": f"0 0 {width} {height}", "role": "img"},
    )
    element(root, "title").text = title
    element(root, "desc").text = subtitle
    element(root, "rect", width=width, height=height, fill="#F5F7FC")
    text(root, 60, 48, title, size=28, bold=True)
    text(root, 60, 80, subtitle, size=17, color="#5B6A83")
    definitions = element(root, "defs")
    marker = element(
        definitions, "marker", id="arrow", markerWidth=12, markerHeight=12,
        refX=10, refY=6, orient="auto", markerUnits="userSpaceOnUse",
    )
    element(marker, "path", d="M 0 1 L 10 6 L 0 11 Z", fill="#65758F")
    card_map = {card.name: card for card in cards}
    if len(card_map) != len(cards):
        raise ValueError("Duplicate card name")
    lines = element(root, "g", id="edges")
    for edge in edges:
        points = edge.points or default_route(card_map[edge.source], card_map[edge.target])
        if edge.source not in card_map or edge.target not in card_map:
            raise ValueError("Unknown edge endpoint")
        if any(not (0 <= left <= width and 0 <= top <= height) for left, top in points):
            raise ValueError("Edge outside canvas")
        element(
            lines, "polyline", points=" ".join(f"{left},{top}" for left, top in points),
            fill="none", stroke="#65758F", stroke_width=2.5,
            stroke_linejoin="round", marker_end="url(#arrow)",
            data_source=edge.source, data_target=edge.target,
        )
    nodes = element(root, "g", id="cards")
    for card in cards:
        if not (0 <= card.left and card.left + card.width <= width):
            raise ValueError("Card outside horizontal bounds")
        if not (0 <= card.top and card.top + card.height <= height - 24):
            raise ValueError("Card outside vertical bounds")
        if len(card.fields) > 6 or any(len(field) > 45 for field in card.fields):
            raise ValueError(f"Card text too long: {card.name}")
        group = element(nodes, "g", data_entity=card.name)
        element(
            group, "rect", x=card.left, y=card.top, width=card.width,
            height=card.height, rx=12, fill="#FFFFFF", stroke="#CBD4E4",
        )
        element(group, "rect", x=card.left, y=card.top, width=7, height=card.height, fill=card.color)
        text(group, card.left + 22, card.top + 33, card.name, size=19, color=card.color, bold=True)
        element(
            group, "line", x1=card.left + 20, y1=card.top + 47,
            x2=card.left + card.width - 20, y2=card.top + 47, stroke="#E3E8F2",
        )
        for index, field in enumerate(card.fields):
            text(group, card.left + 22, card.top + 73 + index * 19, field, size=15, mono=True)
    for edge in edges:
        if edge.label and edge.label_at:
            left, baseline = edge.label_at
            label_width = len(edge.label) * 8 + 14
            if left < 0 or left + label_width > width or baseline > height:
                raise ValueError("Label outside canvas")
            element(root, "rect", x=left - 5, y=baseline - 16, width=label_width, height=23, rx=4, fill="#F5F7FC")
            text(root, left, baseline, edge.label, size=14, color="#53647D")
    text(root, 60, height - 14, "DESIGN ONLY | 19/10/2026 | Detailed constraints: docs/labeling/03-data-model-and-erd.md", size=13, color="#5B6A83")
    output_root = Path(__file__).resolve().parent / "images"
    output_root.mkdir(exist_ok=True)
    destination = output_root / filename
    destination.resolve().relative_to(output_root.resolve())
    ElementTree.indent(root, space="  ")
    ElementTree.ElementTree(root).write(destination, encoding="utf-8", xml_declaration=True)
    print(f"Rendered {filename}: {len(cards)} cards, {len(edges)} relationships")


def render_flow():
    cards = [
        Card("DATA INPUT", ("VTHH + headers + source config", "raw immutable; scope from validated join"), 60, 130),
        Card("C0 APPROVED POLICY", ("identity level / sufficient sets", "decisive conflicts / unknown policy"), 610, 130, "#7953CA"),
        Card("BLOCKED / FAILURE", ("bad input / timeout / invalid response", "typed reasons; never default label=0"), 1160, 130, "#C17B13"),
        Card("C1 SNAPSHOT + EVIDENCE", ("record IDs + raw spans + derived attrs", "frozen scope / groups / split"), 60, 350),
        Card("C2 PAIR BUNDLES", ("left/right versioned references", "retrieval metadata; label=null"), 610, 350),
        Card("V0 INPUT GUARD", ("schema / references / scope / split", "block before generation when invalid"), 1160, 350),
        Card("C7 BLIND REVIEW", ("independent judgment + source evidence", "adjudication; unknown allowed"), 60, 570, "#13866C"),
        Card("C5 VERIFIER V1-V4", ("evidence integrity / policy sufficiency", "agreement / consistency probes"), 610, 570, "#7953CA"),
        Card("C3/C4 PROFILE + PROPOSE", ("attribute relations -> rules", "optional LLM; proposal + evidence refs"), 1160, 570),
        Card("HUMAN REVISION", ("verified match / non_match / unknown", "history preserved; unknown not binary"), 60, 790, "#13866C"),
        Card("ACCEPTED WEAK", ("binary proposal passed mandatory gates", "not gold; not yet released silver"), 610, 790),
        Card("C6 JOURNAL / REPLAY", ("all transitions / versions / costs", "append-only; one current revision/item"), 60, 1010, "#7953CA"),
        Card("C8 FROZEN POOL + AUDIT", ("freeze before corrections; probability", "sample -> blind review -> report"), 610, 1010, "#13866C"),
        Card("V5 QUALITY GATE", ("class/stratum targets + sample design", "pass / fail / not_evaluated"), 1160, 1010, "#13866C"),
        Card("HOLD + REPORT", ("missing audit / failed quality target", "no weak-label release"), 60, 1230, "#C17B13"),
        Card("C9 IMMUTABLE RELEASE", ("human subset or quality-gated silver", "manifest / provenance / dispositions"), 1160, 1230, "#13866C"),
    ]
    edges = [
        Edge("DATA INPUT", "C1 SNAPSHOT + EVIDENCE"),
        Edge("C0 APPROVED POLICY", "C2 PAIR BUNDLES"),
        Edge("C1 SNAPSHOT + EVIDENCE", "C2 PAIR BUNDLES"),
        Edge("C2 PAIR BUNDLES", "V0 INPUT GUARD"),
        Edge("V0 INPUT GUARD", "BLOCKED / FAILURE", label="invalid", label_at=(1400, 337)),
        Edge("V0 INPUT GUARD", "C3/C4 PROFILE + PROPOSE", label="valid", label_at=(1400, 555)),
        Edge("C3/C4 PROFILE + PROPOSE", "C5 VERIFIER V1-V4"),
        Edge("C5 VERIFIER V1-V4", "C7 BLIND REVIEW", label="review", label_at=(520, 639)),
        Edge("C7 BLIND REVIEW", "HUMAN REVISION"),
        Edge("C5 VERIFIER V1-V4", "ACCEPTED WEAK", label="binary + pass", label_at=(850, 777)),
        Edge("ACCEPTED WEAK", "C8 FROZEN POOL + AUDIT"),
        Edge("C8 FROZEN POOL + AUDIT", "V5 QUALITY GATE"),
        Edge("V5 QUALITY GATE", "C9 IMMUTABLE RELEASE", label="pass", label_at=(1400, 1215)),
        Edge("V5 QUALITY GATE", "HOLD + REPORT", ((1380, 1190), (1380, 1210), (280, 1210), (280, 1230)), "fail / insufficient", (620, 1204)),
        Edge("HUMAN REVISION", "C9 IMMUTABLE RELEASE", ((500, 880), (550, 880), (550, 1198), (1105, 1198), (1105, 1320), (1160, 1320))),
    ]
    render("flow-overview.svg", "Label Generation & Verification — Quality First", "Proposed offline pipeline. Technical failure is separate from unknown identity; journal covers all transitions.", cards, edges, height=1460)


def render_data():
    cards = [
        Card("SOURCE", ("PK source_id", "source_config_hash"), 60, 140),
        Card("SCOPE", ("PK scope_id", "restricted company mapping outside model"), 610, 140),
        Card("POLICY_VERSION", ("PK policy_version_id", "approval_status / config_hash"), 1160, 140, "#7953CA"),
        Card("RECORD_VIEW", ("PK record_view_id", "FK snapshot_id / source_id", "record_id / raw fields / group / split"), 60, 420),
        Card("DATA_SNAPSHOT", ("PK snapshot_id", "FK scope_id", "content_hash / split_manifest_hash"), 610, 420),
        Card("CANDIDATE_RUN", ("PK candidate_run_id", "FK snapshot_id / policy_version_id", "retrieval config_hash"), 1160, 420),
        Card("ATTRIBUTE", ("PK attribute_id", "FK record_view_id", "key / value / status / extractor_version"), 60, 700),
        Card("SOURCE_EVIDENCE", ("PK evidence_id", "FK record_view_id", "raw field / quote / [start,end)"), 610, 700),
        Card("PAIR_CONTEXT", ("PK pair_context_id", "FK candidate_run_id", "FK left_view_id / right_view_id", "pair_id / split / retrieval metadata"), 1160, 700),
        Card("ATTRIBUTE_EVIDENCE", ("PK/FK attribute_id", "PK/FK evidence_id", "same-view source spans only"), 60, 980),
    ]
    edges = [
        Edge("SOURCE", "RECORD_VIEW"), Edge("SCOPE", "DATA_SNAPSHOT"),
        Edge("POLICY_VERSION", "CANDIDATE_RUN"), Edge("DATA_SNAPSHOT", "RECORD_VIEW"),
        Edge("DATA_SNAPSHOT", "CANDIDATE_RUN"), Edge("RECORD_VIEW", "ATTRIBUTE"),
        Edge("RECORD_VIEW", "SOURCE_EVIDENCE", ((500, 510), (550, 510), (550, 790), (610, 790))),
        Edge("ATTRIBUTE", "ATTRIBUTE_EVIDENCE"),
        Edge("SOURCE_EVIDENCE", "ATTRIBUTE_EVIDENCE", ((830, 880), (830, 940), (280, 940), (280, 980))),
        Edge("CANDIDATE_RUN", "PAIR_CONTEXT"),
        Edge("RECORD_VIEW", "PAIR_CONTEXT", ((500, 550), (565, 550), (565, 650), (1105, 650), (1105, 790), (1160, 790)), "left/right view FKs", (770, 643)),
    ]
    render("erd-data.svg", "ERD A — Data, Evidence & Candidate Context", "Main parent-to-child references (1:N). Full fields/nullable constraints are in the logical ERD document.", cards, edges)


def render_labeling():
    cards = [
        Card("LABELING_RUN", ("PK labeling_run_id", "FK candidate_run_id", "frozen run/config hashes"), 60, 140),
        Card("PAIR_CONTEXT", ("PK pair_context_id", "record-view / policy context frozen"), 610, 140),
        Card("ACTOR", ("PK actor_id", "human / service / model", "roles: model cannot verify as human"), 1160, 140, "#7953CA"),
        Card("LABELING_ITEM", ("PK labeling_item_id", "FK labeling_run_id / pair_context_id", "unique item per run/context"), 60, 420),
        Card("PROPOSAL", ("PK proposal_id", "FK labeling_item_id", "judgment / evidence refs / versions"), 610, 420),
        Card("REVIEW_ROUND", ("PK review_round_id", "FK item / optional target revision", "purpose / blind_view_hash"), 1160, 420, "#13866C"),
        Card("JOURNAL_EVENT", ("PK event_id", "FK run / optional item / actor", "sequence / idempotency / payload hash"), 60, 700, "#7953CA"),
        Card("VERIFICATION", ("PK verification_id", "FK proposal_id", "V0-V4 checks / outcome / reasons"), 610, 700),
        Card("REVIEW_DECISION", ("PK review_decision_id", "FK review_round_id / reviewer_id", "judgment / evidence / missing keys"), 1160, 700, "#13866C"),
        Card("LABEL_REVISION", ("PK label_revision_id", "FK item / optional provenance pointers", "revision_no / judgment / workflow", "processing_disposition; history kept"), 610, 980),
        Card("ADJUDICATION", ("PK adjudication_id", "FK round / adjudicator", "input reviews / resolved judgment"), 1160, 980, "#13866C"),
    ]
    edges = [
        Edge("LABELING_RUN", "LABELING_ITEM"),
        Edge("PAIR_CONTEXT", "LABELING_ITEM", ((830, 320), (830, 370), (280, 370), (280, 420))),
        Edge("ACTOR", "REVIEW_DECISION", ((1600, 230), (1630, 230), (1630, 790), (1600, 790))),
        Edge("LABELING_ITEM", "PROPOSAL"),
        Edge("LABELING_ITEM", "JOURNAL_EVENT"), Edge("PROPOSAL", "VERIFICATION"),
        Edge("LABELING_ITEM", "REVIEW_ROUND", ((500, 550), (550, 550), (550, 650), (1105, 650), (1105, 510), (1160, 510))),
        Edge("REVIEW_ROUND", "REVIEW_DECISION"), Edge("REVIEW_DECISION", "ADJUDICATION"),
        Edge("VERIFICATION", "LABEL_REVISION"), Edge("ADJUDICATION", "LABEL_REVISION"),
    ]
    render("erd-labeling.svg", "ERD B — Proposals, Verification & Human Revisions", "Overview only: actor permission and conditional provenance are validated; no automatic promotion to gold.", cards, edges)


def render_audit():
    cards = [
        Card("LABELING_RUN", ("PK labeling_run_id", "frozen run/config context"), 60, 140),
        Card("AUDIT_POOL", ("PK pool_id", "FK labeling_run_id", "freeze_sequence / population_hash"), 610, 140),
        Card("LABEL_REVISION", ("PK label_revision_id", "exact frozen or released revision"), 1160, 140),
        Card("AUDIT_PLAN", ("PK audit_plan_id", "FK pool_id", "sampling / targets / interval method"), 60, 420),
        Card("POOL_MEMBER", ("PK pool_member_id", "FK pool_id / label_revision_id", "stratum_key; never corrected in place"), 610, 420),
        Card("REVIEW_ROUND", ("PK review_round_id", "FK item / frozen target revision", "blind calibration/final-audit task"), 1160, 420, "#13866C"),
        Card("QUALITY_RESULT", ("PK quality_result_id", "FK audit_plan_id", "pass / fail / not_evaluated"), 60, 700, "#13866C"),
        Card("AUDIT_SAMPLE", ("PK audit_sample_id", "FK plan / member / optional round", "selection_probability; no replacement"), 610, 700),
        Card("REVIEW_DECISION", ("PK review_decision_id", "FK round / reviewer", "unknown kept in quality accounting"), 1160, 700, "#13866C"),
        Card("LABEL_RELEASE", ("PK release_id", "FK run / optional quality_result_id", "silver requires passed scoped gate"), 60, 980, "#13866C"),
        Card("RELEASE_MEMBER", ("PK/FK release_id / label_revision_id", "label_tier / judgment / provenance", "no human/silver overlap per item"), 610, 980),
    ]
    edges = [
        Edge("LABELING_RUN", "AUDIT_POOL"), Edge("AUDIT_POOL", "POOL_MEMBER"),
        Edge("AUDIT_POOL", "AUDIT_PLAN", ((830, 320), (830, 370), (280, 370), (280, 420))),
        Edge("LABEL_REVISION", "POOL_MEMBER", ((1380, 320), (1380, 385), (1075, 385), (1075, 510), (1050, 510))),
        Edge("AUDIT_PLAN", "QUALITY_RESULT"), Edge("POOL_MEMBER", "AUDIT_SAMPLE"),
        Edge("AUDIT_PLAN", "AUDIT_SAMPLE", ((500, 510), (550, 510), (550, 790), (610, 790))),
        Edge("REVIEW_ROUND", "AUDIT_SAMPLE", ((1160, 510), (1105, 510), (1105, 790), (1050, 790))),
        Edge("REVIEW_ROUND", "REVIEW_DECISION"), Edge("QUALITY_RESULT", "LABEL_RELEASE"),
        Edge("LABEL_RELEASE", "RELEASE_MEMBER"),
        Edge("LABEL_REVISION", "RELEASE_MEMBER", ((1600, 230), (1630, 230), (1630, 1185), (830, 1185), (830, 1160))),
    ]
    render("erd-audit.svg", "ERD C — Frozen Audit Population & Label Release", "Main parent-to-child references (1:N). Corrections create revisions; frozen sample membership never follows current state.", cards, edges)


def main():
    render_flow()
    render_data()
    render_labeling()
    render_audit()


if __name__ == "__main__":
    main()
