"""Opt-in local gRPC benchmark orchestrator; stdlib only, Windows resource sampler.

Run after Maven test-compile dependency:build-classpath. Measurements are never replayed.
Every invocation creates a fresh artifact directory; summarize only reads raw records.
"""
from __future__ import annotations
import argparse
import collections
import csv
import ctypes
from ctypes import wintypes
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import subprocess
import sys
import threading
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
INFERENCE = Path(r"D:\Work\MaterialGoodsMatchingInference")
SOURCE = INFERENCE / "reports/engine-mmbert-20261213-paired-v2-verified"
JAVA = Path(r"C:\Program Files\Eclipse Adoptium\jdk-11.0.32.9-hotspot\bin\java.exe")
DOCKER = Path(r"C:\Users\Admin\AppData\Local\Programs\DockerDesktop\resources\bin\docker.exe")
E5 = Path(r"D:\Work\MaterialGoodsMatchingEngine\models\multilingual-e5-small\919cfbe11fbf4f1b9bb321007c46c14feaf84227")
CHECKPOINT = "666a27b3d48bffd3d9fc762b61579c76f818aafa5a13e043025d2790f708978c"
CONTAINERS = ["latency-ch5-es", os.getenv("LATENCY_MMBERT_CONTAINER", "latency-ch5-mmbert")]

def dump(path, value):
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")

def read_jsonl(path):
    return [json.loads(x) for x in Path(path).read_text(encoding="utf-8").splitlines() if x.strip()]

