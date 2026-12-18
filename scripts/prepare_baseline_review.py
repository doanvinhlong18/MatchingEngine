"""Freeze matching history, export human-review tables, optionally score reviewed SELECT IDs.

No SQL, inference, label generation or serving configuration changes are performed.
"""
import argparse
import csv
import gzip
import hashlib
import json
import shutil
import unicodedata
from collections import Counter
from datetime import datetime
from pathlib import Path


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def key_for(event):
    raw = (event.get('query') or {}).get('originalText', event.get('queryText', ''))
    normalized = ' '.join(unicodedata.normalize('NFC', raw).casefold().split())
    value = '|'.join([event.get('sourceId') or '', event.get('companyId') or '', normalized])
    return hashlib.sha256(value.encode('utf-8')).hexdigest()[:24]


def save_csv(path, rows):
    if not rows:
        return
    with path.open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def reviewed_metrics(events, label_path, catalog):
    with label_path.open(encoding='utf-8-sig', newline='') as stream:
        rows = list(csv.DictReader(stream))
    labels = {}
    for row in rows:
        status = row.get('gold_status', '').strip().upper()
        if status in ('', 'UNDETERMINED'):
            continue
        if status not in ('SELECT', 'NONE'):
            raise ValueError('gold_status must be SELECT, NONE or UNDETERMINED')
        key = row['query_key']
        if key not in events or key in labels:
            raise ValueError('Unknown or duplicate query_key in reviewed labels: ' + key)
        target = row.get('gold_material_id', '').strip()
        if (status == 'SELECT') != bool(target):
            raise ValueError('SELECT needs a target ID; NONE must not have one: ' + key)
        if status == 'SELECT' and catalog:
            query = events[key]
            if not any(c.get('materialGoodsId') == target and c.get('companyId') == query.get('companyId')
                       and c.get('sourceId') == query.get('sourceId') for c in catalog):
                raise ValueError('Target is outside this query tenant/catalog: ' + key)
        labels[key] = (status, target)
    selected = {k: t for k, (s, t) in labels.items() if s == 'SELECT'}
    stages = {
        'BM25': lambda e: e.get('retrieval', {}).get('lexicalTop20', []),
        'E5': lambda e: e.get('retrieval', {}).get('semanticTop20', []),
        'RRF_before_attributes': lambda e: e.get('rrfTop20BeforeAttributes', []),
        'baseline_after_attributes': lambda e: e.get('baselineTop20', []),
    }
    metrics = {}
    for name, getter in stages.items():
        metrics[name] = {'select_labels': len(selected)}
        for limit in (1, 5, 20):
            hits = sum(any(c.get('materialGoodsId') == target for c in getter(events[k])[:limit])
                       for k, target in selected.items())
            metrics[name]['recall_at_' + str(limit)] = hits / len(selected) if selected else None
    decisions = {}
    for name in ('baseline', 'mmbert_completed', 'grpc_returned'):
        scored = []
        for key, (status, target) in labels.items():
            e = events[key]
            if name == 'baseline':
                top = e.get('shortlistTop5', [])
                prediction = top[0].get('materialGoodsId') if top else None
            elif name == 'mmbert_completed':
                model = e.get('model', {})
                if not model.get('completed') or model.get('failure'):
                    continue
                prediction = model.get('selectedMaterialId') if model.get('rawDecision') == 'SELECT' else None
            else:
                result = e.get('_grpc_result')
                if not result:
                    continue
                material_rows = (result.get('matched') or {}).get('rows', [])
                prediction = material_rows[0].get('materialGoodsId') if material_rows else None
            scored.append((prediction == target if status == 'SELECT' else prediction is None))
        decisions[name] = {'scored': len(scored), 'correct': sum(scored),
                           'accuracy': sum(scored) / len(scored) if scored else None}
    return {'reviewed': len(labels), 'unreviewed': len(events) - len(labels),
            'labels': dict(Counter(status for status, _ in labels.values())), 'stages': metrics,
            'historical_decisions': decisions,
            'scope': 'Historical captured rankings only; no rerun or automatic calibration'}


