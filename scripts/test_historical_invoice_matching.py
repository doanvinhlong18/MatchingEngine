import copy
import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location('historical', Path(__file__).with_name('prepare_historical_invoice_matching.py'))
historical = importlib.util.module_from_spec(spec)
spec.loader.exec_module(historical)

COMPANY_DB = '28688047-34dd-144a-877c-f0e80b680294'
COMPANY = '47806828-dd34-4a14-877c-f0e80b680294'
TARGET_DB = '12345678-1234-5678-9876-123456789012'
OTHER_DB = '12345678-1234-5678-9876-123456789013'


def fixture():
    return {
        'schema_version': 'historical-invoice-snapshot.v1', 'source_id': 'eb99-gr1',
        'company_id': COMPANY, 'company_id_db': COMPANY_DB, 'mapping_method': 'explicit_fk',
        'catalog': [{'material_id_db': TARGET_DB, 'company_id_db': COMPANY_DB,
                     'name': 'Bạc đạn 6201', 'code': 'BD01', 'active': True, 'unit': 'Cái'}],
        'rows': [{
            'voucher_id_db': '00000001-0000-0000-0000-000000000001',
            'voucher_line_id_db': '00000001-0000-0000-0000-000000000002',
            'company_id_db': COMPANY_DB, 'recorded': True,
            'invoice_id_db': '00000001-0000-0000-0000-000000000003',
            'invoice_line_id_db': '00000001-0000-0000-0000-000000000004',
            'resolved_invoice_line_id_db': '00000001-0000-0000-0000-000000000004',
            'invoice_company_id_db': COMPANY_DB,
            'voucher_bill_id_db': '00000001-0000-0000-0000-000000000003',
            'invoice_description': 'Vòng bi 6201 FBJ', 'voucher_description': 'Bạc đạn 6201',
            'invoice_material_id_db': TARGET_DB, 'target_material_id_db': TARGET_DB,
            'target_company_id_db': COMPANY_DB, 'target_name': 'Bạc đạn 6201',
        }],
    }


