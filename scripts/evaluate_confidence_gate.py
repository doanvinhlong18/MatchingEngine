"""Opt-in do-an gate measurement: live gRPC, original labels, immutable policy.

Run from the thesis worktree after test-compile/dependency:build-classpath.
Writes a new directory; never reads historical timings as new measurements.
"""
import argparse
import collections
import csv
import json
import math
import os
from pathlib import Path
import shutil
import subprocess
import time

import run_latency_benchmark as bench

ROOT = Path(__file__).resolve().parents[1]
POLICY = ROOT / 'config/adaptive/gate-entropy-synthetic-dev.v2.json'
PROFILE = ROOT / 'benchmark/profiles/mmbert-cpu-selected.json'
OLD_DEV = Path(r'D:\Work\MaterialGoodsMatchingEngine\benchmark\reports\adaptive-local\entropy-dev-20261128.json')


def label_query(source, shortlist, canonical):
    """SELECT retains its original gold ID even after retrieval misses it."""
    original = [canonical[c['id']] for c in source['candidates']]
    if source['target'] < 5:
        return dict(label='SELECT', gold_id=original[source['target']], scorable=True,
                    gold_in_top5=original[source['target']] in shortlist, unscored_reason=None)
    known = bool(shortlist) and set(shortlist).issubset(set(original))
    return dict(label='NONE', gold_id=None, scorable=known, gold_in_top5=None,
                unscored_reason=None if known else 'new_candidates_without_negative_labels')


def request_details(row):
    events = row['events']
    reasons = [str(e.get('reason')) for e in events if e['stage'] in ('fallback', 'inference_failure')]
    requested = sum(e.get('groups', 0) for e in events if e['stage'] == 'joint_requested')
    completed = sum(e.get('groups', 0) for e in events if e['stage'] == 'inference_completed')
    http_calls = sum(e['stage'] == 'joint_http_attempt' for e in events)
    gates = [e for e in events if e['stage'] == 'gate_decision']
    decisions = [v for e in events if e['stage'] == 'adaptive_decisions' for v in e['rows']]
    if row['config'] == 'baseline':
        if requested or completed or http_calls or gates or decisions:
            raise ValueError('Baseline invoked the model or serving gate')
    else:
        if len(gates) != row['query_count'] or len(decisions) != row['query_count']:
            raise ValueError('Missing per-query gate/decision evidence')
        expected = sum(not g['easy'] and len(g['candidate_ids']) == 5 for g in gates)
        if requested != expected or requested != sum(v['model_called'] for v in decisions):
            raise ValueError('Gate/model call accounting differs')
        if completed != sum(v['model_completed'] for v in decisions):
            raise ValueError('Completed inference accounting differs')
        if http_calls != math.ceil(requested / 5):
            raise ValueError('Unexpected model HTTP chunk count')
        if requested != completed or any(v['fallback'] for v in decisions):
            reasons.append('incomplete_adaptive_path')
        if any(len(set(g['candidate_ids'])) != len(g['candidate_ids']) for g in gates):
            raise ValueError('Duplicate candidate IDs')
    if row['returned_queries'] != row['query_count']:
        reasons.append('response_count_mismatch')
    return dict(valid=row['status'] == 'OK' and not reasons, reasons=reasons,
                requested=requested, completed=completed, http_calls=http_calls,
                gates=gates, decisions=decisions)


def score_row(source, shortlist, selected_id, canonical):
    if len(shortlist) != len(set(shortlist)):
        raise ValueError('Duplicate shortlist IDs')
    if selected_id is not None and selected_id not in shortlist:
        raise ValueError('Selected ID is outside the retrieved shortlist')
    label = label_query(source, shortlist, canonical)
    return dict(label, selected_id=selected_id,
                correct=(selected_id == label['gold_id']) if label['scorable'] else None,
                wrong_code=label['label'] == 'SELECT' and selected_id is not None and selected_id != label['gold_id'],
                returned_none=selected_id is None)