def score_live_baseline(report, events, labels, catalog):
    """Use the same reviewed target IDs on newly retrieved branches; never infer NONE labels."""
    live = {}
    by_text = {}
    for key, event in events.items():
        text = ' '.join(unicodedata.normalize('NFC', event['query']['originalText']).casefold().split())
        if text in by_text:
            raise ValueError('Live report requires a single company/source per query text')
        by_text[text] = (key, event)
    for row in report['rows']:
        text = ' '.join(unicodedata.normalize('NFC', row['query']).casefold().split())
        if text not in by_text:
            raise ValueError('Unknown query in live report')
        key, old = by_text[text]
        if key in live:
            raise ValueError('Duplicate live query')
        def identity(items):
            return [{'materialGoodsId': c['document']['materialGoodsId']} for c in items]
        live[key] = {
            'sourceId': old['sourceId'], 'companyId': old['companyId'],
            'retrieval': {'lexicalTop20': identity(row['retrieval']['lexical']),
                          'semanticTop20': identity(row['retrieval']['semantic'])},
            'rrfTop20BeforeAttributes': identity(row['rrfBeforeAttributes']),
            'baselineTop20': [{'materialGoodsId': c['id']} for c in row['top5']],
            'shortlistTop5': [{'materialGoodsId': c['id']} for c in row['top5']],
        }
    if live.keys() != events.keys():
        raise ValueError('Live report does not contain the complete reviewed workload')
    metrics = reviewed_metrics(live, labels, catalog)
    # Live adaptive output only captures Top-5; do not misreport it as Recall@20.
    metrics['stages']['baseline_after_attributes'].pop('recall_at_20', None)
    metrics['scope'] = 'Live ES/local-ONNX diagnostic; no mmBERT or final gRPC inference was performed'
    return metrics


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--history', type=Path, default=Path('logs/material-adaptive-history.jsonl'))
    parser.add_argument('--catalog', type=Path)
    parser.add_argument('--labels', type=Path)
    parser.add_argument('--baseline-report', type=Path, help='New live-baseline report to score with reviewed labels')
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    output = args.output or Path('benchmark/reports') / ('baseline-review-' + datetime.now().strftime('%Y%m%d-%H%M%S'))
    output.mkdir(parents=True, exist_ok=False)
    snapshot = output / args.history.name
    shutil.copyfile(args.history, snapshot)
    opener = gzip.open if snapshot.suffix == '.gz' else open
    unique, results, count, bad = {}, {}, 0, []
    event_counts = Counter()
    with opener(snapshot, 'rt', encoding='utf-8-sig') as stream:
        for number, line in enumerate(stream, 1):
            try:
                event = json.loads(line)
            except json.JSONDecodeError:
                bad.append(number)
                continue
            event_counts[event.get('eventType')] += 1
            if event.get('eventType') == 'GRPC_RESULT':
                results[(event.get('requestId'), event.get('queryId'))] = event
            if event.get('eventType') != 'ADAPTIVE_QUERY' or not event.get('query'):
                continue
            key = key_for(event)
            count += 1
            # Latest occurrence is a diagnostic example, never a vote on correctness.
            unique[key] = event
    for e in unique.values():
        result = results.get((e.get('requestId'), e.get('queryId')))
        if result:
            e['_grpc_result'] = result
    catalog = []
    if args.catalog:
        shutil.copyfile(args.catalog, output / 'catalog-snapshot.json')
        catalog = json.loads(args.catalog.read_text(encoding='utf-8-sig'))
        save_csv(output / 'catalog.csv', [
            {'source_id': c.get('sourceId'), 'company_id': c.get('companyId'),
             'material_id': c.get('materialGoodsId'), 'code': c.get('materialGoodsCode'),
             'name': c.get('materialGoodsName'), 'units': ' | '.join(sorted({u.get('unitName') or '' for u in c.get('units', [])}))}
            for c in catalog])
    review, queries = [], []
    for key, event in unique.items():
        top = event.get('shortlistTop5', [])
        row = {'query_key': key, 'source_id': event.get('sourceId'), 'company_id': event.get('companyId'),
               'query': event['query']['originalText'], 'previous_decision': event.get('decision'),
               'gate_reason': event.get('gate', {}).get('reason'), 'model_failure': event.get('model', {}).get('failure')}
        for i in range(5):
            candidate = top[i] if i < len(top) else {}
            for field, source in [('id', 'materialGoodsId'), ('code', 'materialGoodsCode'), ('name', 'materialGoodsName')]:
                row['candidate_' + str(i + 1) + '_' + field] = candidate.get(source, '')
        row.update(gold_status='', gold_material_id='', reviewer='', review_note='')
        review.append(row)
        queries.append({'queryId': key, 'rawDescription': event['query']['originalText'],
                        'sourceId': event.get('sourceId'), 'companyId': event.get('companyId'),
                        'expectedMaterialGoodsIds': []})
    save_csv(output / 'review.csv', review)
    (output / 'queries.json').write_text(json.dumps(queries, ensure_ascii=False, indent=2), encoding='utf-8')
    manifest = {'schema_version': 'baseline-review.v1', 'history_sha256': digest(snapshot),
                'catalog_sha256': digest(args.catalog) if args.catalog else None,
                'history_queries': count, 'unique_queries': len(unique), 'ignored_invalid_lines': bad,
                'events': dict(event_counts), 'labels_generated': False, 'calibration_performed': False,
                'decisions': dict(Counter(e.get('decision') for e in unique.values()))}
    if args.labels:
        manifest['reviewed_metrics'] = reviewed_metrics(unique, args.labels, catalog)
        if args.baseline_report:
            live = json.loads(args.baseline_report.read_text(encoding='utf-8-sig'))
            manifest['live_report_sha256'] = digest(args.baseline_report)
            manifest['live_baseline_metrics'] = score_live_baseline(live, unique, args.labels, catalog)
    (output / 'summary.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding='utf-8')
    (output / 'README.txt').write_text(
        'Điền review.csv: gold_status = SELECT / NONE / UNDETERMINED.\n'
        'SELECT: chép material_id đúng từ catalog.csv vào gold_material_id. Có thể chọn ngoài Top-5.\n'
        'NONE: xác nhận toàn bộ danh mục của công ty không có mã phù hợp.\n'
        'Chưa xác định: để UNDETERMINED. Điền reviewer và review_note khi cần.\n'
        'Các cột nhãn hiện để trống. Dự đoán baseline/mmBERT không phải nhãn đúng.\n', encoding='utf-8')
    print(json.dumps({'output': str(output), 'unique_queries': len(unique), 'labels_generated': False}))


if __name__ == '__main__':
    main()
