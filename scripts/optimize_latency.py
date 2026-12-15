"""Bounded CPU tuning: dev screening, repeated finalists, identity check, full acceptance."""
import argparse
import json
import math
import os
from pathlib import Path
import shutil
import statistics
import subprocess
import time
import urllib.request

import run_latency_benchmark as bench
from verify_latency_artifacts import verify


def profiles():
    def profile(name, concurrency, chunk, batch, threads):
        return dict(name=name, java_joint=dict(concurrency=concurrency, chunk=chunk,
                    queue_timeout_ms=100, budget_ms=10000), python=dict(cpu=6, memory_gib=4,
                    threads=threads, inference_batch=batch, queue=8, budget_seconds=10))
    return [profile('original', 1, 4, 2, 6), profile('admission4', 4, 4, 2, 6)] + [
        profile(f'chunk5-b{batch}-t{threads}', 4, 5, batch, threads)
        for batch in (1, 2, 4, 5) for threads in (2, 4, 6)]


def progress(root, stage, **fields):
    value=dict(stage=stage, epoch_ms=time.time()*1000, **fields)
    bench.dump(root/'progress.json', value)
    print(json.dumps(value), flush=True)


def configure(root, folder, profile, workload='dev', seconds=60, concurrency=(1, 4), **extra):
    folder.mkdir(parents=True, exist_ok=False)
    config=dict(profile, index_run=root.name, workload=workload, load_seconds=seconds,
                load_concurrency=list(concurrency), rounds=1, startup='not measured in this trial', **extra)
    bench.dump(folder/'input-config.json', config)
    os.environ['LATENCY_CONFIG']=str(folder/'input-config.json')
    return config


def start_model(root, folder, profile):
    current=bench.CONTAINERS[1]
    if current.startswith('latency-opt-'):
        state=json.loads(bench.command([bench.DOCKER,'inspect',current]))[0]
        if state['State']['Running']:
            bench.command([bench.DOCKER,'stop',current])
    name='latency-opt-'+root.name.removeprefix('latency-')+'-'+folder.name
    bench.CONTAINERS[1]=name
    source=root/'source/python'
    bench.command([bench.DOCKER,'run','-d','--name',name,'--cpus','6','--memory','4g',
                   '--publish','127.0.0.1:18095:8095',
                   '--mount',f'type=bind,source={source},target=/app/src,readonly',
                   '--mount',f'type=bind,source={bench.INFERENCE / "models/mmbert_joint_full"},target=/app/models/mmbert_joint_full,readonly',
                   '--env','PYTHONPATH=/app/src','--env',f'MODEL_THREADS={profile["python"]["threads"]}',
                   '--env',f'MODEL_BATCH_SIZE={profile["python"]["inference_batch"]}',
                   '--env','MODEL_QUEUE_SIZE=8','--env','MODEL_MAX_REQUEST_SECONDS=10',
                   'material-goods-matching-inference-joint-matcher:latest'])
    began=time.monotonic();identity=bench.health()
    bench.dump(folder/'python-ready.json',dict(ms=(time.monotonic()-began)*1000,identity=identity))
    bench.preflight_memory(folder)
    bench.freeze(folder)


def save_python_log(folder):
    result=subprocess.run([str(bench.DOCKER),'logs',bench.CONTAINERS[1]],capture_output=True,
                          text=True,encoding='utf-8',errors='replace')
    (folder/'python.log').write_text(result.stdout+result.stderr,encoding='utf-8')


