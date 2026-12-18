"""Resources and reports for the external LiveGrpcLatencyHarness. No serving changes."""
from __future__ import annotations
import argparse
import collections
import csv
import datetime as dt
import gzip
import hashlib
import json
import math
import re
from pathlib import Path
import statistics
import subprocess
import time
import urllib.request

from run_latency_benchmark import process_resources

ROOT = Path(__file__).resolve().parents[1]
DOCKER = r"C:\Users\Admin\AppData\Local\Programs\DockerDesktop\resources\bin\docker.exe"
CONTAINERS = ["material-goods-matching-inference-joint-matcher-1", "material-goods-search-local-elasticsearch-1"]


def dump(path, value):
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")


def rows(path):
    if not path.exists():
        return []
    return [json.loads(line) for line in path.read_text(encoding="utf-8-sig").splitlines() if line.strip()]


def get(url):
    with urllib.request.urlopen(url, timeout=5) as response:
        return json.load(response)


def config_snapshot():
    fields = ["mode", "read-alias", "physical-index", "embedding.provider", "embedding.model-id",
              "attributes.enabled", "adaptive.gate-policy-file", "adaptive.history-log-enabled",
              "joint-matcher.model-id", "joint-matcher.request-timeout", "joint-matcher.concurrency",
              "joint-matcher.batch-size", "online-evaluation.enabled"]
    config = {"activeProfiles": get("http://127.0.0.1:8084/management/info")["activeProfiles"]}
    for field in fields:
        config[field] = get("http://127.0.0.1:8084/management/env/material-matching.search." + field).get("property", {}).get("value")
    config["python_ready"] = get("http://127.0.0.1:8095/health/ready")
    return config


def sample(run, engine_pid, client_pid):
    dump(run / "effective-config-before.json", config_snapshot())
    try:
        result = subprocess.run([DOCKER, "inspect", *CONTAINERS], capture_output=True, text=True, timeout=15, check=True)
        containers = json.loads(result.stdout)
        dump(run / "containers.json", [{"name": c["Name"], "id": c["Id"], "image": c["Image"],
              "memoryLimit": c["HostConfig"]["Memory"], "nanoCpus": c["HostConfig"]["NanoCpus"],
              "modelEnvironment": [v for v in c["Config"]["Env"] if v.startswith("MODEL_")]}
              for c in containers])
    except Exception as error:
        dump(run / "container-inspect-error.json", {"error": str(error)})
    with (run / "resources.jsonl").open("x", encoding="utf-8") as out:
        while process_resources(client_pid) is not None:
            row = {"epochMs": time.time() * 1000, "engine": process_resources(engine_pid),
                   "client": process_resources(client_pid)}
            try:
                result = subprocess.run([DOCKER, "stats", "--no-stream", "--format", "{{json .}}", *CONTAINERS],
                                        capture_output=True, text=True, timeout=10, check=True)
                row["containers"] = [json.loads(line) for line in result.stdout.splitlines() if line.strip()]
            except Exception as error:
                row["resourceError"] = str(error)
            out.write(json.dumps(row) + "\n"); out.flush()
            time.sleep(3)
    try:
        dump(run / "effective-config-after.json", config_snapshot())
    except Exception as error:
        dump(run / "configuration-error.json", {"error": str(error)})


def percentiles(values):
    ordered = sorted(values)
    if not ordered:
        return {"samples": 0, "p50Ms": None, "p95Ms": None}
    result = {"samples": len(ordered), "p50Ms": ordered[math.ceil(len(ordered) * .5) - 1],
              "p95Ms": ordered[math.ceil(len(ordered) * .95) - 1]}
    if len(ordered) >= 1000:
        result["p99Ms"] = ordered[math.ceil(len(ordered) * .99) - 1]
    return result


def epoch_ms(timestamp):
    return dt.datetime.fromisoformat(timestamp.replace("Z", "+00:00")).timestamp() * 1000