class HistoricalInvoiceTest(unittest.TestCase):
    def test_uuid_and_query_are_from_invoice_not_catalog_or_voucher(self):
        self.assertEqual(historical.application_id(COMPANY_DB), COMPANY)
        self.assertEqual(historical.application_id(COMPANY), COMPANY_DB)
        rows, _, queries, summary = historical.build_dataset(fixture())
        self.assertEqual(queries[0]['rawDescription'], 'Vòng bi 6201 FBJ')
        self.assertEqual(queries[0]['expectedMaterialGoodsIds'], [historical.application_id(TARGET_DB)])
        self.assertFalse(rows[0]['invoice_name_equals_target_name'])
        self.assertEqual(summary['main_reference_different_name_lines'], 1)

    def test_missing_link_or_target_never_becomes_none(self):
        for field in ('invoice_id_db', 'target_material_id_db'):
            data = fixture()
            data['rows'][0][field] = None
            rows, _, queries, summary = historical.build_dataset(data)
            self.assertEqual(rows[0]['reference_status'], 'UNDETERMINED')
            self.assertEqual(queries, [])
            self.assertEqual(summary['none_labels'], 0)

    def test_unposted_and_mismatched_ids_are_preserved_for_review(self):
        data = fixture()
        data['rows'][0].update(recorded=False, invoice_material_id_db=OTHER_DB)
        rows, _, queries, _ = historical.build_dataset(data)
        self.assertEqual(rows[0]['target_material_id'], historical.application_id(TARGET_DB))
        self.assertIn('voucher_not_posted', rows[0]['review_flags'])
        self.assertIn('invoice_voucher_material_mismatch', rows[0]['review_flags'])
        self.assertEqual(queries, [])

    def test_same_query_conflicting_targets_is_not_resolved_by_majority(self):
        data = fixture()
        other = copy.deepcopy(data['rows'][0])
        other.update(voucher_line_id_db=OTHER_DB, invoice_line_id_db=OTHER_DB,
                     resolved_invoice_line_id_db=OTHER_DB, target_material_id_db=OTHER_DB,
                     invoice_material_id_db=OTHER_DB, target_name='Khác')
        data['catalog'].append({**data['catalog'][0], 'material_id_db': OTHER_DB, 'name': 'Khác'})
        data['rows'].append(other)
        rows, _, queries, _ = historical.build_dataset(data)
        self.assertEqual(queries, [])
        self.assertTrue(all('conflicting_historical_targets_for_query' in r['review_flags'] for r in rows))

    def test_query_repeats_deduplicate_inference_but_preserve_line_weight(self):
        data = fixture()
        other = copy.deepcopy(data['rows'][0])
        other.update(voucher_line_id_db=OTHER_DB, invoice_line_id_db=OTHER_DB, resolved_invoice_line_id_db=OTHER_DB)
        data['rows'].append(other)
        rows, _, queries, summary = historical.build_dataset(data)
        self.assertEqual(len(rows), 2)
        self.assertEqual(len(queries), 1)
        self.assertEqual(queries[0]['lineCount'], 2)
        self.assertEqual(summary['main_reference_lines'], 2)

    def test_duplicate_join_and_cross_company_catalog_stop_build(self):
        data = fixture()
        data['rows'].append(copy.deepcopy(data['rows'][0]))
        with self.assertRaises(ValueError):
            historical.build_dataset(data)
        data = fixture()
        data['catalog'][0]['company_id_db'] = OTHER_DB
        with self.assertRaises(ValueError):
            historical.build_dataset(data)

    def test_shared_invoice_line_and_test_strings_are_not_main_reference(self):
        data = fixture()
        other = copy.deepcopy(data['rows'][0])
        other.update(voucher_line_id_db=OTHER_DB, invoice_description='test fill VTHH sửa')
        data['rows'].append(other)
        rows, _, queries, _ = historical.build_dataset(data)
        self.assertEqual(queries, [])
        self.assertIn('invoice_line_reused_in_vouchers', rows[0]['review_flags'])
        self.assertIn('uat_test_description', rows[1]['review_flags'])

    def test_score_uses_id_not_top5_label_and_detects_tampering_or_mapping_error(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            snapshot = root / 'raw.json'
            snapshot.write_text(json.dumps(fixture()), encoding='utf-8')
            dataset = root / 'dataset'
            historical.build(snapshot, dataset)
            query = json.loads((dataset / 'queries.json').read_text(encoding='utf-8'))[0]
            report = {'mode': 'LIVE_ES_LOCAL_ONNX_NO_MMBERT_NO_SQL', 'catalogActiveCount': 1,
                      'rows': [{'queryId': query['queryId'], 'query': query['rawDescription'],
                                'top5': [{'id': historical.application_id(OTHER_DB), 'name': 'Khác'}],
                                'decisionWithoutInference': 'MODEL_REVIEW', 'reason': 'not_run'}]}
            report_path = root / 'report.json'
            report_path.write_text(json.dumps(report), encoding='utf-8')
            historical.score_baseline(dataset, report_path, root / 'score')
            metrics = json.loads((root / 'score' / 'summary.json').read_text())
            self.assertEqual(metrics['line_weighted']['top1_agrees'], 0)
            self.assertEqual(metrics['line_weighted']['target_in_top5'], 0)
            report['rows'][0]['queryId'] = 'unexpected'
            report_path.write_text(json.dumps(report), encoding='utf-8')
            with self.assertRaises(ValueError):
                historical.score_baseline(dataset, report_path, root / 'bad-score')
            (dataset / 'queries.json').write_text('[]', encoding='utf-8')
            with self.assertRaises(ValueError):
                historical.score_baseline(dataset, report_path, root / 'tampered')
            with self.assertRaises(FileExistsError):
                historical.build(snapshot, dataset)


if __name__ == '__main__':
    unittest.main()