def trial_summary(folder):
    summary=bench.summarize(folder)
    rows=bench.read_jsonl(folder/'measurement/requests.jsonl')
    effective=json.loads((folder/'measurement/effective-java-config.json').read_text())
    config=json.loads((folder/'input-config.json').read_text())
    measured=[r for r in rows if r['phase']=='load']
    warm=[r for r in rows if r['phase']=='warmup']
    chunk=config['java_joint']['chunk']
    counts_ok=all(len([e for e in r['events'] if e['stage']=='joint_http_attempt'])==
                  (bench.classify(r)['eligible']+chunk-1)//chunk for r in measured
                  if bench.classify(r)['full_path'])
    checks=dict(completed=(folder/'measurement/measurement-complete.json').exists(),
                expected_cells=len(summary['cells'])==len(config['load_concurrency']),
                all_requests_full=bool(measured) and all(bench.classify(r)['full_path'] for r in measured),
                all_eligible_inferred=all(bench.classify(r)['eligible']==bench.classify(r)['inference_completed'] for r in measured),
                warmup_valid=bool(warm) and all(bench.classify(r)['full_path'] for r in warm),
                chunk_accounting=counts_ok, effective_java=effective==config['java_joint'])
    summary.update(valid=all(checks.values()),checks=checks,profile=config['name'])
    bench.dump(folder/'trial-summary.json',summary)
    return summary


def rank_screen(summaries):
    eligible=[]
    for name,summary in summaries.items():
        if not summary['valid']: continue
        cell=next(c for c in summary['cells'] if c['concurrency']==4)
        eligible.append((name,cell))
    return [name for name,_ in sorted(eligible,key=lambda pair:(-pair[1]['full_path_queries_per_second'],
            pair[1]['full_path_latency']['p95_ms'],pair[0]))[:2]]


def rank_finalists(results):
    ranked=[]
    for name,runs in results.items():
        if len(runs)!=3 or not all(r['valid'] for r in runs): continue
        cells=[r['cells'][0] for r in runs]
        throughput=statistics.median(c['full_path_queries_per_second'] for c in cells)
        p95=statistics.median(c['full_path_latency']['p95_ms'] for c in cells)
        ram=statistics.median(max((v['max_rss_mib'] for v in c['resources'].values()),default=0) for c in cells)
        ranked.append(dict(name=name,median_query_per_second=throughput,median_p95_ms=p95,median_max_rss_mib=ram))
    return sorted(ranked,key=lambda r:(-r['median_query_per_second'],r['median_p95_ms'],r['median_max_rss_mib'],r['name']))


def decisions(folder):
    if not (folder/'identity/identity-complete.json').exists():
        raise RuntimeError('Identity pass incomplete')
    rows=bench.read_jsonl(folder/'identity/requests.jsonl')
    result={}
    for row in rows:
        if row['phase']!='identity': continue
        if not bench.classify(row)['full_path']: raise RuntimeError('Identity pass contains fallback/error')
        ids=next(e['ids'] for e in row['events'] if e['stage']=='shortlists')
        chosen=next(e['decisions'] for e in row['events'] if e['stage']=='joint_decisions')
        if len(chosen)!=len(row['query_ids']): raise RuntimeError('Identity requires all five-candidate queries')
        response={r['query_id']:r for r in row['response']}
        for outcome in chosen:
            index=outcome['query_index'];qid=row['query_ids'][index]
            if qid in result or not outcome['success']: raise RuntimeError('Identity duplication/failure')
            result[qid]=dict(shortlist=ids[index],decision=outcome['decision'],response=response[qid])
    if len(result)!=740: raise RuntimeError(f'Expected 740 identity rows, got {len(result)}')
    return result


def compare_identity(reference, actual):
    keys=set(reference)|set(actual)
    return [qid for qid in sorted(keys) if reference.get(qid)!=actual.get(qid)]