def summarize(run):
    protocol = json.loads((run / 'protocol.json').read_text(encoding='utf-8'))
    hashes = json.loads((run / 'hashes.json').read_text(encoding='utf-8'))
    if any(bench.sha(Path(p)) != value for p, value in hashes.items()):
        raise ValueError('Measured input, checkpoint or code hash changed')
    ready = json.loads((run / 'model-ready.json').read_text(encoding='utf-8'))
    if ready.get('checkpoint_sha256') != protocol['checkpoint_sha256']:
        raise ValueError('Measured model checkpoint differs from protocol')
    effective = json.loads((run / 'measurement/effective-gate-config.json').read_text(encoding='utf-8'))
    policy = protocol['gate_calibration']['policy']
    if (effective['policy'] != policy['policy_version'] or
        effective['temperature'] != policy['temperature'] or
        effective['maximum_entropy'] != policy['max_normalized_entropy']):
        raise ValueError('Serving gate differs from frozen protocol')
    source = json.loads((bench.SOURCE / 'source-groups.json').read_text(encoding='utf-8'))
    groups = {g['query_id']: g for g in source if g['suite'] != 'dev'}
    catalog = json.loads((bench.SOURCE / 'catalog.json').read_text(encoding='utf-8'))
    canonical = {c['sourceCanonicalId']: c['id'] for c in catalog}
    if len(canonical) != len(catalog):
        raise ValueError('Duplicate canonical source IDs')
    records = bench.read_jsonl(run / 'measurement/requests.jsonl')
    windows = bench.read_jsonl(run / 'measurement/cells.jsonl')
    measured = [r for r in records if r['phase'] == 'warm']
    if len({r['request_id'] for r in records}) != len(records):
        raise ValueError('Duplicate request IDs')
    if len(windows) != 6 or len({w['cell'] for w in windows}) != 6:
        raise ValueError('Expected six distinct measured cells')
    unique = {}; latencies = {}; all_valid = True; per_cell = []
    for config in ('baseline', 'mmbert'):
        rows = [r for r in measured if r['config'] == config]
        if len(rows) != 444:
            raise ValueError('Expected 3 x 148 measured requests per configuration')
        details = [request_details(r) for r in rows]
        all_valid &= all(d['valid'] for d in details)
        valid_ms = [r['total_ms'] for r, d in zip(rows, details) if d['valid']]
        wall = sum(w['wall_seconds'] for w in windows if w['config'] == config)
        latencies[config] = dict(bench.distribution(valid_ms), requests=len(rows),
            total_queries=sum(r['query_count'] for r in rows), wall_seconds=wall,
            completed_queries_per_second=sum(r['query_count'] for r, d in zip(rows, details) if d['valid']) / wall,
            invalid_requests=sum(not d['valid'] for d in details),
            inference_requested=sum(d['requested'] for d in details),
            inference_completed=sum(d['completed'] for d in details))
        for round_no in range(3):
            cell = [r for r in rows if r['cell'].endswith('-r' + str(round_no))]
            qids = [qid for r in cell for qid in r['query_ids']]
            if len(qids) != 740 or set(qids) != set(groups):
                raise ValueError('Round does not contain exactly the original 740 test queries')
            per_cell.append(dict(config=config, round=round_no, requests=len(cell),
                                 **bench.distribution([r['total_ms'] for r in cell])))
        for r, d in zip(rows, details):
            if not d['valid']:
                continue
            response = {v['query_id']: v for v in r['response']}
            if [v['query_id'] for v in r['response']] != r['query_ids']:
                raise ValueError('gRPC response order/identity differs')
            pools = next((e['ids'] for e in r['events'] if e['stage'] == 'shortlists'), [])
            for i, qid in enumerate(r['query_ids']):
                g = groups[qid]; selected = response[qid]['selected_id'] or None
                if config == 'mmbert':
                    gate, decision = d['gates'][i], d['decisions'][i]
                    if gate['query'] != g['query']['name'] or decision['query_index'] != i:
                        raise ValueError('Gate/response order mismatch')
                    if selected != decision['selected_id']:
                        raise ValueError('gRPC selection differs from serving decision')
                    if gate['policy'] != policy['policy_version']:
                        raise ValueError('Per-query gate policy differs')
                    shortlist = gate['candidate_ids']
                    routing = dict(model_called=decision['model_called'], model_completed=decision['model_completed'],
                                   gate_reason=gate['reason'], decision=decision['decision'],
                                   entropy=gate['features'].get('normalizedEntropy'))
                else:
                    shortlist = pools[i]
                    routing = dict(model_called=False, model_completed=False, gate_reason=None,
                                   decision='SELECT' if selected else 'NONE', entropy=None)
                result = dict(query_id=qid, suite=g['suite'], config=config, shortlist=shortlist,
                              **score_row(g, shortlist, selected, canonical), **routing)
                key = config, qid
                if key in unique and unique[key] != result:
                    raise ValueError('Prediction/routing changed across repetitions')
                unique[key] = result
    if not all_valid:
        raise ValueError('Infrastructure errors/fallback detected; preserve failed run, do not publish as valid')
    if len(unique) != 1480:
        raise ValueError('Expected two decisions for each of 740 test queries')
    for qid in groups:
        if unique['baseline', qid]['shortlist'] != unique['mmbert', qid]['shortlist']:
            raise ValueError('The two arms retrieved different ordered Top-5 lists')
    suites = {}
    for suite in ('test500', 'hard240'):
        suites[suite] = {}
        for config in ('baseline', 'mmbert'):
            rows = [r for r in unique.values() if r['suite'] == suite and r['config'] == config]
            positive = [r for r in rows if r['label'] == 'SELECT']
            negative = [r for r in rows if r['label'] == 'NONE' and r['scorable']]
            called = sum(r['model_called'] for r in rows)
            suites[suite][config] = dict(processed=len(rows), model_called=called,
                model_called_pct=100 * called / len(rows),
                select_queries=len(positive), select_correct=sum(r['correct'] for r in positive),
                select_accuracy_pct=100 * sum(r['correct'] for r in positive) / len(positive),
                select_wrong_code=sum(r['wrong_code'] for r in positive),
                select_returned_none=sum(r['returned_none'] for r in positive),
                known_none=len(negative), known_none_correct=sum(r['correct'] for r in negative),
                unscored=sum(not r['scorable'] for r in rows),
                reasons=dict(collections.Counter(r['gate_reason'] for r in rows if r['gate_reason'])))
    model_rows = [r for r in unique.values() if r['config'] == 'mmbert']
    accuracy = {}
    for config in ('baseline', 'mmbert'):
        rows = [r for r in unique.values() if r['config'] == config]
        scored = [r for r in rows if r['scorable']]
        positive = [r for r in rows if r['label'] == 'SELECT']
        selected = [r for r in scored if r['selected_id'] is not None]
        accuracy[config] = dict(processed=len(rows), scored=len(scored),
            unscored=len(rows)-len(scored), correct=sum(r['correct'] for r in scored),
            accuracy_pct=100*sum(r['correct'] for r in scored)/len(scored),
            select_correct=sum(r['correct'] for r in positive),
            select_queries=len(positive), select_accuracy_pct=100*sum(r['correct'] for r in positive)/len(positive),
            select_wrong_code=sum(r['wrong_code'] for r in positive),
            select_returned_none=sum(r['returned_none'] for r in positive),
            precision_selected_pct=100*sum(r['correct'] for r in selected)/len(selected) if selected else None)
    positives = [qid for qid in groups if groups[qid]['target'] < 5]
    paired = dict(repaired=sum(not unique['baseline', q]['correct'] and unique['mmbert', q]['correct'] for q in positives),
                  damaged=sum(unique['baseline', q]['correct'] and not unique['mmbert', q]['correct'] for q in positives))
    complete = (run / 'measurement/measurement-complete.json').exists()
    summary = dict(schema='confidence-gate-live.v1', valid=complete and all_valid,
        unique_test_queries=740, measured_repetitions=3, batch_queries_per_request=5, concurrency=1,
        model_called=sum(r['model_called'] for r in model_rows),
        model_called_pct=100 * sum(r['model_called'] for r in model_rows) / 740,
        full_740_accuracy_available=False, suites=suites, latency=latencies, cells=per_cell,
        warmup_excluded=sum(r['phase'] == 'warmup' for r in records),
        reasons=dict(collections.Counter(r['gate_reason'] for r in model_rows)),
        accuracy=accuracy, paired_select=paired,
        retrieval={s: dict(select_queries=sum(groups[q]['suite']==s for q in positives),
                           gold_in_top5=sum(groups[q]['suite']==s and unique['baseline', q]['gold_in_top5'] for q in positives))
                   for s in ('test500', 'hard240')},
        interpretation='mmbert config uses actual do-an ConfidenceGate; accuracy uses unique original gold IDs, not repetitions')
    bench.dump(run / 'summary.json', summary)
    with (run / 'query-results.jsonl').open('w', encoding='utf-8') as f:
        for row in unique.values():
            f.write(json.dumps(row, ensure_ascii=False) + '\n')
    with (run / 'latency.csv').open('w', encoding='utf-8-sig', newline='') as f:
        writer = csv.DictWriter(f, fieldnames=['config', 'requests', 'p50_ms', 'p95_ms',
            'completed_queries_per_second', 'invalid_requests', 'inference_requested', 'inference_completed'])
        writer.writeheader()
        for config, values in latencies.items():
            writer.writerow(dict(config=config, **{k: values[k] for k in writer.fieldnames if k != 'config'}))
    return summary


