import importlib.util
import json
import tempfile
import unittest
import uuid
from pathlib import Path

spec = importlib.util.spec_from_file_location('seed_builder', Path(__file__).with_name('build_synthetic_company_seed.py'))
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


def source_fixture(directory):
    dataset = Path(directory) / 'historical'
    dataset.mkdir()
    catalog, queries = [], []
    for index in range(10):
        target = str(uuid.uuid5(builder.NAMESPACE, str(index)))
        name = f'Bút bi TL-{100 + index} màu đỏ 0.5mm'
        catalog.append({'material_id': target, 'name': name, 'code': 'SOURCE-' + str(index),
                        'unit': 'Cái', 'active': True})
        queries.append({'queryId': 'query-' + str(index), 'rawDescription': name, 'lineCount': 2,
                        'exactTargetName': True, 'expectedMaterialGoodsIds': [target]})
    summary = {'source_id': 'eb99-gr1', 'company_id': '47806828-dd34-4a14-877c-f0e80b680294'}
    for name, data in [('catalog.json', catalog), ('queries.json', queries), ('summary.json', summary)]:
        (dataset / name).write_text(json.dumps(data, ensure_ascii=False), encoding='utf-8')
    manifest = {'source_snapshot_sha256': 'fixture',
                'files': {p.name: builder.sha(p) for p in dataset.iterdir()}}
    (dataset / 'manifest.json').write_text(json.dumps(manifest), encoding='utf-8')
    return dataset