def sha(path):
    h = hashlib.sha256()
    with Path(path).open("rb") as f:
        for block in iter(lambda: f.read(4 * 1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()

def command(args, **kw):
    return subprocess.run([str(a) for a in args], check=True, capture_output=True, text=True,
                          encoding="utf-8", errors="replace", **kw).stdout.strip()

def health(timeout=180):
    began = time.monotonic()
    while time.monotonic() - began < timeout:
        try:
            with urllib.request.urlopen("http://127.0.0.1:18095/health/ready", timeout=3) as r:
                result = json.load(r)
            if result.get("checkpoint_sha256") != CHECKPOINT or result.get("model_id") != "mmbert-joint-full-epoch3":
                raise ValueError("Unexpected checkpoint/model readiness identity")
            return result
        except (OSError, TimeoutError):
            time.sleep(0.5)
    raise TimeoutError("mmBERT not ready")

def java_args(run, action, out):
    cp = os.pathsep.join([str(ROOT / "target/test-classes"), str(ROOT / "target/classes"),
                         (ROOT / "target/latency-classpath.txt").read_text().strip()])
    config = os.getenv("LATENCY_CONFIG")
    trial = json.loads(Path(config).read_text(encoding="utf-8-sig")) if config else {}
    return [str(JAVA), "-Xms512m", "-Xmx2g", "-XX:ActiveProcessorCount=12",
            f"-Dhybrid.modelDir={E5}", f"-Dlatency.groups={SOURCE / 'source-groups.json'}",
            f"-Dlatency.catalog={SOURCE / 'catalog.json'}", f"-Dlatency.output={out}",
            f"-Dlatency.runId={run.name}", f"-Dlatency.index={trial.get('index_run', run.name)}",
            f"-Dlatency.diagnosticOffsets={os.getenv('LATENCY_DIAGNOSTIC_OFFSETS', '0')}",
            *([f"-Dlatency.config={config}"] if config else []),
            "-cp", cp, "vn.softdreams.materialmatchingservice.benchmark.GrpcLatencyHarness", action]

def process_resources(pid):
    """Windows process cumulative CPU and working set, without external packages."""
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    psapi = ctypes.WinDLL("psapi", use_last_error=True)
    kernel.OpenProcess.restype = wintypes.HANDLE
    handle = kernel.OpenProcess(0x1000 | 0x10, False, pid)
    if not handle:
        return None
    class Counters(ctypes.Structure):
        _fields_ = [("cb", wintypes.DWORD), ("PageFaultCount", wintypes.DWORD)] + [
            (x, ctypes.c_size_t) for x in ["PeakWorkingSetSize", "WorkingSetSize", "QuotaPeakPagedPoolUsage",
             "QuotaPagedPoolUsage", "QuotaPeakNonPagedPoolUsage", "QuotaNonPagedPoolUsage", "PagefileUsage", "PeakPagefileUsage"]]
    creation, exit_, kernel_time, user_time = (wintypes.FILETIME() for _ in range(4))
    kernel.GetProcessTimes.argtypes = [wintypes.HANDLE] + [ctypes.POINTER(wintypes.FILETIME)] * 4
    psapi.GetProcessMemoryInfo.argtypes = [wintypes.HANDLE, ctypes.c_void_p, wintypes.DWORD]
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    try:
        if not kernel.GetProcessTimes(handle, ctypes.byref(creation), ctypes.byref(exit_), ctypes.byref(kernel_time), ctypes.byref(user_time)):
            return None
        count = Counters(); count.cb = ctypes.sizeof(count)
        if not psapi.GetProcessMemoryInfo(handle, ctypes.byref(count), count.cb):
            return None
        ticks = lambda x: (x.dwHighDateTime << 32) + x.dwLowDateTime
        return {"cpu_seconds": (ticks(kernel_time) + ticks(user_time)) / 1e7,
                "rss_bytes": count.WorkingSetSize, "peak_rss_bytes": count.PeakWorkingSetSize}
    finally:
        kernel.CloseHandle(handle)

def host_resources():
    kernel=ctypes.WinDLL("kernel32",use_last_error=True)
    idle,kernel_time,user=(wintypes.FILETIME() for _ in range(3))
    if not kernel.GetSystemTimes(ctypes.byref(idle),ctypes.byref(kernel_time),ctypes.byref(user)):
        raise ctypes.WinError(ctypes.get_last_error())
    ticks=lambda x:(x.dwHighDateTime<<32)+x.dwLowDateTime
    return ticks(idle),ticks(kernel_time)+ticks(user)

def host_memory():
    class Memory(ctypes.Structure):
        _fields_=[('length',wintypes.DWORD),('load',wintypes.DWORD)]+[(x,ctypes.c_ulonglong) for x in
            ('total_physical','available_physical','total_commit','available_commit','total_virtual','available_virtual','available_extended_virtual')]
    memory=Memory();memory.length=ctypes.sizeof(memory)
    if not ctypes.WinDLL('kernel32',use_last_error=True).GlobalMemoryStatusEx(ctypes.byref(memory)):
        raise ctypes.WinError(ctypes.get_last_error())
    return {name:getattr(memory,name) for name in ('load','total_physical','available_physical','total_commit','available_commit')}

def preflight_memory(run):
    memory=host_memory();dump(run/'memory-before-run.json',memory)
    # Capacity guard for the observed ~1.6 GiB E5/JVM working set plus allocation headroom.
    # This is an operator guard, not a business SLA; it never changes measured limits.
    if memory['available_physical']<3*1024**3 or memory['available_commit']<4*1024**3:
        raise RuntimeError('Insufficient host memory before Java startup: '
            f"free physical={memory['available_physical']/1024**3:.2f} GiB, free commit={memory['available_commit']/1024**3:.2f} GiB; "
            'close other development workloads before retrying in a new run directory')

def memory_bytes(value):
    number, unit = value.strip().split() if " " in value.strip() else (None, None)
    if number is None:
        import re
        number, unit = re.fullmatch(r"([0-9.]+)([A-Za-z]+)", value.strip()).groups()
    return float(number) * {"B": 1, "kB": 1000, "KB": 1000, "KiB": 1024,
                            "MB": 10**6, "MiB": 1024**2, "GB": 10**9, "GiB": 1024**3}[unit]

def sample_resources(pid, path, stopped):
    previous = None; previous_host = None
    with path.open("w", encoding="utf-8") as f:
        while not stopped.is_set():
            now = time.time()
            row = {"epoch_ms": now * 1000, "java_pid": pid}
            row['host_memory']=host_memory()
            current_host=host_resources()
            if previous_host:
                total=current_host[1]-previous_host[1]
                row["host_cpu_percent"]=100*(1-(current_host[0]-previous_host[0])/total) if total else 0
            previous_host=current_host
            current = process_resources(pid)
            if current:
                if previous:
                    current["cpu_percent"] = 100 * (current["cpu_seconds"] - previous[1]) / (now - previous[0])
                previous = now, current["cpu_seconds"]
                row["java"] = current
            try:
                stats = command([DOCKER, "stats", "--no-stream", "--format", "{{json .}}", *CONTAINERS], timeout=10)
                row["containers"] = [{"name": s["Name"], "cpu_percent": float(s["CPUPerc"].rstrip("%")),
                                       "rss_bytes": memory_bytes(s["MemUsage"].split("/")[0])}
                                      for s in map(json.loads, stats.splitlines())]
            except Exception as e:
                row["sampler_error"] = str(e)
            f.write(json.dumps(row) + "\n"); f.flush()
            stopped.wait(max(0.1, 3 - (time.time() - now)))

def launch(run, action, out, monitor=False):
    out.mkdir(parents=True, exist_ok=False)
    with (out / "java.log").open("w", encoding="utf-8") as log:
        began = time.monotonic(); started_epoch_ms = time.time() * 1000
        p = subprocess.Popen(java_args(run, action, out), cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
        stopped = threading.Event()
        thread = threading.Thread(target=sample_resources, args=(p.pid, out / "resources.jsonl", stopped), daemon=True) if monitor else None
        if thread: thread.start()
        code = p.wait()
        stopped.set()
        if thread: thread.join(15)
        process = {"pid": p.pid, "exit_code": code, "wall_seconds": time.monotonic() - began,
                                    "started_epoch_ms": started_epoch_ms,
                                    "command": java_args(run, action, out)}
        if (out / "java-ready.json").exists():
            process["spawn_to_ready_ms"] = json.loads((out / "java-ready.json").read_text())["epoch_ms"] - started_epoch_ms
        dump(out / "process.json", process)
        if code:
            raise RuntimeError(f"Java {action} failed ({code}); inspect {out / 'java.log'}")

def percentile(values, p):
    if not values: return None
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(values) * p) - 1)]