def read_history(run, start, end):
    grouped = collections.defaultdict(lambda: {"grpc": [], "adaptive": [], "httpAttempts": 0})
    output = run / "server-history.jsonl"
    with output.open("w", encoding="utf-8") as saved:
        for path in sorted((ROOT / "logs").glob("material-adaptive-history*.jsonl*")):
            if path.stat().st_mtime * 1000 < start:
                continue
            opener = gzip.open if path.suffix == ".gz" else open
            with opener(path, "rt", encoding="utf-8-sig") as source:
                for line in source:
                    try:
                        event = json.loads(line)
                        when = epoch_ms(event["timestamp"])
                    except (ValueError, KeyError):
                        continue
                    if not start - 1000 <= when <= end + 5000:
                        continue
                    kind = event.get("eventType")
                    request_id = event.get("requestId")
                    if not request_id:
                        continue
                    saved.write(line if line.endswith("\n") else line + "\n")
                    group = grouped[request_id]
                    if kind == "GRPC_RESULT":
                        group["grpc"].append(event)
                    elif kind == "ADAPTIVE_QUERY":
                        group["adaptive"].append({"queryIndex": event["queryIndex"], "decision": event.get("decision"),
                            "fallback": event.get("fallback"), "model": {k: event.get("model", {}).get(k)
                                for k in ("requested", "completed", "rawDecision", "failure")}})
                    elif kind == "MMBERT_HTTP_ATTEMPT":
                        group["httpAttempts"] += 1
    return grouped


def enrich(requests, history):
    by_queries = collections.defaultdict(list)
    for server_id, group in history.items():
        if not group["grpc"]:
            continue
        ordered = sorted(group["grpc"], key=lambda r: r["queryIndex"])
        group["endEpochMs"] = max(epoch_ms(r["timestamp"]) for r in ordered)
        group["serverRequestId"] = server_id
        by_queries[tuple(r["queryText"] for r in ordered)].append(group)
    used = set()
    for row in requests:
        matches = [g for g in by_queries[tuple(row["queries"])] if g["serverRequestId"] not in used
                   and row["startEpochMs"] - 100 <= g["endEpochMs"] <= row["endEpochMs"] + 1000]
        row["historyMatched"] = len(matches) == 1
        if len(matches) != 1:
            row["historyMatchCandidates"] = len(matches)
            row["fullPath"] = False
            continue
        group = matches[0]; used.add(group["serverRequestId"])
        row["serverRequestId"] = group["serverRequestId"]
        outcomes = group["adaptive"]
        row["baselineQueries"] = sum(r["decision"] == "BASELINE_SELECTED" for r in outcomes)
        row["mmbertRequestedQueries"] = sum(bool(r["model"].get("requested")) for r in outcomes)
        row["mmbertCompletedQueries"] = sum(bool(r["model"].get("completed")) for r in outcomes)
        row["modelNoneQueries"] = sum(r["model"].get("rawDecision") == "NONE" for r in outcomes)
        row["fallbackQueries"] = sum(bool(r.get("fallback")) for r in group["grpc"])
        row["decisions"] = dict(collections.Counter(r["decision"] for r in outcomes))
        row["modelFailures"] = dict(collections.Counter(r["model"]["failure"] for r in outcomes if r["model"].get("failure")))
        row["fullPath"] = (row["status"] == "OK" and len(outcomes) == row["queryCount"]
            and row["fallbackQueries"] == 0 and row["mmbertRequestedQueries"] == row["mmbertCompletedQueries"])
    return used


def engine_timings(server_ids, snapshot=None):
    result = collections.defaultdict(lambda: collections.defaultdict(list))
    paths = [snapshot] if snapshot is not None else sorted((ROOT / "logs").glob("material-match-latency*.log*"))
    for path in paths:
        opener = gzip.open if path.suffix == ".gz" else open
        with opener(path, "rt", encoding="utf-8-sig") as stream:
            for line in stream:
                match = re.search(r"requestId=([\w-]+).*?stage=(\w+)", line)
                if not match or match[1] not in server_ids:
                    continue
                request_id, stage = match.groups()
                if stage == "joint_python_timing":
                    timing = re.search(r"kind=(\w+).*?valueMs=([\d.]+)", line)
                    if timing:
                        result[request_id]["python_" + timing[1]].append(float(timing[2]))
                elif stage == "adaptive_baseline":
                    timing = re.search(r"totalMs=([\d.]+)", line)
                    if timing:
                        result[request_id]["retrieval_ms"].append(float(timing[1]))
                elif stage == "joint_admission":
                    timing = re.search(r"waitMs=([\d.]+)", line)
                    if timing:
                        result[request_id]["java_wait_ms"].append(float(timing[1]))
    return result


