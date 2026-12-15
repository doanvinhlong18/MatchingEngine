"""Audit measured rows independently of the runner. Never computes matching quality."""
import argparse
import collections
import json
from pathlib import Path
from run_latency_benchmark import classify, dump, read_jsonl


def verify(run):
    folder=run/'measurement';rows=read_jsonl(folder/'requests.jsonl');windows=read_jsonl(folder/'cells.jsonl')
    protocol=json.loads((run/'protocol.json').read_text(encoding='utf-8-sig'))
    chunk_size=protocol['java_joint']['chunk']
    checks={};errors=[]
    checks['unique_request_ids']=len({r['request_id'] for r in rows})==len(rows)
    checks['cell_count']=len(windows)==24
    checks['no_rpc_errors_in_warm']=all(r['status']=='OK' for r in rows if r['phase']=='warm')
    checks['baseline_never_calls_python']=all(classify(r)['http_calls']==classify(r)['inference_requested']==0 for r in rows if r['config']=='baseline')
    checks['mmbert_every_eligible_query_requested']=all(classify(r)['eligible']==classify(r)['inference_requested'] for r in rows if r['config']=='mmbert')
    mm_full=[r for r in rows if r['config']=='mmbert' and r['phase']=='warm' and classify(r)['full_path']]
    checks['http_chunk_accounting']=all(
        len([e for e in r['events'] if e['stage']=='joint_http_attempt'])==(classify(r)['eligible']+chunk_size-1)//chunk_size
        and sum(e['groups'] for e in r['events'] if e['stage']=='joint_http_attempt')==classify(r)['eligible']
        and all(1<=e['groups']<=chunk_size for e in r['events'] if e['stage']=='joint_http_attempt')
        for r in mm_full)
    checks['main_without_fallback']=all(classify(r)['full_path'] for r in rows if r['phase']=='warm' or (r['phase']=='load' and r['concurrency']==1))
    measured=collections.defaultdict(list)
    for r in rows:
        if r['phase']=='warm':measured[(r['config'],r['batch_size'])].append(r)
    checks['warm_counts']=len(measured)==6 and all(len(group)=={1:2220,5:444,20:111}[batch] and sum(r['query_count'] for r in group)==2220 for (config,batch),group in measured.items())
    qids={};mismatch=[];cross_batch=collections.defaultdict(set)
    for r in rows:
        if r['phase']!='warm':continue
        ids=next((e['ids'] for e in r['events'] if e['stage']=='shortlists'),[])
        if len(ids)!=r['unique_query_count']:errors.append(f"shortlist_count:{r['request_id']}")
        for qid,candidates in zip(r['query_ids'],ids):
            if len(candidates)!=len(set(candidates)):errors.append(f"duplicate_candidate:{r['request_id']}")
            key=(r['batch_size'],qid)
            if key in qids and qids[key]!=candidates:mismatch.append(key)
            qids[key]=candidates;cross_batch[qid].add(tuple(candidates))
    checks['same_shortlist_rounds_arms_per_batch']=not mismatch and len(qids)==2220
    checks['no_structural_errors']=not errors
    # Last successful sequential warm-up precedes each measured cell and drains the single consumer.
    barriers=[]
    for w in windows:
        warm=[r for r in rows if r['phase']=='warmup' and r['config']==w['config'] and r['start_epoch_ms']<w['start_epoch_ms']]
        barriers.append(bool(warm) and classify(warm[-1])['full_path'])
    checks['successful_drain_barriers']=all(barriers)
    counts=collections.defaultdict(list)
    for r in rows:
        if r['phase']=='warmup':counts[r['config']].append(r)
    checks['warmup_minimum']=all(len(group)>=30 and group[-1]['start_epoch_ms']-group[0]['start_epoch_ms']+group[-1]['total_ms']>=30000 for group in counts.values())
    checks['load_windows']=all(w['wall_seconds']>=180 and w['issuance_seconds']==180 for w in windows if w['phase']=='load')
    checks['sampling_present']=bool(read_jsonl(folder/'resources.jsonl'))
    if protocol.get('trial_config',{}).get('require_all_load_complete'):
        checks['all_load_complete_without_fallback']=all(classify(r)['full_path'] and
            (r['config']=='baseline' or classify(r)['inference_completed']==classify(r)['eligible'])
            for r in rows if r['phase']=='load')
    effective=json.loads((folder/'effective-java-config.json').read_text()) if (folder/'effective-java-config.json').exists() else protocol['java_joint']
    checks['effective_java_matches_protocol']=effective==protocol['java_joint']
    payload={'run_id':run.name,'passed':all(checks.values()),'checks':checks,'structural_errors':errors,
             'shortlist_mismatch_count':len(mismatch),'unique_test_queries':len(cross_batch),
             'cross_batch_shortlist_variations':sum(len(v)>1 for v in cross_batch.values())}
    dump(run/'acceptance.json',payload)
    with (run/'request-results.jsonl').open('w',encoding='utf-8') as f:
        for r in rows:
            f.write(json.dumps({**r,**classify(r)},ensure_ascii=False)+'\n')
    return payload

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--run',type=Path,required=True);args=parser.parse_args()
    result=verify(args.run);print(json.dumps(result,indent=2));raise SystemExit(0 if result['passed'] else 1)
