"""Build invoice-query / stored-voucher-target pairs from explicit database line links.

No inference, training, new labels, NONE inference or threshold calibration.
"""
import argparse
import csv
import hashlib
import json
import re
import unicodedata
import uuid
from collections import Counter, defaultdict
from pathlib import Path


def normalize(text):
    return ' '.join(unicodedata.normalize('NFC', text or '').casefold().split())


def application_id(database_id):
    return str(uuid.UUID(bytes=uuid.UUID(database_id).bytes_le)) if database_id else None


def convert_ids(row):
    result = dict(row)
    for key, value in row.items():
        if key.endswith('_id_db'):
            result[key[:-3]] = application_id(value)
    return result


def query_key(source, company, text):
    payload = '|'.join([source, company, normalize(text)])
    return hashlib.sha256(payload.encode('utf-8')).hexdigest()[:24]


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding='utf-8')


def write_csv(path, rows, fields):
    with path.open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=fields, extrasaction='ignore')
        writer.writeheader()
        for row in rows:
            writer.writerow({k: '; '.join(v) if isinstance(v, list) else v for k, v in row.items()})


def build_dataset(snapshot):
    if snapshot['schema_version'] != 'historical-invoice-snapshot.v1':
        raise ValueError('Unsupported source snapshot schema')
    source, company = snapshot['source_id'], str(uuid.UUID(snapshot['company_id']))
    if application_id(snapshot['company_id_db']) != company:
        raise ValueError('Application/SQL company UUID mismatch')
    catalog = [convert_ids(c) for c in snapshot['catalog']]
    if any(c['company_id'] != company for c in catalog):
        raise ValueError('Catalog crosses the company boundary')
    if len({c['material_id'] for c in catalog}) != len(catalog):
        raise ValueError('Duplicate catalog material ID')
    active = {c['material_id']: c for c in catalog if c['active'] is True}
    names = defaultdict(set)
    for target, item in active.items():
        if normalize(item['name']):
            names[normalize(item['name'])].add(target)
    rows = [convert_ids(r) for r in snapshot['rows']]
    line_ids = [r['voucher_line_id'] for r in rows]
    if len(set(line_ids)) != len(line_ids):
        raise ValueError('Duplicate voucher detail: extraction join is not one-to-one')
    if any(r['company_id'] != company for r in rows):
        raise ValueError('Voucher crosses the company boundary')
    invoice_links = Counter(r['resolved_invoice_line_id'] for r in rows if r.get('resolved_invoice_line_id'))
    historical_targets = defaultdict(set)
    for row in rows:
        row['query_id'] = query_key(source, company, row.get('invoice_description'))
        if row.get('invoice_id') and row.get('target_material_id'):
            historical_targets[row['query_id']].add(row['target_material_id'])
    for row in rows:
        flags = []
        linked = bool(row.get('invoice_id') and row.get('resolved_invoice_line_id'))
        row['source_id'] = source
        row['mapping_method'] = 'explicit_SABillDetailID' if linked else 'unresolved'
        row['reference_status'] = 'HISTORICAL_SELECT' if linked and row.get('target_material_id') else 'UNDETERMINED'
        if not linked:
            flags.append('missing_invoice_line_link')
        if not normalize(row.get('invoice_description')):
            flags.append('empty_invoice_description')
        if row.get('invoice_company_id') and row['invoice_company_id'] != company:
            raise ValueError('Invoice crosses the company boundary')
        if row.get('voucher_bill_id') and row.get('invoice_id') and row['voucher_bill_id'] != row['invoice_id']:
            flags.append('invoice_header_link_mismatch')
        if not row.get('target_material_id'):
            flags.append('missing_voucher_target')
        elif row['target_material_id'] not in active:
            flags.append('target_not_in_active_company_catalog')
        if row.get('target_company_id') and row['target_company_id'] != company:
            flags.append('target_company_mismatch')
        if row.get('invoice_material_id') and row['invoice_material_id'] != row.get('target_material_id'):
            flags.append('invoice_voucher_material_mismatch')
        if row.get('recorded') is not True:
            flags.append('voucher_not_posted')
        if invoice_links.get(row.get('resolved_invoice_line_id'), 0) > 1:
            flags.append('invoice_line_reused_in_vouchers')
        if len(historical_targets[row['query_id']]) > 1:
            flags.append('conflicting_historical_targets_for_query')
        if re.search(r'(?<!\w)(test|demo|dummy)(?!\w)', normalize(row.get('invoice_description'))):
            flags.append('uat_test_description')
        other_ids = names.get(normalize(row.get('invoice_description')), set())
        if other_ids and row.get('target_material_id') not in other_ids:
            flags.append('invoice_name_identifies_other_material')
        row['invoice_name_equals_target_name'] = bool(normalize(row.get('invoice_description'))) and (
            normalize(row.get('invoice_description')) == normalize(row.get('target_name')))
        row['invoice_name_equals_voucher_description'] = bool(normalize(row.get('invoice_description'))) and (
            normalize(row.get('invoice_description')) == normalize(row.get('voucher_description')))
        row['review_flags'] = flags
        row['included_in_main_reference'] = not flags
    queries_by_id = {}
    for row in rows:
        if not row['included_in_main_reference']:
            continue
        query = queries_by_id.setdefault(row['query_id'], {
            'queryId': row['query_id'], 'rawDescription': row['invoice_description'],
            'sourceId': source, 'companyId': company,
            'expectedMaterialGoodsIds': [row['target_material_id']],
            'referenceType': 'stored_voucher_mapping_not_human_verified',
            'voucherLineIds': [], 'invoiceIds': [], 'lineCount': 0,
            'exactTargetName': row['invoice_name_equals_target_name'],
        })
        if query['expectedMaterialGoodsIds'] != [row['target_material_id']]:
            raise ValueError('Conflicting target reached the main reference set')
        query['voucherLineIds'].append(row['voucher_line_id'])
        query['invoiceIds'] = sorted(set(query['invoiceIds']) | {row['invoice_id']})
        query['lineCount'] += 1
    queries = sorted(queries_by_id.values(), key=lambda q: q['queryId'])
    linked = [r for r in rows if r['mapping_method'] == 'explicit_SABillDetailID']
    included = [r for r in rows if r['included_in_main_reference']]
    date_values = [r.get('invoice_date') for r in linked if r.get('invoice_date')]
    summary = {
        'schema_version': 'historical-invoice-reference.v1', 'source_id': source, 'company_id': company,
        'query_source': 'SABillDetail.Description', 'target_source': 'SAInvoiceDetail.MaterialGoodsID',
        'mapping_method': snapshot['mapping_method'],
        'label_scope': 'Stored historical choices in UAT; not independently adjudicated ground truth',
        'none_labels': 0, 'labels_generated': False, 'calibration_performed': False,
        'catalog_total': len(catalog), 'catalog_active': len(active),
        'voucher_lines_exported': len(rows), 'vouchers': len({r['voucher_id'] for r in rows}),
        'direct_linked_lines': len(linked), 'linked_invoices': len({r['invoice_id'] for r in linked}),
        'unlinked_lines': len(rows) - len(linked),
        'linked_posted_lines': sum(r['recorded'] is True for r in linked),
        'linked_unposted_lines': sum(r['recorded'] is not True for r in linked),
        'invoice_date_range': [min(date_values), max(date_values)] if date_values else [],
        'linked_name_equals_target': sum(r['invoice_name_equals_target_name'] for r in linked),
        'linked_name_differs_from_target': sum(not r['invoice_name_equals_target_name'] for r in linked),
        'linked_name_equals_voucher_description': sum(r['invoice_name_equals_voucher_description'] for r in linked),
        'main_reference_lines': len(included), 'main_reference_unique_queries': len(queries),
        'main_reference_exact_name_lines': sum(r['invoice_name_equals_target_name'] for r in included),
        'main_reference_different_name_lines': sum(not r['invoice_name_equals_target_name'] for r in included),
        'review_or_unscorable_lines': len(rows) - len(included),
        'review_flags': dict(Counter(flag for r in rows for flag in r['review_flags'])),
        'main_filter': 'Posted, direct-linked, active in-company target, no recorded inconsistency/test/conflicting-query flag',
        'limitations': [
            'Names/targets may have been edited after invoice creation; provenance is stored, not certified correct.',
            'Repeated/exact descriptions are retained, with separate unique-query and line-weighted counts.',
            'No NONE is inferred from missing mappings or from a failed retrieval.',
            'No T/H fitting, model calls or train/dev/test split is performed by this builder.',
        ],
    }
    return rows, catalog, queries, summary


