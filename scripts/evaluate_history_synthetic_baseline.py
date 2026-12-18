"""Freeze synthetic query splits, score live rankings and calibrate entropy on dev only."""
import argparse
import collections
import hashlib
import json
import math
import re
from pathlib import Path

from build_synthetic_company_seed import fold, normal, sha, sql_id

TEMPERATURES=(.005,.01,.02,.05,.1,.2,.5,1.)


def dump(path,value):path.write_text(json.dumps(value,ensure_ascii=False,indent=2),encoding='utf-8')


def group_key(text):
    # Remove model digits and packaging numbers: neighboring model variants stay together.
    return ' '.join(re.findall('[a-z]+',fold(text).replace('vòng bi','bac dan').replace('phuộc','giam xoc')))


def build(root,old):
    catalog=json.loads((root/'catalog-after.json').read_text(encoding='utf-8'))
    current={sql_id(c['id_db']):c for c in catalog if c['active']}
    old_queries=json.loads((old/'engine-queries.json').read_text(encoding='utf-8'))
    supplement=json.loads((root/'supplement-queries.json').read_text(encoding='utf-8'))
    old_meta=json.loads((old/'queries.json').read_text(encoding='utf-8'))
    old_catalog=json.loads((old/'catalog.json').read_text(encoding='utf-8'))
    parent_names={c['source_material_id']:c['source_name'] for c in old_catalog}
    origin={q['id']:parent_names[q['group_id']] for q in old_meta}
    origin.update({q['queryId']:q['rawDescription'] for q in supplement})
    unique={};excluded=[]
    names={normal(c['name']) for c in current.values()}
    compact=[re.sub('[^a-z0-9]','',fold(c['name'])) for c in current.values()]
    old_by_id={q['id']:q for q in old_meta}
    for row in old_queries+supplement:
        q=dict(row);q['origin']='history_supplement' if row in supplement else 'synthetic_seed'
        expected=q['expectedMaterialGoodsIds']
        if expected and (len(expected)!=1 or expected[0] not in current):raise ValueError('Target is not in active catalog')
        if q['expectedStatus']=='NONE':
            m=old_by_id[q['queryId']]['negative_to_model']
            if normal(q['rawDescription']) in names or any(re.sub('[^a-z0-9]','',fold(m)) in s for s in compact):
                excluded.append({'queryId':q['queryId'],'reason':'negative_model_or_name_now_present'});continue
        key=normal(q['rawDescription'])
        if key in unique:
            if unique[key]['expectedMaterialGoodsIds']!=expected:raise ValueError('Duplicate query with conflicting labels')
            continue
        q['familyKey']=group_key(origin[q['queryId']])
        # Fixed seed and family partition, selected without retrieval predictions or labels.
        h=hashlib.sha256(('history-synthetic-split-v1|'+q['familyKey']).encode()).digest()
        q['split']='dev' if int.from_bytes(h[:4],'big')%10<3 else 'test'
        q['synthetic']=True
        unique[key]=q
    rows=sorted(unique.values(),key=lambda q:q['queryId'])
    dump(root/'benchmark-queries.json',rows)
    dump(root/'dev-queries.json',[q for q in rows if q['split']=='dev'])
    dump(root/'test-queries.json',[q for q in rows if q['split']=='test'])
    dump(root/'dataset-protocol.json',{
        'schema':'history-synthetic-benchmark.v1','catalog_count':len(current),'query_count':len(rows),
        'split_counts':{s:dict(collections.Counter(q['expectedStatus'] for q in rows if q['split']==s)) for s in ('dev','test')},
        'family_groups':{s:len({q['familyKey'] for q in rows if q['split']==s}) for s in ('dev','test')},
        'queries_sha256':sha(root/'benchmark-queries.json'),'catalog_sha256':sha(root/'catalog-after.json'),
        'excluded_changed_negatives':excluded,'labels':'Constructed synthetic identities; not independently human adjudicated',
        'split_method':'Family name with all numeric tokens removed, seed history-synthetic-split-v1, 30% dev / 70% test buckets',
        'baseline_definition':'Before: Top-1 except every Top-5 hard-conflicting. After: promote complete name-token identity, require model/name evidence and no hard conflict; otherwise abstain. No mmBERT.',
        'temperature_grid':TEMPERATURES,'entropy_grid':'0.00..0.99 step 0.01',
        'calibration_target_precision':.99,'calibration_minimum_nonexact_samples':30,
        'test_used_to_fit':False})
    print((root/'dataset-protocol.json').read_text(encoding='utf-8'))