def frozen_identity(root, folder, reference):
    """Compare inference on the exact original ordered shortlist, independently of ES tie order."""
    catalog={c['id']:c for c in json.loads((bench.SOURCE/'catalog.json').read_text(encoding='utf-8'))}
    queries={g['query_id']:g['query']['name'] for g in json.loads((bench.SOURCE/'source-groups.json').read_text(encoding='utf-8'))}
    original=[r for r in bench.read_jsonl(root/'reference/identity/requests.jsonl') if r['phase']=='identity']
    config=json.loads((folder/'input-config.json').read_text(encoding='utf-8'))
    inputs=[]
    for row in original:
        groups=[]
        for qid in row['query_ids']:
            candidates=[]
            for cid in reference[qid]['shortlist']:
                candidate=catalog[cid];unit=(candidate.get('unitName') or '').strip() or None
                candidates.append(dict(id=cid,name=candidate['materialGoodsName'],unit=unit))
            groups.append(dict(query_id=qid,query=dict(name=queries[qid]),candidates=candidates))
        inputs.append(groups)
    bench.dump(folder/'identity-inputs.json',inputs)
    results={}
    with (folder/'identity-results.jsonl').open('w',encoding='utf-8') as output:
        for groups in inputs:
            chunk=config['java_joint']['chunk']
            for offset in range(0,len(groups),chunk):
                batch=groups[offset:offset+chunk]
                request=urllib.request.Request('http://127.0.0.1:18095/v1/joint-match',
                    data=json.dumps(dict(schema_version='joint-match.v1',groups=batch)).encode('utf-8'),
                    headers={'Content-Type':'application/json','X-Request-Timeout-Ms':'10000'})
                with urllib.request.urlopen(request,timeout=10) as response: payload=json.load(response)
                if payload.get('schema_version')!='joint-match.v1' or len(payload['results'])!=len(batch):
                    raise RuntimeError('Invalid frozen identity response')
                by_id={r['query_id']:r for r in payload['results']}
                if len(by_id)!=len(batch): raise RuntimeError('Duplicate identity response')
                for group in batch:
                    result=by_id[group['query_id']];ids=[c['id'] for c in group['candidates']]
                    if (result.get('candidate_ids')!=ids or result.get('failure_reason') is not None
                        or result.get('checkpoint_sha256')!=bench.CHECKPOINT
                        or result.get('model_id')!='mmbert-joint-full-epoch3'):
                        raise RuntimeError('Frozen identity mapping/checkpoint failure')
                    logits=result['logits'];probs=result['probabilities']
                    if len(logits)!=6 or len(probs)!=6 or not all(math.isfinite(v) for v in logits+probs):
                        raise RuntimeError('Invalid identity scores')
                    maximum=max(logits);denominator=sum(math.exp(v-maximum) for v in logits)
                    if any(abs(p-math.exp(v-maximum)/denominator)>1e-4 for p,v in zip(probs,logits)):
                        raise RuntimeError('Invalid identity softmax')
                    winner=max(range(6),key=probs.__getitem__)
                    if (result['raw_decision']!=('NONE' if winner==5 else 'SELECT') or
                        result['selected_index']!=(None if winner==5 else winner)):
                        raise RuntimeError('Invalid identity decision')
                    decision='NONE' if winner==5 else ids[winner]
                    results[group['query_id']]=decision
                    output.write(json.dumps(dict(query_id=group['query_id'],candidate_ids=ids,decision=decision,
                                                expected=reference[group['query_id']]['decision']))+'\n');output.flush()
    mismatches=[qid for qid in reference if results.get(qid)!=reference[qid]['decision']]
    check=dict(passed=len(results)==740 and not mismatches,queries=len(results),mismatches=mismatches,
               method='Original ordered Top-5 replayed to real HTTP inference; no retrieval or labels',
               input_sha256=bench.sha(folder/'identity-inputs.json'))
    bench.dump(folder/'identity-check.json',check)
    return check


def verify_resume(root):
    if json.loads((root/'matrix.json').read_text()) != profiles():
        raise RuntimeError('Resume matrix differs from frozen matrix')
    for source in (root/'source/python/joint_matcher').glob('*.py'):
        if bench.sha(source)!=bench.sha(bench.INFERENCE/'src/joint_matcher'/source.name):
            raise RuntimeError('Python source changed since original suite')
    reference=root/'reference'
    for stored,digest in json.loads((reference/'hashes.json').read_text()).items():
        if bench.sha(Path(stored))!=digest:
            raise RuntimeError(f'Resume input checksum changed: {stored}')
    for kind,live in [('main',bench.ROOT/'src/main/java'),('test',bench.ROOT/'src/test/java')]:
        frozen=reference/'source/java'/kind
        for source in frozen.rglob('*.java'):
            if bench.sha(source)!=bench.sha(live/source.relative_to(frozen)):
                raise RuntimeError('Java source changed since original suite')
    return decisions(reference)