def distribution(values):
    result = {"n": len(values), "p50_ms": percentile(values, .5), "p95_ms": percentile(values, .95)}
    if len(values) >= 1000: result["p99_ms"] = percentile(values, .99)
    return result

def classify(row):
    events = row["events"]
    eligible = sum(e.get("eligible", 0) for e in events if e["stage"] == "shortlists")
    requested = sum(e.get("groups", 0) for e in events if e["stage"] == "joint_requested")
    completed = sum(e.get("groups", 0) for e in events if e["stage"] == "inference_completed")
    reasons = sorted({str(e.get("reason")) for e in events if e["stage"] in ("fallback", "inference_failure")})
    http_calls = sum(e["stage"] == "joint_http_attempt" for e in events)
    accounting_error = (row["config"] == "baseline" and (http_calls or requested or completed)) or (
        row["config"] == "mmbert" and requested != eligible)
    if accounting_error: reasons.append("inference_accounting_error")
    fallback = bool(reasons) or (row["config"] == "mmbert" and completed < requested)
    error = row["status"] != "OK"
    timeout = row["status"] == "DEADLINE_EXCEEDED" or any("timeout" in r or "deadline" in r or "http_504" in r for r in reasons)
    skipped = max(0, row.get("unique_query_count", row["query_count"]) - eligible) if row["config"] == "mmbert" else row.get("unique_query_count", row["query_count"])
    return dict(eligible=eligible, inference_requested=requested, inference_completed=completed,
                http_calls=http_calls, fallback=fallback, error=error, timeout=timeout,
                full_path=not fallback and not error, reasons=reasons, not_called_queries=skipped,
                not_called_reason=("disabled_baseline" if row["config"] == "baseline" else "insufficient_candidates") if skipped else None)

def aggregate(rows, windows):
    records = [(r, classify(r)) for r in rows if r["phase"] in ("warm", "load")]
    wall = sum(w["wall_seconds"] for w in windows)
    successful = [r["total_ms"] for r, c in records if c["full_path"]]
    fallback = [r["total_ms"] for r, c in records if c["fallback"]]
    components = collections.defaultdict(list)
    for r, c in records:
        for e in r["events"]:
            if "ms" in e: components[e["stage"]].append(e["ms"])
    return {"requests": len(records), "queries": sum(r["query_count"] for r,c in records),
            "wall_seconds": wall, "request_per_second": len(records) / wall if wall else 0,
            "completed_queries_per_second": sum(r["returned_queries"] for r,c in records if not c["error"]) / wall if wall else 0,
            "full_path_queries_per_second": sum(r["returned_queries"] for r,c in records if c["full_path"]) / wall if wall else 0,
            "inference_queries_per_second": sum(c["inference_completed"] for r,c in records) / wall if wall else 0,
            "eligible_queries": sum(c["eligible"] for r,c in records),
            "inference_requested": sum(c["inference_requested"] for r,c in records),
            "inference_completed": sum(c["inference_completed"] for r,c in records),
            "http_calls": sum(c["http_calls"] for r,c in records),
            **{key + "_requests": sum(bool(c[key]) for r,c in records) for key in ("error", "timeout", "fallback")},
            **{key + "_rate": sum(bool(c[key]) for r,c in records)/len(records) if records else 0 for key in ("error", "timeout", "fallback")},
            "fallback_reasons": dict(collections.Counter(reason for r,c in records for reason in c["reasons"])),
            "all_latency": distribution([r["total_ms"] for r,c in records]),
            "full_path_latency": distribution(successful), "fallback_latency": distribution(fallback),
            "components": {key: distribution(values) for key, values in components.items()}}

