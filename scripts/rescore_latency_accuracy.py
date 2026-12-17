"""Score saved gRPC acceptance responses against the existing paired dataset.

Read-only with respect to source runs. No inference, retrieval or new labels.
"""

import argparse
import csv
import hashlib
import json
import uuid
from collections import Counter, defaultdict
from pathlib import Path

SOURCE_NAMESPACE = uuid.UUID("e16d36ed-7730-4e54-9547-0ede5e2ec89e")


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def canonical(value):
    return str(value).strip().lower() if value else None


def score(paired, measured, output):
    require(not output.exists(), "Use a new output directory")
    protocol = read(paired / "protocol.json")
    verification = read(paired / "verification.json")
    require(verification["passed"], "Paired source was not verified")
    for name, expected in verification["output_hashes"].items():
        require(sha256(paired / name) == expected, f"Changed paired artifact: {name}")
    measured_hashes = read(measured / "hashes.json")
    for name in ("catalog.json", "queries.json", "source-groups.json"):
        matches = [v for k, v in measured_hashes.items() if Path(k).name == name]
        require(matches == [sha256(paired / name)], f"Different measured input: {name}")
    checkpoints = [v for k, v in measured_hashes.items() if Path(k).name == "matcher.pt"]
    require(checkpoints == [protocol["checkpoint_sha256"]], "Checkpoint mismatch")
    require(read(measured / "acceptance.json")["passed"], "Latency acceptance failed")

    with (paired / "test-query-comparison.csv").open(encoding="utf-8-sig", newline="") as f:
        source_rows = list(csv.DictReader(f))
    source = {r["query_id"]: r for r in source_rows}
    require(len(source_rows) == len(source) == 740, "Expected 740 unique test queries")
    original_groups = {g["query_id"]: g for g in read(paired / "source-groups.json")}
    require(set(source) <= set(original_groups), "Missing original dataset groups")
    for qid, row in source.items():
        group = original_groups[qid]
        require(group["suite"] == row["suite"], "Dataset split mismatch")
        require(len(group["candidates"]) == 5 and type(group["target"]) is int
                and group["target"] in range(6), "Invalid source group")
        if group["target"] < 5:
            expected = str(uuid.uuid5(SOURCE_NAMESPACE, group["candidates"][group["target"]]["id"]))
            require(row["source_label"] == "SELECT" and canonical(row["gold_id"]) == expected,
                    "Original gold ID mismatch")
        else:
            require(row["source_label"] == "NONE", "Original NONE label mismatch")
    observed = defaultdict(dict)
    observed_shortlists = defaultdict(dict)
    repetitions = Counter()
    request_ids = set()
    order_differences = set()
    set_differences = set()
    measured_requests = 0
    trace = measured / "request-results.jsonl"
    trace_before = sha256(trace)
    for line in trace.open(encoding="utf-8-sig"):
        request = json.loads(line)
        if request["phase"] != "warm":
            continue
        arm = request["config"]
        require(arm in ("baseline", "mmbert"), "Unknown arm")
        require(request["request_id"] not in request_ids, "Duplicate request ID")
        request_ids.add(request["request_id"])
        require(request["status"] == "OK" and request["full_path"], "Incomplete request")
        require(not any(request[k] for k in ("error", "timeout", "fallback")), "Infrastructure failure")
        qids = request["query_ids"]
        response = request["response"]
        require([r["query_id"] for r in response] == qids, "Response order mismatch")
        events = [e for e in request["events"] if e["stage"] == "shortlists"]
        require(len(events) == 1, "Missing or duplicate shortlist event")
        shortlists = events[0]["ids"]
        require(len(shortlists) == len(response) == request["query_count"], "Query count mismatch")
        if arm == "mmbert":
            require(request["inference_completed"] == len(qids), "Incomplete model inference")
        else:
            require(request["inference_requested"] == request["inference_completed"] == 0,
                    "Baseline called the model")
        for qid, result, ids in zip(qids, response, shortlists):
            require(qid in source, "Unexpected query")
            ids = [canonical(x) for x in ids]
            require(len(ids) == len(set(ids)) == 5, "Invalid five-candidate shortlist")
            original = [canonical(c["id"]) for c in json.loads(source[qid]["baseline_top5"])]
            if ids != original:
                order_differences.add(qid)
            if set(ids) != set(original):
                set_differences.add(qid)
            require(qid not in observed_shortlists[arm] or observed_shortlists[arm][qid] == ids,
                    "Shortlist changed across measured requests")
            observed_shortlists[arm][qid] = ids
            selected = canonical(result["selected_id"])
            require(selected is None or selected in ids, "Selected ID outside shortlist")
            require(result["status"] == ("SUGGESTED" if selected else "UNMATCHED"),
                    "Status and decision disagree")
            if arm == "baseline":
                require(selected == ids[0], "Baseline is not Top-1")
            require(qid not in observed[arm] or observed[arm][qid] == selected,
                    "Decision changed across measured requests")
            observed[arm][qid] = selected
            repetitions[(arm, qid, request["batch_size"])] += 1
        measured_requests += 1
    require(sha256(trace) == trace_before, "Trace changed while scoring")
    require(set(observed) == {"baseline", "mmbert"}, "Missing arm")
    for arm in observed:
        require(set(observed[arm]) == set(source), "Missing test queries")
        for qid in source:
            require(all(repetitions[(arm, qid, b)] == 3 for b in (1, 5, 20)),
                    "Expected three complete rounds for each batch size")
    require(observed_shortlists["baseline"] == observed_shortlists["mmbert"],
            "The two arms did not use the same ordered shortlists")

    details = []
    saved_decision_differences = Counter()
    for qid, row in source.items():
        item = {k: row[k] for k in ("suite", "query_id", "source_label", "gold_id", "label_status")}
        ids = observed_shortlists["baseline"][qid]
        original = original_groups[qid]
        negatives = {str(uuid.uuid5(SOURCE_NAMESPACE, c["id"])) for c in original["candidates"]}
        if row["source_label"] == "NONE":
            # NONE labels describe only the five candidates originally annotated.
            # Recompute applicability against the measured shortlist, never inherit it.
            item["label_status"] = ("known_negative_shortlist" if set(ids) <= negatives
                                    else "unjudged_changed_none")
        item["gold_in_measured_top5"] = (canonical(row["gold_id"]) in ids
                                         if row["source_label"] == "SELECT" else None)
        for arm in ("baseline", "mmbert"):
            selected = observed[arm][qid]
            if selected != canonical(row[f"{arm}_selected_id"]):
                saved_decision_differences[arm] += 1
            if row["source_label"] == "SELECT":
                correct = selected == canonical(row["gold_id"])
            elif item["label_status"] == "known_negative_shortlist":
                correct = selected is None
            else:
                correct = None
            item[f"{arm}_selected_id"] = selected
            item[f"{arm}_correct"] = correct
        details.append(item)

    populations = {
        "test500_select": [x for x in details if x["suite"] == "test500" and x["source_label"] == "SELECT"],
        "hard240_select": [x for x in details if x["suite"] == "hard240" and x["source_label"] == "SELECT"],
        "verified_none": [x for x in details if x["label_status"] == "known_negative_shortlist"],
        "all_scored": [x for x in details if x["baseline_correct"] is not None],
    }
    summary = {
        "boundary": "Final selected ID/NONE in measured gRPC response; each test query scored once",
        "routing": "All-five; ConfidenceGate disabled",
        "processed": len(details),
        "scored": len(populations["all_scored"]),
        "unscored": sum(x["baseline_correct"] is None for x in details),
        "warm_requests_verified": measured_requests,
        "observations_per_query_per_arm": 9,
        "candidate_set_difference_queries": len(set_differences),
        "candidate_order_difference_queries": len(order_differences),
        "measured_vs_saved_decision_differences": dict(saved_decision_differences),
        "populations": {},
        "source_hashes": {"paired_protocol": sha256(paired / "protocol.json"),
                          "measured_trace": trace_before, "script": sha256(Path(__file__))},
    }
    for name, items in populations.items():
        summary["populations"][name] = {
            arm: {"total": len(items), "correct": sum(x[f"{arm}_correct"] for x in items),
                  "accuracy_pct": 100 * sum(x[f"{arm}_correct"] for x in items) / len(items)}
            for arm in ("baseline", "mmbert")
        }
    positives = populations["test500_select"] + populations["hard240_select"]
    summary["select_decisions"] = {
        arm: {"correct": sum(x[f"{arm}_correct"] for x in positives),
              "wrong_code": sum(x[f"{arm}_selected_id"] is not None and not x[f"{arm}_correct"] for x in positives),
              "returned_none": sum(x[f"{arm}_selected_id"] is None for x in positives)}
        for arm in ("baseline", "mmbert")
    }
    summary["paired_select"] = {
        "repaired": sum(not x["baseline_correct"] and x["mmbert_correct"] for x in positives),
        "damaged": sum(x["baseline_correct"] and not x["mmbert_correct"] for x in positives),
    }
    summary["retrieval"] = {
        suite: {"select_queries": len(items),
                "gold_in_top5": sum(x["gold_in_measured_top5"] for x in items)}
        for suite, items in (("test500", populations["test500_select"]),
                             ("hard240", populations["hard240_select"]))
    }
    output.mkdir(parents=True)
    (output / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    with (output / "query-comparison.csv").open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(details[0]))
        writer.writeheader()
        writer.writerows(details)
    print(json.dumps(summary, ensure_ascii=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--paired", type=Path, required=True)
    parser.add_argument("--measured", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    score(args.paired, args.measured, args.output)