class SyntheticSeedTest(unittest.TestCase):
    def test_positive_variants_keep_all_numeric_model_and_strength_tokens(self):
        examples = ["Triplixam 5mg/1.25mg/5mg TAB 30'S", 'Bút bi TL-025 đỏ',
                    'Bạc đạn 6201-2RS FBJ', 'Dầu xả Nguyên Xuân 160g', 'Ống PPR 20 X 3.4 X 4m BM']
        for name in examples:
            for method, changed in builder.name_variants(name):
                self.assertNotEqual(builder.normal(name), builder.normal(changed))
                self.assertEqual(builder.protected(name), builder.protected(changed), (method, name))

    def test_model_extraction_excludes_dosage_packaging_transport_and_business_code(self):
        self.assertEqual(builder.model_codes('Máy rửa xe - Model: Z40'), ['Z40'])
        self.assertEqual(builder.model_codes('Bút bi TL-025 đỏ'), ['TL-025'])
        for text in ['Triplixam 5mg/1.25mg/5mg TAB 30S', 'Bút sáp màu 36c/hộp giấy',
                     'Xe 43C vận chuyển xăng từ kho K83 Sơn Trà', 'Bút chì 0.7mm', 'Bìa F4']:
            self.assertEqual(builder.model_codes(text), [], text)

    def test_seventy_percent_changed_and_balanced_labelled_id_mapping(self):
        with tempfile.TemporaryDirectory() as directory:
            dataset = source_fixture(directory)
            catalog, units, queries, summary = builder.make_seed(dataset)
            self.assertEqual(sum(c['modified'] for c in catalog), 7)
            self.assertEqual(sum(q['status'] == 'SELECT' for q in queries), 10)
            self.assertEqual(sum(q['status'] == 'NONE' for q in queries), 10)
            ids = {c['id'] for c in catalog}
            for q in queries:
                if q['status'] == 'SELECT':
                    self.assertIn(q['expected_material_id'], ids)
                else:
                    self.assertIsNone(q['expected_material_id'])
                    old, new = q['negative_from_model'], q['negative_to_model']
                    self.assertEqual(len(old), len(new))
                    self.assertEqual(sum(a != b for a, b in zip(old, new)), 1)
                    for c in catalog:
                        self.assertNotIn(builder.fold(new), builder.fold(c['name']))
            self.assertEqual(len({q['id'] for q in queries}), 20)
            self.assertFalse(summary['inference_performed'])
            self.assertIsNone(summary['measured_accuracy'])
            self.assertTrue(units)

    def test_seed_is_reproducible_and_never_edits_source(self):
        with tempfile.TemporaryDirectory() as directory:
            dataset = source_fixture(directory)
            before = {p.name: p.read_bytes() for p in dataset.iterdir()}
            self.assertEqual(builder.make_seed(dataset), builder.make_seed(dataset))
            self.assertEqual(before, {p.name: p.read_bytes() for p in dataset.iterdir()})
            (dataset / 'queries.json').write_text('[]', encoding='utf-8')
            with self.assertRaises(ValueError):
                builder.make_seed(dataset)

    def test_same_name_different_ids_do_not_get_single_target_labels(self):
        with tempfile.TemporaryDirectory() as directory:
            dataset = source_fixture(directory)
            catalog = json.loads((dataset / 'catalog.json').read_text(encoding='utf-8'))
            queries = json.loads((dataset / 'queries.json').read_text(encoding='utf-8'))
            catalog[1]['name'] = catalog[0]['name']
            queries[1]['rawDescription'] = catalog[0]['name']
            for name, value in [('catalog.json', catalog), ('queries.json', queries)]:
                (dataset / name).write_text(json.dumps(value), encoding='utf-8')
            manifest = json.loads((dataset / 'manifest.json').read_text(encoding='utf-8'))
            for name in ('catalog.json', 'queries.json'):
                manifest['files'][name] = builder.sha(dataset / name)
            (dataset / 'manifest.json').write_text(json.dumps(manifest), encoding='utf-8')
            _, _, _, summary = builder.make_seed(dataset)
            self.assertEqual(summary['ambiguous_exact_name_queries_excluded'], 2)
            self.assertEqual(summary['positive_queries'], 8)

    def test_sql_quotes_unicode_atomic_insert_and_source_company_guard(self):
        self.assertEqual(builder.literal("Bút O'Neil"), "N'Bút O''Neil'")
        self.assertEqual(builder.sql_id('47806828-dd34-4a14-877c-f0e80b680294'), '28688047-34dd-144a-877c-f0e80b680294')
        with tempfile.TemporaryDirectory() as directory:
            data = builder.make_seed(source_fixture(directory))
            sql = builder.sql_seed(*data)
            self.assertIn('BEGIN TRANSACTION', sql)
            self.assertIn('IF @@TRANCOUNT > 0 ROLLBACK', sql)
            self.assertIn('INSERT INTO dbo.MaterialGoods', sql)
            self.assertIn('INSERT INTO thesis_benchmark.MatchingQuery', sql)
            self.assertIn('Source company is blocked', sql)
            self.assertIn('@TargetCompanyIdApplication uniqueidentifier = NULL', sql)
            self.assertNotIn('UPDATE dbo.MaterialGoods', sql)
            self.assertNotIn('DELETE FROM', sql)
            self.assertNotIn('INSERT INTO dbo.SAInvoice', sql)

    def test_materialize_sets_only_test_company_and_preserves_select_none(self):
        with tempfile.TemporaryDirectory() as directory:
            dataset = source_fixture(directory)
            output = Path(directory) / 'seed'
            builder.save(dataset, output, 20261217, .7)
            target = 'abcdefab-1234-4567-9876-123456789012'
            query_path = Path(directory) / 'requests.json'
            builder.materialize(output, target, query_path)
            queries = json.loads(query_path.read_text(encoding='utf-8'))
            self.assertTrue(all(q['companyId'] == target and q['synthetic'] for q in queries))
            self.assertEqual(sum(bool(q['expectedMaterialGoodsIds']) for q in queries), 10)
            with self.assertRaises(ValueError):
                builder.materialize(output, '47806828-dd34-4a14-877c-f0e80b680294', Path(directory) / 'invalid.json')
            with self.assertRaises(FileExistsError):
                builder.materialize(output, target, query_path)


if __name__ == '__main__':
    unittest.main()