def summarize(run):
    folder = run / "measurement"
    rows, windows = read_jsonl(folder / "requests.jsonl"), read_jsonl(folder / "cells.jsonl")
    grouped = collections.defaultdict(list)
    for row in rows:
        if row["phase"] in ("warm", "load"):
            grouped[(row["phase"], row["config"], row["batch_size"], row["concurrency"])].append(row)
    summaries = []
    resources = read_jsonl(folder / "resources.jsonl") if (folder / "resources.jsonl").exists() else []
    for (phase, config, batch, concurrency), group in grouped.items():
        selected = [w for w in windows if (w["phase"], w["config"], w["batch_size"], w["concurrency"]) == (phase, config, batch, concurrency)]
        summary = dict(phase=phase, config=config, batch_size=batch, concurrency=concurrency, **aggregate(group, selected))
        samples = [r for r in resources if any(w["start_epoch_ms"] <= r["epoch_ms"] <= w["start_epoch_ms"] + w["wall_seconds"] * 1000 for w in selected)]
        usage = collections.defaultdict(list)
        for r in samples:
            if "java" in r: usage["java"].append(r["java"])
            for container in r.get("containers", []): usage[container["name"]].append(container)
        summary["resources"] = {name: {"samples": len(values), "mean_cpu_percent": sum(v.get("cpu_percent", 0) for v in values) / len(values),
                                                 "max_rss_mib": max(v["rss_bytes"] for v in values) / 1024**2} for name, values in usage.items()}
        host_cpu=[r['host_cpu_percent'] for r in samples if 'host_cpu_percent' in r]
        host_mem=[r['host_memory'] for r in samples if 'host_memory' in r]
        summary['host_resources']={'samples':len(samples),'mean_cpu_percent':sum(host_cpu)/len(host_cpu) if host_cpu else None,
                                  'min_available_physical_mib':min((m['available_physical']/1024**2 for m in host_mem),default=None),
                                  'min_available_commit_mib':min((m['available_commit']/1024**2 for m in host_mem),default=None)}
        summaries.append(summary)
    # Every query/batch/round must retrieve the same IDs in both configurations.
    fingerprints = {}
    mismatches = []
    for r in rows:
        if r["phase"] != "warm": continue
        shortlist = next((e["ids"] for e in r["events"] if e["stage"] == "shortlists"), [])
        for qid, ids in zip(r["query_ids"], shortlist):
            key = (r["batch_size"], qid)
            if key in fingerprints and fingerprints[key] != ids: mismatches.append(key)
            fingerprints[key] = ids
    expected_cells = {(p,c,b,k) for p,c,b,k in grouped if p=="warm"}
    complete = (folder / "measurement-complete.json").exists() and len(summaries)==12 and len(expected_cells)==6
    valid = complete and not mismatches and all(s["error_requests"]==s["fallback_requests"]==0 for s in summaries if s["concurrency"]==1)
    result = {"run_id": run.name, "complete": complete, "main_comparison_valid": valid,
              "shortlist_mismatches": len(mismatches), "warmup_excluded_requests": sum(r["phase"]=="warmup" for r in rows),
              "percentile_method": "nearest rank; P99 only N>=1000; Python components per HTTP chunk",
              "throughput_denominator": "full cell wall time including drain; never sum latencies",
              "cells": summaries}
    dump(run / "summary.json", result)
    with (run / "tables.csv").open("w", newline="", encoding="utf-8-sig") as f:
        fields = ["phase","config","batch_size","concurrency","requests","queries","wall_seconds","request_per_second",
                  "completed_queries_per_second","full_path_queries_per_second","error_requests","timeout_requests","fallback_requests",
                  "p50_ms","p95_ms","p99_ms","full_path_n","inference_requested","inference_completed"]
        writer = csv.DictWriter(f, fieldnames=fields);writer.writeheader()
        for s in summaries:
            row = {key:s.get(key) for key in fields}
            row.update({key:s["full_path_latency"].get(key) for key in ("p50_ms","p95_ms","p99_ms")})
            row["full_path_n"]=s["full_path_latency"]["n"];writer.writerow(row)
    return result