def is_correct(query,prediction):
    return prediction in query['expectedMaterialGoodsIds'] if query['expectedStatus']=='SELECT' else prediction is None


def entropy(scores,t):
    if len(scores)!=5:raise ValueError('Need exactly five scores')
    weights=[math.exp((s-scores[0])/t) for s in scores];total=sum(weights)
    return -sum((w/total)*math.log(w/total) for w in weights if w>0)/math.log(5)


def eligible(f):
    scores=f.get('baselineScores',[])
    return (len(scores)==5 and all(math.isfinite(s) and 0<=s<=1 for s in scores)
       and all(a>=b for a,b in zip(scores,scores[1:])) and scores[0]>scores[1]
       and f.get('semanticAvailable') is True and f.get('hardConflict') is False
       and f.get('exactCount')==0 and f.get('candidateCount',0)>=5
       and (not f.get('retrievalEvidenceRequired') or (f.get('branchAgreement') is True
            and (f.get('nameAnchorMatch') is True or (f.get('modelOnlyQuery') is True and f.get('modelCodeAgreement') is True))
            and f.get('_modelIdentityOk') is True)))


def index_report(path,queries):
    report=json.loads(path.read_text(encoding='utf-8-sig'))
    rows={r['queryId']:r for r in report['rows']}
    if len(rows)!=len(report['rows']) or rows.keys()!={q['queryId'] for q in queries}:raise ValueError('Incomplete/duplicate query responses')
    for q in queries:
        r=rows[q['queryId']]
        if normal(q['rawDescription'])!=normal(r['query']):raise ValueError('Response query mismatch')
        if len({c['id'] for c in r['top5']})!=len(r['top5']):raise ValueError('Duplicate shortlist ID')
        r['features']['_modelIdentityOk']=not r.get('models') or r['features'].get('modelCodeAgreement') is True
    return report,rows


def prediction(row):
    if 'baselineSelectedMaterialId' in row:return row['baselineSelectedMaterialId']
    top=row['top5']
    return top[0]['id'] if top and not all(c.get('hardConflicts') for c in top) else None


def metrics(queries,rows):
    positive=[q for q in queries if q['expectedStatus']=='SELECT'];negative=[q for q in queries if q['expectedStatus']=='NONE']
    def correct(q):return is_correct(q,prediction(rows[q['queryId']]))
    hits=sum(any(c['id'] in q['expectedMaterialGoodsIds'] for c in rows[q['queryId']]['top5']) for q in positive)
    return {'queries':len(queries),'SELECT':len(positive),'NONE':len(negative),
        'correct':sum(correct(q) for q in queries),'accuracy':sum(correct(q) for q in queries)/len(queries),
        'select_top1_correct':sum(bool(rows[q['queryId']]['top5']) and rows[q['queryId']]['top5'][0]['id'] in q['expectedMaterialGoodsIds'] for q in positive),
        'select_top1_accuracy':sum(bool(rows[q['queryId']]['top5']) and rows[q['queryId']]['top5'][0]['id'] in q['expectedMaterialGoodsIds'] for q in positive)/len(positive),
        'select_recall5':hits/len(positive),'select_recall5_count':hits,
        'none_correct':sum(correct(q) for q in negative),
        'history_slice':{'queries':sum(q['origin']=='history_supplement' for q in queries),
                         'correct':sum(correct(q) for q in queries if q['origin']=='history_supplement')}}