def next_attempt(root,name,marker):
    number=0
    while True:
        folder=root/(name if number==0 else f'{name}-retry-{number}')
        if not folder.exists() or (folder/marker).exists(): return folder
        number+=1


def execute(root,resume=False):
    if resume:
        reference=verify_resume(root)
        if (root/'failure.json').exists():
            (root/'failure.json').rename(root/f'failure-preserved-{int(time.time())}.json')
        bench.dump(root/f'resume-{int(time.time())}.json',dict(checksums_verified=True,epoch_ms=time.time()*1000))
        shutil.copy2(__file__,root/f'source/optimize_latency-resume-{int(time.time())}.py')
    else:
        root.mkdir(parents=True,exist_ok=False)
        (root/'source/python').mkdir(parents=True)
        shutil.copytree(bench.INFERENCE/'src/joint_matcher',root/'source/python/joint_matcher',
                        ignore=shutil.ignore_patterns('__pycache__'))
        shutil.copy2(__file__,root/'source/optimize_latency.py')
    candidates=profiles()
    if not resume: bench.dump(root/'matrix.json',candidates)
    bench.command([bench.DOCKER,'start','latency-ch5-es'])
    until=time.monotonic()+120
    while True:
        try:
            with urllib.request.urlopen('http://127.0.0.1:19200/_cluster/health?wait_for_status=yellow',timeout=3): break
        except OSError:
            if time.monotonic()>until: raise
            time.sleep(.5)
    if not resume:
        reference_folder=root/'reference'
        configure(root,reference_folder,candidates[0],workload='test')
        progress(root,'reference')
        start_model(root,reference_folder,candidates[0])
        bench.launch(reference_folder,'prepare',reference_folder/'prepare',monitor=True)
        bench.launch(reference_folder,'identity',reference_folder/'identity',monitor=True)
        reference=decisions(reference_folder);bench.dump(root/'reference-decisions.json',reference)
        save_python_log(reference_folder)
    else:
        with urllib.request.urlopen('http://127.0.0.1:19200/_cat/indices/material-goods-benchmark-'+root.name+'*?format=json') as response:
            indices=json.load(response)
        if not any(int(index.get('docs.count','0'))==7679 for index in indices):
            raise RuntimeError('Resume catalog index missing or incorrect size')
    screened={}
    for index,profile in enumerate(candidates):
        folder=next_attempt(root,f'screen-{index:02d}','trial-summary.json')
        if (folder/'trial-summary.json').exists():
            summary=json.loads((folder/'trial-summary.json').read_text())
            config=json.loads((folder/'input-config.json').read_text())
            if any(config.get(k)!=v for k,v in profile.items()): raise RuntimeError('Reused trial configuration mismatch')
            screened[profile['name']]=summary
            continue
        configure(root,folder,profile)
        progress(root,'screening',profile=profile['name'],number=index+1,total=len(candidates))
        start_model(root,folder,profile)
        bench.launch(folder,'configured-load',folder/'measurement',monitor=True)
        summary=trial_summary(folder);save_python_log(folder);screened[profile['name']]=summary
        bench.dump(root/'screening.json',screened)
    finalists=rank_screen(screened)
    bench.dump(root/'finalists.json',finalists)
    if not finalists: raise RuntimeError('No screening configuration completed all model calls')
    repeated={name:[] for name in finalists}
    by_name={p['name']:p for p in candidates}
    for repeat in range(3):
        for name in (finalists if repeat%2==0 else list(reversed(finalists))):
            folder=next_attempt(root,f'final-{name}-r{repeat+1}','trial-summary.json')
            if (folder/'trial-summary.json').exists():
                repeated[name].append(json.loads((folder/'trial-summary.json').read_text()))
                continue
            configure(root,folder,by_name[name],seconds=180,concurrency=(4,))
            progress(root,'finalists',profile=name,round=repeat+1)
            start_model(root,folder,by_name[name])
            bench.launch(folder,'configured-load',folder/'measurement',monitor=True)
            repeated[name].append(trial_summary(folder));save_python_log(folder)
            bench.dump(root/'repeated.json',repeated)
    ranking=rank_finalists(repeated);bench.dump(root/'ranking.json',ranking)
    selected=None
    for rank in ranking:
        profile=by_name[rank['name']];folder=next_attempt(root,f'identity-fixed-{profile["name"]}','identity-check.json')
        if (folder/'identity-check.json').exists():
            if json.loads((folder/'identity-check.json').read_text())['passed']:
                selected=profile;break
            continue
        configure(root,folder,profile,workload='test')
        progress(root,'identity-check',profile=profile['name'])
        start_model(root,folder,profile)
        check=frozen_identity(root,folder,reference)
        save_python_log(folder)
        if check['passed']:
            selected=profile;break
    if selected is None: raise RuntimeError('No finalist preserved all 740 decisions')
    bench.dump(root/'selected-profile.json',selected)
    acceptance=next_attempt(root,'acceptance','acceptance.json')
    if acceptance.exists(): raise RuntimeError('Acceptance already completed; inspect existing result')
    configure(root,acceptance,selected,workload='test',seconds=180,concurrency=(1,2,4),require_all_load_complete=True)
    progress(root,'acceptance',profile=selected['name'])
    start_model(root,acceptance,selected)
    # Fresh process restarts under the selected configuration, no cache clearing.
    starts=[]
    for i in range(3):
        bench.command([bench.DOCKER,'stop',bench.CONTAINERS[1]])
        began=time.monotonic();bench.command([bench.DOCKER,'start',bench.CONTAINERS[1]])
        identity=bench.health();python_ms=(time.monotonic()-began)*1000
        folder=acceptance/f'startup-{i+1}';bench.launch(acceptance,'startup',folder,monitor=True)
        starts.append(dict(restart=i+1,python_ready_ms=python_ms,identity=identity,
                           java_process=json.loads((folder/'process.json').read_text())))
    bench.dump(acceptance/'startup-verified.json',starts)
    bench.launch(acceptance,'measure',acceptance/'measurement',monitor=True)
    summary=bench.summarize(acceptance);audit=verify(acceptance);save_python_log(acceptance)
    if not summary['main_comparison_valid'] or not audit['passed']:
        raise RuntimeError('Selected configuration failed full acceptance; results preserved')
    profile_dir=bench.ROOT/'benchmark/profiles';profile_dir.mkdir(exist_ok=True)
    bench.dump(profile_dir/'mmbert-cpu-selected.json',selected)
    java=selected['java_joint'];python=selected['python']
    (profile_dir/'application-mmbert-cpu-selected.yml').write_text(
        '# Opt-in only; limits verified in local benchmark.\nmaterial-matching:\n  search:\n    joint-matcher:\n'
        f'      concurrency: {java["concurrency"]}\n      batch-size: {java["chunk"]}\n'
        '      queue-timeout: 100ms\n      request-timeout: 10s\n',encoding='utf-8')
    (profile_dir/'mmbert-cpu-selected.env').write_text(
        f'MODEL_THREADS={python["threads"]}\nMODEL_BATCH_SIZE={python["inference_batch"]}\n'
        'MODEL_QUEUE_SIZE=8\nMODEL_MAX_REQUEST_SECONDS=10\n',encoding='utf-8')
    bench.dump(root/'completion.json',dict(passed=True,selected=selected,acceptance=str(acceptance)))
    progress(root,'completed',profile=selected['name'])


if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--output',type=Path,required=True);parser.add_argument('--resume',action='store_true');args=parser.parse_args()
    root=args.output.resolve()
    try:
        execute(root,resume=args.resume)
    except BaseException as error:
        if root.exists(): bench.dump(root/'failure.json',dict(error=str(error),epoch_ms=time.time()*1000))
        raise
    finally:
        if bench.CONTAINERS[1].startswith('latency-opt-'):
            subprocess.run([str(bench.DOCKER),'stop',bench.CONTAINERS[1]],capture_output=True)
        subprocess.run([str(bench.DOCKER),'stop','latency-ch5-es'],capture_output=True)
