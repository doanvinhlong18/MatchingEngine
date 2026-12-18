import csv
import importlib.util
import json
import tempfile
import unittest
import uuid
from pathlib import Path

from test_synthetic_company_seed import source_fixture, builder

spec = importlib.util.spec_from_file_location('updater', Path(__file__).with_name('prepare_synthetic_catalog_update.py'))
updater = importlib.util.module_from_spec(spec)
spec.loader.exec_module(updater)
COMPANY = 'abcdefab-1234-4567-9876-123456789012'


def update_fixture(root):
    historical = source_fixture(root)
    seed = Path(root) / 'seed'
    builder.save(historical, seed, 20261217, .7)
    update = Path(root) / 'update'
    updater.prepare(seed, update)
    return seed, update


def make_map(update, path):
    summary = json.loads((update / 'summary.json').read_text(encoding='utf-8'))
    catalog = json.loads((update / 'catalog.json').read_text(encoding='utf-8'))
    rows, mapping = [], {}
    for entry in catalog:
        target = str(uuid.uuid5(builder.NAMESPACE, 'existing:' + entry['id']))
        mapping[entry['id']] = target
        rows.append({'run_id': summary['update_run_id'], 'company_id_application': COMPANY,
                     'seed_material_id_db': builder.sql_id(entry['id']),
                     'target_material_id_db': builder.sql_id(target)})
    write_map(path, rows)
    return rows, mapping


def write_map(path, rows):
    with path.open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


class CatalogUpdateTest(unittest.TestCase):
    def test_explicit_source_update_is_pinned_to_exact_requested_company(self):
        with tempfile.TemporaryDirectory() as root:
            seed, _ = update_fixture(root)
            source_company = '47806828-dd34-4a14-877c-f0e80b680294'
            update = Path(root) / 'explicit-update'
            updater.prepare(seed, update, 'explicit', source_company)
            sql = (update / 'update-test-company.sql').read_text(encoding='utf-8-sig')
            self.assertIn("DECLARE @TargetCompanyIdApplication uniqueidentifier = N'" + source_company + "'", sql)
            self.assertIn("IF @TargetCompanyIdApplication<>N'" + source_company + "'", sql)
            id_map = Path(root) / 'explicit-map.csv'
            rows, _ = make_map(update, id_map)
            for row in rows:
                row['company_id_application'] = source_company
            write_map(id_map, rows)
            builder.materialize(update, source_company, Path(root) / 'explicit-queries.json', id_map)
            with self.assertRaises(ValueError):
                builder.materialize(update, COMPANY, Path(root) / 'wrong-company.json', id_map)

    def test_update_preserves_ids_scopes_tenant_and_deactivates_unmapped_extras(self):
        with tempfile.TemporaryDirectory() as root:
            seed, update = update_fixture(root)
            sql = (update / 'update-test-company.sql').read_text(encoding='utf-8-sig')
            self.assertNotIn('INSERT INTO dbo.MaterialGoods', sql)
            self.assertNotIn('INSERT INTO dbo.Unit', sql)
            self.assertNotIn('DELETE FROM', sql)
            self.assertIn('UPDATE m SET MaterialGoodsCode=g.NextCode, MaterialGoodsName=g.NextName, IsActive=1', sql)
            self.assertIn('WHERE m.CompanyID=@TargetCompanyId', sql)
            self.assertIn('NextCode nvarchar(50) COLLATE DATABASE_DEFAULT', sql)
            self.assertIn('ExpectedStatus varchar(6) COLLATE DATABASE_DEFAULT', sql)
            self.assertIn('UPDATE m SET IsActive=0', sql)
            self.assertIn('AND NOT EXISTS (SELECT 1 FROM #Map x WHERE x.MaterialGoodsID=m.ID)', sql)
            self.assertIn('MissingSeedID', sql)
            self.assertIn('Ambiguous name/code mapping', sql)
            self.assertLess(sql.index('MissingSeedID'), sql.index('UPDATE m SET MaterialGoodsCode'))
            self.assertLess(sql.index('INSERT INTO thesis_benchmark.MatchingCatalogUpdateBackup'),
                            sql.index('UPDATE m SET MaterialGoodsCode'))
            self.assertIn('x.MaterialGoodsID,q.GroupID', sql)
            self.assertNotIn('SET ID=', sql)
            self.assertEqual((seed / 'catalog.json').read_bytes(), (update / 'catalog.json').read_bytes())
            self.assertEqual((seed / 'queries.json').read_bytes(), (update / 'queries.json').read_bytes())
            with self.assertRaises(FileExistsError):
                updater.prepare(seed, update)

    def test_rollback_verifies_post_update_state_and_restores_only_same_company(self):
        with tempfile.TemporaryDirectory() as root:
            _, update = update_fixture(root)
            sql = (update / 'rollback-test-company.sql').read_text(encoding='utf-8-sig')
            self.assertIn('Goods changed after this run', sql)
            self.assertIn('m.CompanyID=@TargetCompanyId', sql)
            self.assertIn('MaterialGoodsCode=b.PreviousCode', sql)
            self.assertIn('IsActive=b.PreviousActive', sql)
            self.assertIn("State='RESTORED'", sql)
            self.assertIn('IF @@TRANCOUNT>0 ROLLBACK', sql)
            self.assertNotIn('DELETE FROM', sql)

    def test_materialize_requires_complete_real_id_map_and_keeps_none(self):
        with tempfile.TemporaryDirectory() as root:
            _, update = update_fixture(root)
            output = Path(root) / 'requests.json'
            with self.assertRaises(ValueError):
                builder.materialize(update, COMPANY, output)
            id_map = Path(root) / 'map.csv'
            _, mapping = make_map(update, id_map)
            builder.materialize(update, COMPANY, output, id_map)
            result = json.loads(output.read_text(encoding='utf-8'))
            source = {q['id']: q for q in json.loads((update / 'queries.json').read_text(encoding='utf-8'))}
            for row in result:
                old = source[row['queryId']]
                expected = [mapping[old['expected_material_id']]] if old['status'] == 'SELECT' else []
                self.assertEqual(row['expectedMaterialGoodsIds'], expected)
                self.assertEqual(row['expectedStatus'], old['status'])

    def test_wrong_company_run_duplicate_or_missing_ids_stop_materialize(self):
        with tempfile.TemporaryDirectory() as root:
            _, update = update_fixture(root)
            id_map = Path(root) / 'map.csv'
            rows, _ = make_map(update, id_map)
            variants = []
            wrong_company = [dict(r) for r in rows]
            wrong_company[0]['company_id_application'] = '00000000-0000-0000-0000-000000000001'
            variants.append(wrong_company)
            wrong_run = [dict(r) for r in rows]
            wrong_run[0]['run_id'] = 'another-run'
            variants.append(wrong_run)
            duplicate = [dict(r) for r in rows]
            duplicate[0]['target_material_id_db'] = duplicate[1]['target_material_id_db']
            variants.extend([duplicate, rows[:-1]])
            for index, variant in enumerate(variants):
                write_map(id_map, variant)
                with self.assertRaises(ValueError):
                    builder.materialize(update, COMPANY, Path(root) / ('bad-' + str(index) + '.json'), id_map)


if __name__ == '__main__':
    unittest.main()