def freeze(run):
    (run / "source").mkdir(exist_ok=True)
    python_snapshot = run / "source/python/joint_matcher"
    if not python_snapshot.exists():
        shutil.copytree(INFERENCE / "src/joint_matcher", python_snapshot, ignore=shutil.ignore_patterns("__pycache__"))
    actual = json.loads(command([DOCKER, "exec", CONTAINERS[1], "python", "-c",
        "import pathlib,hashlib,json; p=pathlib.Path('/app/src/joint_matcher'); print(json.dumps({str(f.relative_to(p)):hashlib.sha256(f.read_bytes()).hexdigest() for f in p.rglob('*.py')}))"]))
    expected = {str(p.relative_to(python_snapshot)).replace('\\', '/'): sha(p) for p in python_snapshot.rglob('*.py')}
    if actual != expected:
        raise RuntimeError("Running Python source differs from frozen source; restart the dedicated container with the matching read-only source mount")
    dump(run / "python-source-verified.json", actual)
    for source, destination in [(ROOT / "src/main/java", run / "source/java/main"), (ROOT / "src/test/java", run / "source/java/test"),
                                (ROOT / "src/main/proto", run / "source/java/proto")]:
        shutil.copytree(source, destination)
    shutil.copy2(ROOT / "pom.xml", run / "source/pom.xml")
    shutil.copy2(__file__, run / "source/run_latency_benchmark.py")
    hashed = [SOURCE / name for name in ("catalog.json", "source-groups.json", "queries.json")]
    hashed += [E5 / "model.onnx", E5 / "tokenizer.json", INFERENCE / "models/mmbert_joint_full/matcher.pt"]
    hashed += list((run / "source").rglob("*.java")) + list((run / "source").rglob("*.py"))
    dump(run / "hashes.json", {str(p): sha(p) for p in hashed if "__pycache__" not in str(p)})
    inspect = json.loads(command([DOCKER, "inspect", *CONTAINERS]))
    safe = [{"name":c["Name"], "image_id":c["Image"], "cpu_nano":c["HostConfig"]["NanoCpus"],
             "memory_bytes":c["HostConfig"]["Memory"], "environment":c["Config"]["Env"], "mounts":c["Mounts"]} for c in inspect]
    config = os.getenv("LATENCY_CONFIG")
    trial = json.loads(Path(config).read_text(encoding="utf-8-sig")) if config else {}
    if config: shutil.copy2(config,run/"trial-config.json")
    protocol = {"run_id":run.name,"base_commit":"97cbb582218f42d1750b7c41ab0def254f0ae48c",
                "boundary":"loopback Netty gRPC client send to full response; actual handler + E5/ES + production HTTP client",
                "catalog_count":7679,"test_queries":740,"dev_queries":1130,"seed":20261214,
                "configurations":["baseline", "baseline+mmbert all-five, including exact; no entropy/threshold/padding"],
                "harness_selection":"both arms call same HybridMaterialSearchService.search; benchmark-only adapter invokes real PythonJointMatcherClient",
                "disabled":["SQL/legacy","GTE","online evaluation","habit","feedback","Kafka","TEI"],
                "java_joint":trial.get("java_joint",{"chunk":4,"concurrency":1,"queue_timeout_ms":100,"budget_ms":10000}),
                "python":trial.get("python",{"cpu":6,"memory_gib":4,"threads":6,"inference_batch":2,"queue":8,"budget_seconds":10}),
                "e5":{"revision":"919cfbe11fbf4f1b9bb321007c46c14feaf84227","threads":6,"concurrency":1},
                "grpc_deadline_seconds":30,"warmup_min_requests":30,"warmup_min_seconds":30,"batch_warmup_requests":5,
                "warm_batches":[1,5,20],"rounds":3,"load_concurrency":[1,2,4],"load_batch":5,"load_seconds":180,
                "load_model":"closed-loop, no retries, drain after issue window","containers":safe,
                "java_version":command([JAVA,"-version"]) if False else "Eclipse Temurin 11.0.32.9, Xmx2g",
                "host":{"processor":os.environ.get("PROCESSOR_IDENTIFIER"),"logical_cpus":os.cpu_count(),"ram_gib":32},
                "startup":"three process restarts of Java harness and Python container, OS caches not cleared"}
    if trial:
        protocol.update(trial_config=trial,trial_config_sha256=sha(Path(config)),
                        workload=trial.get("workload","test"),startup=trial.get("startup","not measured in this trial"))
    expected=protocol['python']
    running=inspect[1]
    environment=dict(item.split('=',1) for item in running['Config']['Env'] if '=' in item)
    if (running['HostConfig']['NanoCpus']!=6_000_000_000 or running['HostConfig']['Memory']!=4*1024**3
        or int(environment.get('MODEL_THREADS','6'))!=expected['threads']
        or int(environment.get('MODEL_BATCH_SIZE','2'))!=expected['inference_batch']
        or int(environment.get('MODEL_QUEUE_SIZE','8'))!=8
        or float(environment.get('MODEL_MAX_REQUEST_SECONDS','10'))!=10):
        raise RuntimeError('Running Python limits do not match protocol')
    dump(run / "protocol.json",protocol)