def summarize(root,before,after):
    qs=json.loads((root/'benchmark-queries.json').read_text(encoding='utf-8'))
    b,br=index_report(before,qs);a,ar=index_report(after,qs)
    protocol=json.loads((root/'dataset-protocol.json').read_text(encoding='utf-8'))
    if b['aliasMapping']!=a['aliasMapping'] or b['catalogActiveCount']!=a['catalogActiveCount'] or a['catalogActiveCount']!=protocol['catalog_count']:
        raise ValueError('Before/after catalog differs')
    dev=[q for q in qs if q['split']=='dev'];test=[q for q in qs if q['split']=='test']
    cand=[q for q in dev if eligible(ar[q['queryId']]['features'])]
    options=[]
    for t in TEMPERATURES:
        values=[(entropy(ar[q['queryId']]['features']['baselineScores'],t),
                is_correct(q,ar[q['queryId']]['top5'][0]['id'])) for q in cand]
        for n in range(100):
            h=n/100;accepted=[correct for e,correct in values if e<=h]
            if len(accepted)>=30 and sum(accepted)/len(accepted)>=.99:
                options.append((len(accepted),sum(accepted)/len(accepted),t,-h))
    if not options:raise ValueError('No qualifying entropy policy: retain old file; do not invent calibration')
    count,precision,t,nh=max(options);h=-nh
    policy={'schema_version':2,'calibrated':True,'method':'top5-score-entropy.v1','score_source':'attribute-adjusted-rrf-top5.v1',
       'policy_version':'history-synthetic-'+sha(after)[:12]+'.v2',
       'embedding_model_id':'intfloat/multilingual-e5-small@919cfbe11fbf4f1b9bb321007c46c14feaf84227',
       'temperature':t,'max_normalized_entropy':h,'accepted_samples':count,'dev_precision':precision,
       'precision_target':.99,'minimum_samples':30,'dev_queries':len(dev),'eligible_nonexact_dev':len(cand),
       'source_report_sha256':sha(after),'dataset_sha256':sha(root/'benchmark-queries.json'),
       'label_scope':'history-derived synthetic; not independently adjudicated; held-out family split',
       'retrieval_evidence_required':True,'test_used_to_fit':False}
    dump(root/'calibrated-policy.json',policy)
    def routing(queries,t,h):
        accepted=[];model=[];rejected=[]
        for q in queries:
            r=ar[q['queryId']];f=r['features']
            exact=r['reason']=='unique_literal_exact'
            bypass=exact or (eligible(f) and entropy(f['baselineScores'],t)<=h)
            if bypass:accepted.append(q)
            elif len(r['top5'])<5 or r['reason']=='all_candidates_attribute_conflict':rejected.append(q)
            else:model.append(q)
        good=sum(is_correct(q,ar[q['queryId']]['top5'][0]['id']) for q in accepted)
        return {'queries':len(queries),'baseline_accepted':len(accepted),'baseline_accepted_correct':good,
          'baseline_accepted_precision':good/len(accepted) if accepted else None,
          'deterministic_abstentions':len(rejected),
          'mmbert_required':len(model),'mmbert_call_rate':len(model)/len(queries),
          'model_inference_performed':False}
    summary={'dataset':protocol,
        'measurement_protocol':json.loads((root/'measurement-protocol.json').read_text(encoding='utf-8')),
        'baseline_definition':'Before: Top-1 unless all Top-5 conflict. After: full-name identity promotion with model/name-evidence acceptance or abstention. The initial dataset protocol describes the pre-improvement baseline only.',
        'baseline_dev_before':metrics(dev,br),'baseline_dev_after':metrics(dev,ar),
        'baseline_test_before':metrics(test,br),'baseline_test_after':metrics(test,ar),
        'new_policy':policy,'dev_routing':routing(dev,t,h),'test_routing':routing(test,t,h),
        'test_old_policy_routing':routing(test,.05,.74),
        'limitations':['Synthetic catalog and labels constructed from history, no independent adjudication.',
           'No mmBERT accuracy or new latency was measured; DB alias expansion disabled in harness.',
           'Before disables identity guards; both runs share the current extractor, catalog and code revision.']}
    dump(root/'baseline-gate-summary.json',summary)
    print(json.dumps(summary,ensure_ascii=False,indent=2))


if __name__=='__main__':
    p=argparse.ArgumentParser();sub=p.add_subparsers(dest='mode',required=True)
    b=sub.add_parser('build');b.add_argument('--root',type=Path,required=True);b.add_argument('--old',type=Path,required=True)
    s=sub.add_parser('summarize');s.add_argument('--root',type=Path,required=True);s.add_argument('--before',type=Path,required=True);s.add_argument('--after',type=Path,required=True)
    args=p.parse_args()
    if args.mode=='build':build(args.root,args.old)
    else:summarize(args.root,args.before,args.after)
