"""Finalize a completed LiveGrpcLatencyHarness run using server request IDs and latency logs."""
from __future__ import annotations
import argparse
import csv
import json
import math
import statistics
from pathlib import Path

from live_grpc_latency_report import cell_resources, dump, engine_timings, percentiles, rows


def main(run: Path):
    requests = rows(run / "requests.jsonl")
    cells = rows(run / "cells.jsonl")
    accounting = json.loads((run / "server-cell-accounting.json").read_text(encoding="utf-8"))
    resources = rows(run / "resources.jsonl")
    server_ids = {sid for value in accounting.values() for sid in value.get("serverRequestIds", [])}
    timings = engine_timings(server_ids, run / "engine-latency.log")
    summary = {
        "scope": "running local gRPC Engine with dev,adaptive,do-an and live company snapshot",
        "correlation": "cell-level accounting: Engine RPC begin time and client cell interval; every server requestId has a complete adaptive decision trace",
        "workload": 120,
        "clientRequests": len(requests),
        "warmupRequestsExcluded": sum(1 for r in requests if r["phase"] == "warmup"),
        "grpcErrors": sum(r["status"] != "OK" for r in requests),
        "configurationUnchangedDuringSampling": json.loads((run / "effective-config-before.json").read_text())
            == json.loads((run / "effective-config-after.json").read_text()),
        "historyLimitation": "Verbose history was truncated during measurement. Raw client timings and complete Engine latency/adaptive traces were preserved. Completion is verified at cell level, without inventing individual client-to-server request mappings.",
        "fullPathCorrelation": all(v["allClientRequestsVerifiedFullPath"] for v in accounting.values()),
        "cells": [],
    }
    for cell in cells:
        key = cell["cell"]
        data = [r for r in requests if r["cell"] == key]
        acc = accounting[key]
        if not acc["allClientRequestsVerifiedFullPath"] or len(data) != cell["samples"] or \
            sum(r["queryCount"] for r in data) != acc["serverQueryCount"]:
            raise ValueError("Incomplete or mixed client/server accounting: " + key)
        wall = cell["wallSeconds"]
        latencies = [r["totalMs"] for r in data]
        full = latencies if acc["allClientRequestsVerifiedFullPath"] else []
        item = {
            "cell": key, "phase": cell["phase"], "batch": cell["batchSize"], "concurrency": cell["concurrency"],
            "requests": len(data), "fullPathRequests": acc["fullPathServerRequests"],
            "grpcErrors": sum(r["status"] != "OK" for r in data), "fallbackRequests": acc["fallbackRequests"],
            "queryCount": acc["serverQueryCount"], "wallSeconds": wall,
            "requestPerSecond": len(data) / wall if wall else None,
            "completedQueryPerSecond": acc["serverQueryCount"] / wall if wall else None,
            "mmbertRequestedQueries": acc["mmbertRequestedQueries"],
            "mmbertCompletedQueries": acc["mmbertCompletedQueries"],
            "mmbertCallRate": acc["mmbertRequestedQueries"] / acc["serverQueryCount"] if acc["serverQueryCount"] else None,
            "decisions": acc["decisions"], "latencyAllRequests": percentiles(latencies),
            "latencyFullPath": percentiles(full),
            "componentTimings": {}, "resourceObservations": cell_resources(resources, [cell]),
        }
        for component in ("retrieval_ms", "java_wait_ms", "python_queue_ms", "python_inference_ms"):
            values = [v for r in acc["serverRequestIds"] for v in timings.get(r, {}).get(component, [])]
            item["componentTimings"][component] = percentiles(values)
        item["componentTimings"]["note"] = "Python queue/inference are per HTTP chunk; percentiles are not additive"
        summary["cells"].append(item)
    summary["decisionTotals"] = {}
    for cell in summary["cells"]:
        for key, value in cell["decisions"].items(): summary["decisionTotals"][key] = summary["decisionTotals"].get(key, 0) + value
    dump(run / "summary-final.json", summary)
    with (run / "latency-final.csv").open("w", newline="", encoding="utf-8-sig") as target:
        writer = csv.writer(target)
        writer.writerow(["cell", "phase", "batch", "concurrency", "full_path_requests", "requests", "p50_ms", "p95_ms", "completed_query_s", "mmbert_call_rate", "grpc_errors", "fallback_requests"])
        for cell in summary["cells"]:
            writer.writerow([cell["cell"], cell["phase"], cell["batch"], cell["concurrency"], cell["fullPathRequests"], cell["requests"],
                cell["latencyFullPath"]["p50Ms"], cell["latencyFullPath"]["p95Ms"], cell["completedQueryPerSecond"], cell["mmbertCallRate"], cell["grpcErrors"], cell["fallbackRequests"]])
    report = ["# Đo độ trễ luồng local", "",
        "Phép đo gọi trực tiếp Engine gRPC local tại `127.0.0.1:9095`, dùng profile `dev,adaptive,do-an`, "
        "ConfidenceGate entropy và mmBERT epoch3. Workload gồm 120 mô tả khác nhau từ history của công ty đang thử; "
        "danh mục snapshot có 1.309 VTHH. Giữ history logging và cấu hình serving. "
        "Kiểm chứng số request/query trong từng ô bằng thời điểm bắt đầu RPC ở log Engine và khoảng thời gian của ô client; "
        "mỗi server requestId phải có đủ trace quyết định. Đây là đối chiếu theo ô, không gán giả clientRequestId vào server requestId.", "",
        "Warm-up tối thiểu 30 request và 30 giây, cộng 5 request trước mỗi ô, được loại khỏi thống kê. "
        "Đo batch 1/5/20 ở concurrency 1 qua ba lượt; sau đó batch 5 ở concurrency 1/2/4, "
        "mỗi ô 180 giây, closed-loop, deadline 30 giây và không retry.", "",
        "| Ô đo | Batch | Đồng thời | Đủ luồng/tổng | P50 (ms) | P95 (ms) | Query/s hoàn tất | Tỷ lệ gọi mmBERT | Lỗi gRPC | Fallback |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for cell in summary["cells"]:
        f = lambda value: "—" if value is None else f"{value:.2f}"
        report.append(f"| {cell['cell']} | {cell['batch']} | {cell['concurrency']} | {cell['fullPathRequests']}/{cell['requests']} | "
            f"{f(cell['latencyFullPath']['p50Ms'])} | {f(cell['latencyFullPath']['p95Ms'])} | {f(cell['completedQueryPerSecond'])} | "
            f"{cell['mmbertCallRate'] * 100:.2f}% | {cell['grpcErrors']} | {cell['fallbackRequests']} |")
    report += ["", f"Tổng quyết định server: `{json.dumps(summary['decisionTotals'], ensure_ascii=False)}`.",
        "P50/P95 chính tính trên các ô đã khớp đầy đủ số request/query giữa hai phía và không có fallback. NONE là quyết định hợp lệ của model; "
        "timeout/fallback được tách riêng. Percentile thành phần Python tính theo HTTP chunk và không cộng để suy ra percentile toàn luồng.", "",
        "File history chi tiết bị cắt giữa lúc đo; raw timing ở client cùng log latency và trace quyết định ở Engine vẫn đầy đủ và được giữ trong artifact. "
        "Do đó không phục hồi ánh xạ từng query/shortlist cho phần history đã mất, nhưng kiểm chứng được số request hoàn tất và mọi quyết định trong từng ô. "
        "CPU/RAM bắt đầu lấy mẫu từ giữa ô tải concurrency 1; không nội suy tài nguyên cho các ô trước đó.", "",
        "Kết quả chỉ phản ánh máy local, gRPC local, catalog snapshot của một công ty và workload history hiện tại; "
        "không suy ra latency production hoặc chất lượng matching."]
    (run / "report-final.md").write_text("\n".join(report) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(); parser.add_argument("--run", type=Path, required=True)
    main(parser.parse_args().run.resolve())