def run_live(run):
    run.mkdir(parents=True, exist_ok=False)
    started_es = False; started_model = False
    config = json.loads(PROFILE.read_text(encoding='utf-8-sig'))
    # GrpcLatencyHarness prefixes this suffix with material-goods-benchmark-;
    # keep the physical index in the isolated latency namespace.
    config.update(index_run='latency-' + run.name, routing='production-do-an-confidence-gate', workload='test')
    bench.dump(run / 'input-config.json', config)
    os.environ['LATENCY_CONFIG'] = str(run / 'input-config.json')
    original_args = bench.java_args
    def gated_args(folder, action, output):
        args = original_args(folder, action, output)
        if action in ('smoke', 'measure'):
            args[args.index('vn.softdreams.materialmatchingservice.benchmark.GrpcLatencyHarness')] = (
                'vn.softdreams.materialmatchingservice.benchmark.ConfidenceGateHarness')
        return args
    bench.java_args = gated_args
    bench.CONTAINERS[1] = 'thesis-confidence-gate-' + run.name
    try:
        bench.preflight_memory(run)
        if not (ROOT / 'target/latency-classpath.txt').exists():
            raise RuntimeError('Compile test harness and create target/latency-classpath.txt first')
        source = run / 'source/python'
        shutil.copytree(bench.INFERENCE / 'src/joint_matcher', source / 'joint_matcher',
                        ignore=shutil.ignore_patterns('__pycache__'))
        files = [POLICY, PROFILE, ROOT / 'src/main/resources/config/application-do-an.yml', Path(__file__),
                 ROOT / 'src/main/resources/config/adaptive/gate-entropy-synthetic-dev.v2.json',
                 ROOT / 'target/test-classes/vn/softdreams/materialmatchingservice/benchmark/ConfidenceGateHarness.class',
                 ROOT / 'target/latency-classpath.txt',
                 ROOT / 'src/test/java/vn/softdreams/materialmatchingservice/benchmark/ConfidenceGateHarness.java',
                 ROOT / 'src/test/java/vn/softdreams/materialmatchingservice/benchmark/GrpcLatencyHarness.java',
                 ROOT / 'src/main/java/vn/softdreams/materialmatchingservice/search/ConfidenceGate.java',
                 ROOT / 'src/main/java/vn/softdreams/materialmatchingservice/search/AdaptiveMaterialSearchService.java',
                 bench.INFERENCE / 'models/mmbert_joint_full/matcher.pt',
                 bench.E5 / 'model.onnx', OLD_DEV]
        files += [bench.SOURCE / n for n in ('catalog.json', 'source-groups.json')]
        files += list(source.rglob('*.py'))
        hashes = {str(p): bench.sha(p) for p in files}
        policy = json.loads(POLICY.read_text(encoding='utf-8-sig'))
        if policy['source_report_sha256'] != hashes[str(OLD_DEV)]:
            raise ValueError('Calibration provenance hash differs')
        packaged_policy = json.loads((ROOT / 'src/main/resources/config/adaptive/gate-entropy-synthetic-dev.v2.json').read_text(encoding='utf-8-sig'))
        if packaged_policy != policy:
            raise ValueError('Packaged serving policy differs from frozen calibration')
        bench.dump(run / 'hashes.json', hashes)
        protocol = dict(schema='confidence-gate-live.v1', config=config, seed=20261214,
            commit=bench.command(['git', 'rev-parse', 'HEAD'], cwd=ROOT),
            boundary='loopback gRPC send to complete response, real production AdaptiveMaterialSearchService',
            catalog_count=7679, test_queries=740, warmup_dev_queries=1130,
            gate_calibration=dict(queries=174, source_select_queries=166, fabricated_none_queries=8,
                                  catalog_count=875, policy=policy),
            rounds=3, batch=5, concurrency=1, warmup_min_requests=30, warmup_min_seconds=30,
            no_retries=True, grpc_deadline_seconds=30,
            model_id='mmbert-joint-full-epoch3', checkpoint_sha256=bench.CHECKPOINT,
            label_policy='Original SELECT gold ID; NONE only if all new candidate IDs are known negatives',
            configs={'baseline': 'HYBRID baseline', 'mmbert': 'ADAPTIVE do-an serving gate and acceptance checks'},
            disabled=['SQL/legacy', 'GTE', 'habit', 'online evaluation', 'feedback'])
        bench.dump(run / 'protocol.json', protocol)
        es = json.loads(bench.command([bench.DOCKER, 'inspect', bench.CONTAINERS[0]]))[0]
        if not es['State']['Running']:
            bench.command([bench.DOCKER, 'start', bench.CONTAINERS[0]]); started_es = True
        bench.command([bench.DOCKER, 'run', '-d', '--name', bench.CONTAINERS[1], '--cpus', '6', '--memory', '4g',
            '--publish', '127.0.0.1:18095:8095', '--mount', f'type=bind,source={source},target=/app/src,readonly',
            '--mount', f'type=bind,source={bench.INFERENCE / "models/mmbert_joint_full"},target=/app/models/mmbert_joint_full,readonly',
            '--env', 'PYTHONPATH=/app/src', '--env', 'MODEL_THREADS=6', '--env', 'MODEL_BATCH_SIZE=2',
            '--env', 'MODEL_QUEUE_SIZE=8', '--env', 'MODEL_MAX_REQUEST_SECONDS=10',
            'material-goods-matching-inference-joint-matcher:latest']); started_model = True
        bench.dump(run / 'model-ready.json', bench.health())
        bench.dump(run / 'containers.json', json.loads(bench.command([bench.DOCKER, 'inspect', *bench.CONTAINERS])))
        bench.preflight_memory(run)
        print('Preparing isolated catalog', flush=True)
        bench.launch(run, 'prepare', run / 'prepare', monitor=True)
        bench.launch(run, 'smoke', run / 'smoke', monitor=True)
        if any(not request_details(r)['valid'] for r in bench.read_jsonl(run / 'smoke/requests.jsonl')):
            raise RuntimeError('Smoke has fallback or infrastructure errors')
        print('Measuring baseline and serving gate: three rounds, batch 5, concurrency 1', flush=True)
        bench.launch(run, 'measure', run / 'measurement', monitor=True)
        if any(bench.sha(Path(p)) != value for p, value in hashes.items()):
            raise RuntimeError('Input/source changed during measurement')
        summary = summarize(run)
        print(json.dumps(summary, ensure_ascii=False), flush=True)
    except BaseException as error:
        bench.dump(run / 'failure.json', dict(error=str(error), epoch_ms=time.time()*1000))
        raise
    finally:
        if started_model:
            log = subprocess.run([str(bench.DOCKER), 'logs', bench.CONTAINERS[1]], capture_output=True,
                                 text=True, encoding='utf-8', errors='replace')
            (run / 'python.log').write_text(log.stdout + log.stderr, encoding='utf-8')
            subprocess.run([str(bench.DOCKER), 'stop', bench.CONTAINERS[1]], capture_output=True)
        if started_es:
            subprocess.run([str(bench.DOCKER), 'stop', bench.CONTAINERS[0]], capture_output=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('action', choices=['run', 'summarize'])
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.action == 'run':
        run_live(args.output.resolve())
    else:
        print(json.dumps(summarize(args.output.resolve()), ensure_ascii=False, indent=2))