def server_cell_accounting(run, cells):
    """Independent accounting from the complete route trace when verbose history was truncated."""
    requests = {}
    timezone = dt.timezone(dt.timedelta(hours=7))
    for line in (run / "engine-latency.log").read_text(encoding="utf-8-sig").splitlines():
        if "stage=grpc " not in line:
            continue
        fields = dict(re.findall(r"(\w+)=([^\s]+)", line))
        if not fields.get("requestId"):
            continue
        when = dt.datetime.fromisoformat(line[:23]).replace(tzinfo=timezone).timestamp() * 1000
        requests[fields["requestId"]] = {**fields, "beginEpochMs": when - float(fields["totalMs"])}
    trace = collections.defaultdict(list)
    for row in rows(run / "engine-adaptive-trace.jsonl"):
        trace[row.get("requestId")].append(row)
    result = {}
    for cell in cells:
        server = {sid: r for sid, r in requests.items()
                  if cell["startEpochMs"] <= r["beginEpochMs"] < cell["endEpochMs"]}
        decisions = [r for sid in server for r in trace[sid]]
        fallback = lambda r: (r.get("decision") in ("NO_CANDIDATES", "INSUFFICIENT_CANDIDATES", "MODEL_UNAVAILABLE")
                               or r.get("reason") == "insufficient_candidates" or bool(r.get("jointFailure")))
        good = [sid for sid, r in server.items() if r.get("outcome") == "ok"
                and len(trace[sid]) == int(r["unique"]) and not any(fallback(t) for t in trace[sid])]
        item = {"serverRequests": len(server), "expectedClientRequests": cell["samples"],
                "serverQueryCount": sum(int(r["unique"]) for r in server.values()),
                "fullPathServerRequests": len(good),
                "baselineQueries": sum(r["decision"] == "BASELINE_SELECTED" for r in decisions),
                "mmbertRequestedQueries": sum("jointFailure" in r for r in decisions),
                "mmbertCompletedQueries": sum("jointFailure" in r and not r["jointFailure"] for r in decisions),
                "fallbackRequests": sum(any(fallback(t) for t in trace[sid]) for sid in server),
                "decisions": dict(collections.Counter(r["decision"] for r in decisions)),
                "serverRequestIds": list(server)}
        item["allClientRequestsVerifiedFullPath"] = len(server) == cell["samples"] == len(good)
        result[cell["cell"]] = item
    dump(run / "server-cell-accounting.json", result)
    return result


def size_bytes(text):
    match = re.match(r"([\d.]+)\s*(\w+)", text)
    if not match:
        return None
    units = {"B": 1, "KiB": 1024, "MiB": 1024**2, "GiB": 1024**3,
             "kB": 1000, "MB": 1000**2, "GB": 1000**3}
    return float(match[1]) * units.get(match[2], 1)


def cell_resources(samples, intervals):
    selected = [r for r in samples if any(c["startEpochMs"] <= r["epochMs"] <= c["endEpochMs"] for c in intervals)]
    result = {"samples": len(selected), "periodSecondsApproximately": 5,
              "note": "Sampler started during the first load cell; missing warm-cell resources are not estimated"}
    engine = [r for r in selected if r.get("engine")]
    if len(engine) > 1:
        span = (engine[-1]["epochMs"] - engine[0]["epochMs"]) / 1000
        result["engineCpuPercentObserved"] = (engine[-1]["engine"]["cpu_seconds"] - engine[0]["engine"]["cpu_seconds"]) / span * 100
        result["engineRssMaxObservedGiB"] = max(r["engine"]["rss_bytes"] for r in engine) / 1024**3
    for name in CONTAINERS:
        containers = [c for r in selected for c in r.get("containers", []) if c.get("Name") == name]
        if containers:
            result[name] = {"cpuPercentMeanObserved": statistics.mean(float(c["CPUPerc"].strip("%")) for c in containers),
                            "memoryGiBMaxObserved": max(size_bytes(c["MemUsage"].split("/")[0]) for c in containers) / 1024**3}
    return result


