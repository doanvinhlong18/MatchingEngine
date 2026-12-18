"""Replay the do-an ConfidenceGate over a live all-five mmBERT evaluation.

The retrieval shortlist and mmBERT decisions are frozen in separate artifacts.
This script only applies the serving gate and scores the resulting integrated
arm against the synthetic history labels.  It never fits a policy or changes
the baseline/model predictions.
"""
from __future__ import annotations

import argparse
import collections
import json
import math
from pathlib import Path


def load(path: Path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def entropy(scores: list[float], temperature: float) -> float:
    if len(scores) != 5 or temperature <= 0:
        raise ValueError("gate entropy requires five scores and a positive temperature")
    weights = [math.exp((score - scores[0]) / temperature) for score in scores]
    total = sum(weights)
    return -sum((weight / total) * math.log(weight / total)
                for weight in weights if weight > 0) / math.log(5)


def gate_route(row: dict, temperature: float, maximum_entropy: float) -> str:
    """Return baseline, mmbert, or deterministic_abstention."""
    features = row["features"]
    top5 = row["top5"]
    if row.get("reason") == "unique_literal_exact":
        return "baseline"
    if row.get("reason") == "all_candidates_attribute_conflict" or len(top5) < 5:
        return "deterministic_abstention"
    scores = features.get("baselineScores", [])
    valid = (
        len(scores) == 5
        and all(math.isfinite(value) and 0 <= value <= 1 for value in scores)
        and all(left >= right for left, right in zip(scores, scores[1:]))
        and scores[0] > scores[1]
        and features.get("semanticAvailable") is True
        and features.get("hardConflict") is False
        and features.get("exactCount") == 0
        and features.get("candidateCount", 0) >= 5
        and features.get("branchAgreement") is True
        and (
            features.get("nameAnchorMatch") is True
            or (features.get("modelOnlyQuery") is True
                and features.get("modelCodeAgreement") is True)
        )
    )
    if valid and entropy(scores, temperature) <= maximum_entropy:
        return "baseline"
    return "mmbert"


def correct(query: dict, selected: str | None) -> bool:
    if query["expectedStatus"] == "SELECT":
        return selected is not None and selected in query["expectedMaterialGoodsIds"]
    return selected is None


def metrics(queries: dict[str, dict], selected: dict[str, str | None]) -> dict:
    def count(status: str | None = None):
        return [qid for qid, query in queries.items()
                if status is None or query["expectedStatus"] == status]

    all_ids = count()
    select_ids = count("SELECT")
    none_ids = count("NONE")
    correct_all = sum(correct(queries[qid], selected[qid]) for qid in all_ids)
    correct_select = sum(correct(queries[qid], selected[qid]) for qid in select_ids)
    correct_none = sum(correct(queries[qid], selected[qid]) for qid in none_ids)
    return {
        "processed": len(all_ids),
        "correct": correct_all,
        "accuracy_pct": round(100 * correct_all / len(all_ids), 2),
        "select_queries": len(select_ids),
        "select_correct": correct_select,
        "select_accuracy_pct": round(100 * correct_select / len(select_ids), 2),
        "select_returned_none": sum(selected[qid] is None for qid in select_ids),
        "none_queries": len(none_ids),
        "none_correct": correct_none,
        "none_accuracy_pct": round(100 * correct_none / len(none_ids), 2),
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, required=True,
                        help="history-catalog-supplement directory")
    parser.add_argument("--mmbert", type=Path, required=True,
                        help="all-five live mmBERT summary.json")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--temperature", type=float, default=0.05)
    parser.add_argument("--max-entropy", type=float, default=0.74)
    args = parser.parse_args()
    if not 0 < args.temperature or not 0 <= args.max_entropy < 1:
        raise ValueError("invalid gate policy")

    root = args.root
    dataset = load(root / "benchmark-queries.json")
    queries = {q["queryId"]: q for q in dataset if q["split"] == "test"}
    baseline = {r["queryId"]: r for r in load(root / "baseline-after-all.json")["rows"]
                if r["queryId"] in queries}
    mmbert_summary = load(args.mmbert)
    mmbert_rows = {r["queryId"]: r for r in mmbert_summary["rows"]}
    if set(queries) != set(baseline) or set(queries) != set(mmbert_rows):
        raise ValueError("baseline/mmBERT artifacts do not cover the same test queries")
    if mmbert_summary.get("catalog_count") != 1429:
        raise ValueError("expected the 1,429-item catalog")
    if mmbert_summary.get("routing") != "all-five; ConfidenceGate disabled; same stored Top-5 for both arms":
        raise ValueError("mmBERT artifact is not the required all-five run")

    routing = {}
    baseline_selected = {}
    all_five_selected = {}
    gated_selected = {}
    rows = []
    for qid, query in queries.items():
        base = baseline[qid]
        model = mmbert_rows[qid]
        expected_ids = [candidate["id"] for candidate in base["top5"]]
        if model.get("mmbertSelected") is not None and model["mmbertSelected"] not in expected_ids:
            raise ValueError(f"mmBERT selected an ID outside the stored shortlist: {qid}")
        route = gate_route(base, args.temperature, args.max_entropy)
        b = base.get("baselineSelectedMaterialId")
        m = model.get("mmbertSelected")
        selected = b if route == "baseline" else None if route == "deterministic_abstention" else m
        routing[qid] = route
        baseline_selected[qid] = b
        all_five_selected[qid] = m
        gated_selected[qid] = selected
        rows.append({
            "queryId": qid,
            "expectedStatus": query["expectedStatus"],
            "baselineSelected": b,
            "mmbertSelected": m,
            "gateRoute": route,
            "gatedSelected": selected,
            "baselineCorrect": correct(query, b),
            "mmbertCorrect": correct(query, m),
            "gatedCorrect": correct(query, selected),
        })

    baseline_metrics = metrics(queries, baseline_selected)
    all_five_metrics = metrics(queries, all_five_selected)
    gated_metrics = metrics(queries, gated_selected)
    transitions = collections.Counter(
        ("baseline_correct_to_gate_correct" if row["baselineCorrect"] and row["gatedCorrect"]
         else "baseline_correct_to_gate_wrong" if row["baselineCorrect"]
         else "baseline_wrong_to_gate_correct" if row["gatedCorrect"]
         else "baseline_wrong_to_gate_wrong") for row in rows
    )
    result = {
        "schema": "history-synthetic-gated-mmbert-evaluation.v1",
        "catalog_count": 1429,
        "split": "test",
        "query_count": len(rows),
        "policy": {
            "temperature": args.temperature,
            "max_normalized_entropy": args.max_entropy,
            "source": "do-an ConfidenceGate policy replay",
        },
        "baseline": baseline_metrics,
        "baseline_plus_mmbert_all_five": all_five_metrics,
        "baseline_plus_confidence_gate_mmbert": gated_metrics,
        "delta_gate_vs_baseline_accuracy_pp": round(
            gated_metrics["accuracy_pct"] - baseline_metrics["accuracy_pct"], 2
        ),
        "delta_all_five_vs_baseline_accuracy_pp": round(
            all_five_metrics["accuracy_pct"] - baseline_metrics["accuracy_pct"], 2
        ),
        "routing": dict(collections.Counter(routing.values())),
        "transitions_baseline_to_gate": dict(transitions),
        "mmbert_artifact": str(args.mmbert),
        "labels": "history-derived synthetic; not independently human adjudicated",
        "rows": rows,
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: result[k] for k in (
        "catalog_count", "query_count", "policy", "baseline",
        "baseline_plus_mmbert_all_five", "baseline_plus_confidence_gate_mmbert",
        "delta_gate_vs_baseline_accuracy_pp", "delta_all_five_vs_baseline_accuracy_pp",
        "routing", "transitions_baseline_to_gate")}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