def execute(run):
    states=json.loads(command([DOCKER,'inspect',*CONTAINERS]))
    stopped=[c['Name'].lstrip('/') for c in states if not c['State']['Running']]
    if stopped:command([DOCKER,'start',*stopped])
    health();preflight_memory(run);freeze(run)
    launch(run,"prepare",run / "prepare",monitor=True)
    launch(run,"smoke",run / "smoke",monitor=True)
    smoke = read_jsonl(run / "smoke/requests.jsonl")
    if len(smoke)!=4 or any(not classify(r)["full_path"] for r in smoke): raise RuntimeError("Smoke/accounting failed")
    if os.getenv('LATENCY_DIAGNOSTIC_OFFSETS'):
        launch(run,'diagnose',run/'diagnostic',monitor=True)
        diagnostic=read_jsonl(run/'diagnostic/requests.jsonl')
        if any(not classify(r)['full_path'] for r in diagnostic):
            raise RuntimeError('Diagnostic reproduction failed under unchanged limits; preserved without starting the main matrix')
    starts=[]
    for i in range(3):
        folder=run / f"startup-{i+1}"
        # Stop/start ensures genuinely new model process; do not clear OS file cache.
        command([DOCKER,"stop","latency-ch5-mmbert"])
        since=time.time(); began=time.monotonic(); command([DOCKER,"start","latency-ch5-mmbert"])
        identity=health(); python_ms=(time.monotonic()-began)*1000
        launch(run,"startup",folder,monitor=True)
        logs=command([DOCKER,"logs","--since",str(int(since)),"latency-ch5-mmbert"])
        # Docker emits Python logs to stderr; collect both channels separately below.
        captured=subprocess.run([str(DOCKER),"logs","--since",str(int(since)),"latency-ch5-mmbert"],capture_output=True,text=True,encoding="utf-8",errors="replace")
        (folder / "python.log").write_text(captured.stdout+captured.stderr,encoding="utf-8")
        events=[]
        for line in (captured.stdout+captured.stderr).splitlines():
            try: events.append(json.loads(line))
            except ValueError: pass
        starts.append({"restart":i+1,"python_ready_ms":python_ms,"python_events":events,
                       "java":json.loads((folder / "java-ready.json").read_text()),
                       "java_process":json.loads((folder / "process.json").read_text()),
                       "java_model":json.loads((folder / "java-model-load.json").read_text()),"identity":identity})
        dump(run / "startup.json",starts)
    dump(run / "startup-verified.json",starts)
    launch(run,"measure",run / "measurement",monitor=True)
    result=summarize(run)
    dump(run / "completion.json",{"main_comparison_valid":result["main_comparison_valid"],"epoch_ms":time.time()*1000})
    if not result["main_comparison_valid"]: raise RuntimeError("Preserved invalid comparison; inspect summary before creating a new run")

if __name__ == "__main__":
    parser=argparse.ArgumentParser();parser.add_argument("action",choices=["run","summarize"]);parser.add_argument("--output",type=Path,required=True)
    args=parser.parse_args();run=args.output.resolve()
    if args.action=="summarize": print(json.dumps(summarize(run),ensure_ascii=False,indent=2))
    else:
        if (run / "protocol.json").exists(): raise SystemExit("Refuse to overwrite existing run")
        run.mkdir(parents=True,exist_ok=True)
        try: execute(run)
        except BaseException as error:
            dump(run / "failure.json",{"error":str(error),"epoch_ms":time.time()*1000});raise
