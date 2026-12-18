"""Evaluate baseline versus all-five baseline + mmBERT on the 1,429-item catalog.

This uses the frozen Top-5 lists from the read-only baseline replay and calls the
real local joint matcher. It deliberately does not rebuild the catalog or call
the business database, so both arms receive exactly the same candidates.
"""
from __future__ import annotations

import argparse
import json
import time
import uuid
from pathlib import Path
from urllib.request import Request, urlopen


CHECKPOINT = "666a27b3d48bffd3d9fc762b61579c76f818aafa5a13e043025d2790f708978c"
MODEL_ID = "mmbert-joint-full-epoch3"


def load(path: Path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def sql_uuid_to_app(value: str) -> str:
    raw = bytearray(uuid.UUID(value).bytes)
    raw[0:4] = reversed(raw[0:4])
    raw[4:6] = reversed(raw[4:6])
    raw[6:8] = reversed(raw[6:8])
    return str(uuid.UUID(bytes=bytes(raw)))


def request_json(endpoint: str, payload: dict, timeout: float) -> dict:
    request = Request(
        endpoint.rstrip("/") + "/v1/joint-match",
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json", "X-Request-Timeout-Ms": "30000"},
        method="POST",
    )
    with urlopen(request, timeout=timeout) as response:
        if response.status != 200:
            raise RuntimeError(f"joint matcher HTTP {response.status}")
        return json.loads(response.read().decode("utf-8"))


def is_correct(query: dict, selected: str | None) -> bool:
    if query["expectedStatus"] == "SELECT":
        return selected is not None and selected in query["expectedMaterialGoodsIds"]
    return selected is None


def score(rows: list[dict], queries: dict[str, dict], selected_key: str):
    scored = [r for r in rows if r["queryId"] in queries]
    correct = sum(is_correct(queries[r["queryId"]], r[selected_key]) for r in scored)
    select = [r for r in scored if queries[r["queryId"]]["expectedStatus"] == "SELECT"]
    none = [r for r in scored if queries[r["queryId"]]["expectedStatus"] == "NONE"]
    select_correct = sum(is_correct(queries[r["queryId"]], r[selected_key]) for r in select)
    none_correct = sum(is_correct(queries[r["queryId"]], r[selected_key]) for r in none)
    return {
        "processed": len(scored),
        "correct": correct,
        "accuracy_pct": round(100 * correct / len(scored), 2) if scored else None,
        "select_queries": len(select),
        "select_correct": select_correct,
        "select_accuracy_pct": round(100 * select_correct / len(select), 2) if select else None,
        "select_returned_none": sum(r[selected_key] is None for r in select),
        "none_queries": len(none),
        "none_correct": none_correct,
        "none_accuracy_pct": round(100 * none_correct / len(none), 2) if none else None,
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--endpoint", default="http://127.0.0.1:8095")
    parser.add_argument("--split", choices=("dev", "test"), default="test")
    parser.add_argument("--batch", type=int, default=5)
    args = parser.parse_args()
    if args.batch < 1 or args.batch > 32:
        raise ValueError("batch must be in [1,32]")

    root = args.root
    dataset = load(root / "benchmark-queries.json")
    queries = {q["queryId"]: q for q in dataset if q["split"] == args.split}
    if len(queries) != len([q for q in dataset if q["split"] == args.split]):
        raise ValueError("duplicate query IDs")
    replay = load(root / "baseline-after-all.json")
    replay_rows = {r["queryId"]: r for r in replay["rows"]}
    if set(queries) - set(replay_rows):
        raise ValueError("baseline replay is missing queries")
    catalog = load(root / "catalog-after.json")
    units = {sql_uuid_to_app(c["id_db"]): c.get("unit") for c in catalog}

    with urlopen(args.endpoint.rstrip("/") + "/health/ready", timeout=10) as response:
        ready = json.loads(response.read().decode("utf-8"))
    if ready.get("status") != "READY" or ready.get("model_id") != MODEL_ID:
        raise RuntimeError(f"unexpected model readiness: {ready}")
    if ready.get("checkpoint_sha256") != CHECKPOINT:
        raise RuntimeError("checkpoint mismatch")

    rows = []
    ordered = [replay_rows[qid] for qid in queries]
    for start in range(0, len(ordered), args.batch):
        chunk = ordered[start : start + args.batch]
        groups = []
        for row in chunk:
            candidates = row["top5"]
            if len(candidates) != 5 or len({c["id"] for c in candidates}) != 5:
                raise ValueError(f"invalid shortlist for {row['queryId']}")
            groups.append(
                {
                    "query_id": row["queryId"],
                    "query": {"name": row["query"]},
                    "candidates": [
                        {"id": c["id"], "name": c["name"], "unit": units.get(c["id"])}
                        for c in candidates
                    ],
                }
            )
        response = request_json(args.endpoint, {"schema_version": "joint-match.v1", "groups": groups}, 35)
        if response.get("schema_version") != "joint-match.v1":
            raise ValueError("response schema mismatch")
        by_id = {r.get("query_id"): r for r in response.get("results", [])}
        if set(by_id) != {r["queryId"] for r in chunk}:
            raise ValueError("response query IDs/order mismatch")
        for row in chunk:
            result = by_id[row["queryId"]]
            if result.get("model_id") != MODEL_ID or result.get("checkpoint_sha256") != CHECKPOINT:
                raise ValueError(f"model identity mismatch for {row['queryId']}")
            if result.get("candidate_ids") != [c["id"] for c in row["top5"]]:
                raise ValueError(f"candidate order mismatch for {row['queryId']}")
            if result.get("failure_reason"):
                raise RuntimeError(f"inference failure for {row['queryId']}: {result['failure_reason']}")
            selected_index = result.get("selected_index")
            selected = None if selected_index is None else row["top5"][selected_index]["id"]
            rows.append(
                {
                    "queryId": row["queryId"],
                    "baselineSelected": row.get("baselineSelectedMaterialId"),
                    "mmbertSelected": selected,
                    "rawDecision": result.get("raw_decision"),
                    "selectedIndex": selected_index,
                }
            )
        if (start + len(chunk)) % 100 < args.batch or start + len(chunk) == len(ordered):
            print(f"completed {start + len(chunk)}/{len(ordered)}", flush=True)

    result = {
        "schema": "history-synthetic-mmbert-evaluation.v1",
        "catalog_count": len(catalog),
        "split": args.split,
        "query_count": len(rows),
        "model_id": MODEL_ID,
        "checkpoint_sha256": CHECKPOINT,
        "routing": "all-five; ConfidenceGate disabled; same stored Top-5 for both arms",
        "baseline": score(rows, queries, "baselineSelected"),
        "baseline_plus_mmbert": score(rows, queries, "mmbertSelected"),
        "rows": rows,
    }
    result["delta_accuracy_pp"] = round(
        result["baseline_plus_mmbert"]["accuracy_pct"] - result["baseline"]["accuracy_pct"], 2
    )
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: result[k] for k in ("catalog_count", "query_count", "baseline", "baseline_plus_mmbert", "delta_accuracy_pp")}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