PAIR_FIELDS = [
    'query_id', 'source_id', 'company_id', 'invoice_id', 'invoice_number', 'invoice_date',
    'invoice_line_id', 'invoice_line_order', 'invoice_description', 'invoice_unit', 'invoice_quantity',
    'invoice_material_id', 'voucher_id', 'voucher_number', 'voucher_date', 'voucher_created_at',
    'voucher_modified_at', 'recorded', 'voucher_line_id', 'voucher_line_order', 'voucher_description',
    'target_material_id', 'target_code', 'target_name', 'voucher_unit', 'voucher_quantity',
    'mapping_method', 'reference_status', 'invoice_name_equals_target_name',
    'included_in_main_reference', 'review_flags',
]


def build(snapshot_path, output):
    snapshot = json.loads(snapshot_path.read_text(encoding='utf-8-sig'))
    rows, catalog, queries, summary = build_dataset(snapshot)
    output.mkdir(parents=True, exist_ok=False)
    with (output / 'pairs.jsonl').open('w', encoding='utf-8') as stream:
        for row in rows:
            stream.write(json.dumps(row, ensure_ascii=False) + '\n')
    write_csv(output / 'all-voucher-lines.csv', rows, PAIR_FIELDS)
    write_csv(output / 'historical-linked.csv', [r for r in rows if r['mapping_method'] == 'explicit_SABillDetailID'], PAIR_FIELDS)
    write_csv(output / 'review.csv', [r for r in rows if not r['included_in_main_reference']], PAIR_FIELDS)
    write_csv(output / 'main-reference.csv', [r for r in rows if r['included_in_main_reference']], PAIR_FIELDS)
    write_json(output / 'queries.json', queries)
    write_json(output / 'catalog.json', catalog)
    write_csv(output / 'catalog.csv', catalog, ['material_id', 'code', 'name', 'unit', 'active', 'company_id'])
    summary['source_snapshot_sha256'] = digest(snapshot_path)
    write_json(output / 'summary.json', summary)
    (output / 'README.md').write_text(
        '# Cặp đối chiếu hóa đơn – chứng từ bán hàng\n\n'
        'Query lấy nguyên tên hàng trên SABillDetail; mã tham chiếu lấy từ SAInvoiceDetail liên kết '
        'bằng SABillDetailID. Không dùng tên danh mục để sinh query, không suy ra nhãn NONE.\n\n'
        '`historical-linked.csv` giữ mọi cặp nối trực tiếp; `all-voucher-lines.csv` giữ cả dòng thiếu liên kết. '
        '`review.csv` ghi rõ lý do cần kiểm tra. Không tự sửa các mã đã lưu.\n\n'
        '`main-reference.csv` / `queries.json` chỉ gồm chứng từ đã ghi sổ, liên kết và mã hợp lệ, '
        'không có dấu hiệu bất nhất đã phát hiện. Đây là nhãn lịch sử UAT, chưa phải nhãn chuẩn được thẩm định. '
        'Các cặp trùng tên được gộp khi chạy truy hồi nhưng giữ số dòng để tính riêng hai cách tổng hợp.\n\n'
        'Chỉ số đối chiếu với lựa chọn lịch sử không thay thế accuracy được chấm độc lập. '
        'Chưa chia dev/test, chưa hiệu chỉnh H/T và chưa gọi mmBERT.\n', encoding='utf-8')
    manifest = {'schema_version': 'historical-invoice-manifest.v1', 'source_snapshot_sha256': digest(snapshot_path),
                'builder_sha256': digest(Path(__file__)),
                'files': {p.name: digest(p) for p in sorted(output.iterdir()) if p.is_file()}}
    write_json(output / 'manifest.json', manifest)
    print(json.dumps({'output': str(output), **{k: summary[k] for k in (
        'voucher_lines_exported', 'direct_linked_lines', 'linked_invoices', 'main_reference_lines',
        'main_reference_unique_queries', 'review_or_unscorable_lines')}}, ensure_ascii=False))