def summarize(run):
    requests = rows(run / "requests.jsonl"); cells = rows(run / "cells.jsonl")
    start = min(r["startEpochMs"] for r in requests); end = max(r["endEpochMs"] for r in requests)
    history = read_history(run, start, end)
    used = enrich(requests, history)
    timings = engine_timings(used)
    resources = rows(run / "resources.jsonl")
    with (run / "requests-enriched.jsonl").open("w", encoding="utf-8") as saved:
        for row in requests:
            saved.write(json.dumps(row, ensure_ascii=False) + "\n")
    measured = [r for r in requests if r["phase"] != "warmup"]
    keys = sorted({(r["phase"], r["batchSize"], r["concurrency"]) for r in measured},
                  key=lambda k: (k[0] != "warm", k[1], k[2]))
    summary = {"scope": "running local gRPC Engine with ConfidenceGate and history logging enabled",
               "correlation": "ordered query list plus time interval; ambiguous matches are excluded from full-path counts",
               "samples": len(measured), "warmupRequestsExcluded": len(requests) - len(measured),
               "historyUnmatchedRequests": sum(not r["historyMatched"] for r in requests),
               "unattributedServerRequests": len([g for sid, g in history.items() if g["grpc"] and sid not in used]),
               "complete": len(cells) == 12, "percentileMethod": "nearest rank", "cells": []}
    for phase, batch, concurrency in keys:
        data = [r for r in measured if (r["phase"], r["batchSize"], r["concurrency"]) == (phase, batch, concurrency)]
        timing = [c for c in cells if (c["phase"], c["batchSize"], c["concurrency"]) == (phase, batch, concurrency)]
        wall = sum(c["wallSeconds"] for c in timing)
        full = [r for r in data if r["fullPath"]]
        bad = [r for r in data if r["historyMatched"] and not r["fullPath"]]
        item = {"phase": phase, "batch": batch, "concurrency": concurrency, "requests": len(data),
                "fullPathRequests": len(full), "grpcErrors": sum(r["status"] != "OK" for r in data),
                "fallbackRequests": sum(r.get("fallbackQueries", 0) > 0 for r in data),
                "historyUnknown": sum(not r["historyMatched"] for r in data), "wallSeconds": wall,
                "requestPerSecond": len(data) / wall if wall else None,
                "completedQueryPerSecond": sum(r["queryCount"] for r in full) / wall if wall else None,
                "mmbertCompletedQueryPerSecond": sum(r.get("mmbertCompletedQueries", 0) for r in data) / wall if wall else None,
                "baselineQueries": sum(r.get("baselineQueries", 0) for r in data),
                "mmbertRequestedQueries": sum(r.get("mmbertRequestedQueries", 0) for r in data),
                "mmbertCompletedQueries": sum(r.get("mmbertCompletedQueries", 0) for r in data),
                "allRequests": percentiles([r["totalMs"] for r in data]),
                "fullPath": percentiles([r["totalMs"] for r in full]),
                "failedOrFallback": percentiles([r["totalMs"] for r in bad])}
        item["queryCount"] = sum(r["queryCount"] for r in data)
        item["mmbertCallRate"] = item["mmbertRequestedQueries"] / item["queryCount"]
        item["resourceObservations"] = cell_resources(resources, timing)
        item["componentTimings"] = {}
        for component in ("retrieval_ms", "java_wait_ms", "python_queue_ms", "python_inference_ms"):
            values = [v for r in data for v in timings.get(r.get("serverRequestId"), {}).get(component, [])]
            item["componentTimings"][component] = percentiles(values)
        item["componentTimings"]["note"] = "Python queue/inference are per HTTP chunk; percentiles are not additive"
        summary["cells"].append(item)
    before = json.loads((run / "effective-config-before.json").read_text()) if (run / "effective-config-before.json").exists() else None
    after = json.loads((run / "effective-config-after.json").read_text()) if (run / "effective-config-after.json").exists() else None
    summary["configurationUnchangedDuringSampling"] = before is not None and before == after
    summary["samplingStartedEpochMs"] = resources[0]["epochMs"] if resources else None
    dump(run / "summary.json", summary)
    with (run / "latency.csv").open("w", newline="", encoding="utf-8-sig") as target:
        writer = csv.writer(target); writer.writerow(["phase", "batch", "concurrency", "full_path", "requests", "p50_ms", "p95_ms", "completed_query_s", "grpc_errors", "fallback_requests"])
        for cell in summary["cells"]:
            writer.writerow([cell["phase"], cell["batch"], cell["concurrency"], cell["fullPathRequests"], cell["requests"],
                cell["fullPath"]["p50Ms"], cell["fullPath"]["p95Ms"], cell["completedQueryPerSecond"], cell["grpcErrors"], cell["fallbackRequests"]])
    report = ["# Độ trễ luồng local đang chạy", "",
              "Đo từ client gRPC đến Engine local `127.0.0.1:9095`, gồm ConfidenceGate và mmBERT khi được định tuyến. "
              "Workload gồm 120 mô tả khác nhau từ history của công ty đang thử; danh mục công ty có 1.309 hàng. "
              "Giữ cấu hình serving và bật history logging. Không đo giao diện, không thay mô hình hoặc lập nhãn chất lượng.", "",
              "Warm-up tối thiểu 30 request và 30 giây, cộng 5 request trước mỗi ô; loại khỏi thống kê. "
              "Mỗi batch được chạy ba lượt qua 120 query. Đo tải closed-loop ở batch 5, mỗi mức đồng thời 180 giây; "
              "deadline gRPC 30 giây, không retry. Thông lượng tính theo wall-clock của ô, gồm chờ các request cuối hoàn tất.", "",
              "| Phép đo | Query/request | Đồng thời | Hoàn tất đủ luồng/tổng | P50 (ms) | P95 (ms) | Query/s hoàn tất | Lỗi gRPC | Request fallback |",
              "|---|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for cell in summary["cells"]:
        f = lambda v: "—" if v is None else f"{v:.2f}"
        report.append(f"| {cell['phase']} | {cell['batch']} | {cell['concurrency']} | {cell['fullPathRequests']}/{cell['requests']} | "
                      f"{f(cell['fullPath']['p50Ms'])} | {f(cell['fullPath']['p95Ms'])} | {f(cell['completedQueryPerSecond'])} | "
                      f"{cell['grpcErrors']} | {cell['fallbackRequests']} |")
    report += ["", "P50/P95 chính tính trên request hoàn tất đủ luồng; phân phối gồm mọi request và "
               "nhóm lỗi/fallback được lưu riêng trong summary.json. NONE là quyết định hợp lệ của mô hình. "
               "P99 chỉ xuất khi nhóm có ít nhất 1.000 mẫu. Python queue/inference đo theo HTTP chunk, không cộng percentile thành phần.", "",
               f"Đối chiếu history: {summary['historyUnmatchedRequests']} request (kể cả warm-up) chưa ghép được duy nhất; "
               f"{summary['unattributedServerRequests']} server request trong cửa sổ chưa quy thuộc. "
               "Việc ghép dùng danh sách query theo thứ tự và thời gian do server không ghi clientRequestId. Các trường hợp không rõ bị loại khỏi số hoàn tất đủ luồng.", "",
               "CPU/RAM được lấy mẫu từ giữa ô tải đầu tiên; không ước lượng tài nguyên cho các ô warm trước đó. "
               "Đây là phép đo trên máy local đang sử dụng, không có đối chứng tắt mmBERT và không suy ra hiệu năng production hay độ chính xác matching."]
    (run / "report.md").write_text("\n".join(report) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(); parser.add_argument("action", choices=["sample", "summarize"])
    parser.add_argument("--run", type=Path, required=True); parser.add_argument("--engine-pid", type=int); parser.add_argument("--client-pid", type=int)
    args = parser.parse_args()
    if args.action == "sample": sample(args.run, args.engine_pid, args.client_pid)
    else: summarize(args.run)