def score_baseline(dataset, report_path, output):
    manifest = json.loads((dataset / 'manifest.json').read_text(encoding='utf-8'))
    for name, checksum in manifest['files'].items():
        if digest(dataset / name) != checksum:
            raise ValueError('Dataset checksum mismatch: ' + name)
    queries = json.loads((dataset / 'queries.json').read_text(encoding='utf-8'))
    summary = json.loads((dataset / 'summary.json').read_text(encoding='utf-8'))
    report = json.loads(report_path.read_text(encoding='utf-8-sig'))
    if report.get('mode') != 'LIVE_ES_LOCAL_ONNX_NO_MMBERT_NO_SQL':
        raise ValueError('Expected the live baseline retrieval diagnostic report')
    expected = {q['queryId']: q for q in queries}
    actual = {r['queryId']: r for r in report['rows']}
    if len(actual) != len(report['rows']) or expected.keys() != actual.keys():
        raise ValueError('Missing/duplicate/unexpected query in baseline report')
    if report['catalogActiveCount'] != summary['catalog_active']:
        raise ValueError('Active catalog count differs from the source snapshot')
    scored = []
    for key, query in expected.items():
        row = actual[key]
        if normalize(row['query']) != normalize(query['rawDescription']):
            raise ValueError('Query text mismatch')
        target, = query['expectedMaterialGoodsIds']
        ids = [c['id'] for c in row['top5']]
        if len(ids) != len(set(ids)):
            raise ValueError('Duplicate candidate ID in Top-5')
        result = {'query_id': key, 'query': query['rawDescription'], 'historical_target_id': target,
                  'line_count': query['lineCount'], 'exact_target_name': query['exactTargetName'],
                  'baseline_top1_id': ids[0] if ids else None,
                  'top1_agrees': bool(ids) and ids[0] == target, 'target_in_top5': target in ids,
                  'gate_route_without_inference': row['decisionWithoutInference'], 'gate_reason': row['reason']}
        for i in range(5):
            c = row['top5'][i] if i < len(row['top5']) else {}
            result['candidate_' + str(i + 1) + '_id'] = c.get('id')
            result['candidate_' + str(i + 1) + '_name'] = c.get('name')
        scored.append(result)
    def metrics(items, weighted):
        total = sum(r['line_count'] if weighted else 1 for r in items)
        counts = {field: sum((r['line_count'] if weighted else 1) for r in items if r[field])
                  for field in ('top1_agrees', 'target_in_top5')}
        return {'count': total, **counts, **{k + '_rate': v / total if total else None for k, v in counts.items()}}
    score = {'scope': 'Baseline agreement with stored UAT voucher mappings; not independently adjudicated accuracy',
             'mmbert_run': False, 'calibration_performed': False,
             'unique_query': metrics(scored, False), 'line_weighted': metrics(scored, True),
             'different_name_unique_query': metrics([r for r in scored if not r['exact_target_name']], False),
             'different_name_line_weighted': metrics([r for r in scored if not r['exact_target_name']], True),
             'routing_unique_queries': dict(Counter(r['gate_route_without_inference'] for r in scored)),
             'source_report_sha256': digest(report_path), 'dataset_manifest_sha256': digest(dataset / 'manifest.json')}
    output.mkdir(parents=True, exist_ok=False)
    write_json(output / 'summary.json', score)
    write_csv(output / 'baseline-vs-historical.csv', scored, list(scored[0]) if scored else ['query_id'])
    write_csv(output / 'baseline-differences.csv', [r for r in scored if not r['top1_agrees']], list(scored[0]) if scored else ['query_id'])
    print(json.dumps(score, ensure_ascii=False))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    builder = commands.add_parser('build')
    builder.add_argument('--snapshot', type=Path, required=True)
    builder.add_argument('--output', type=Path, required=True)
    scorer = commands.add_parser('score-baseline')
    scorer.add_argument('--dataset', type=Path, required=True)
    scorer.add_argument('--report', type=Path, required=True)
    scorer.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.command == 'build':
        build(args.snapshot, args.output)
    else:
        score_baseline(args.dataset, args.report, args.output)


if __name__ == '__main__':
    main()
