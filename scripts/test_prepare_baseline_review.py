import csv
import importlib.util
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location('review', Path(__file__).with_name('prepare_baseline_review.py'))
review = importlib.util.module_from_spec(spec)
spec.loader.exec_module(review)


class ReviewTest(unittest.TestCase):
    def test_live_metrics_use_new_branches_and_the_same_reviewed_id(self):
        event = {'query': {'originalText': 'Bút bi'}, 'sourceId': 's', 'companyId': 'a'}
        report = {'rows': [{'query': 'Bút bi',
                            'retrieval': {'lexical': [{'document': {'materialGoodsId': 'correct'}}], 'semantic': []},
                            'rrfBeforeAttributes': [{'document': {'materialGoodsId': 'correct'}}],
                            'top5': [{'id': 'correct'}]}]}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'labels.csv'
            review.save_csv(path, [{'query_key': 'q', 'gold_status': 'SELECT', 'gold_material_id': 'correct'}])
            metrics = review.score_live_baseline(report, {'q': event}, path, [])
            self.assertEqual(metrics['stages']['BM25']['recall_at_1'], 1)
            self.assertEqual(metrics['stages']['E5']['recall_at_1'], 0)
            self.assertNotIn('recall_at_20', metrics['stages']['baseline_after_attributes'])
            self.assertEqual(metrics['historical_decisions']['mmbert_completed']['scored'], 0)

    def test_timeout_is_not_scored_as_a_model_none_decision(self):
        event = {'shortlistTop5': [{'materialGoodsId': 'wrong'}],
                 'model': {'completed': False, 'failure': 'timeout'},
                 '_grpc_result': {'status': 'UNMATCHED', 'matched': None}}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'labels.csv'
            review.save_csv(path, [{'query_key': 'q', 'gold_status': 'NONE', 'gold_material_id': ''}])
            metrics = review.reviewed_metrics({'q': event}, path, [])['historical_decisions']
            self.assertEqual(metrics['baseline']['accuracy'], 0)
            self.assertEqual(metrics['mmbert_completed']['scored'], 0)
            self.assertIsNone(metrics['mmbert_completed']['accuracy'])
            self.assertEqual(metrics['grpc_returned']['accuracy'], 1)

    def test_key_deduplicates_whitespace_but_not_tenants(self):
        a = {'query': {'originalText': ' Bút   bi '}, 'sourceId': 's', 'companyId': 'a'}
        b = {'query': {'originalText': 'bút bi'}, 'sourceId': 's', 'companyId': 'a'}
        self.assertEqual(review.key_for(a), review.key_for(b))
        b['companyId'] = 'b'
        self.assertNotEqual(review.key_for(a), review.key_for(b))

    def test_labels_are_validated_against_tenant_not_shortlist(self):
        event = {'sourceId': 's', 'companyId': 'a', 'baselineTop20': [{'materialGoodsId': 'correct'}]}
        catalog = [{'sourceId': 's', 'companyId': 'a', 'materialGoodsId': 'correct'}]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'labels.csv'
            review.save_csv(path, [{'query_key': 'q', 'gold_status': 'SELECT', 'gold_material_id': 'correct'}])
            metrics = review.reviewed_metrics({'q': event}, path, catalog)
            self.assertEqual(metrics['reviewed'], 1)
            self.assertEqual(metrics['stages']['BM25']['recall_at_5'], 0)
            self.assertEqual(metrics['stages']['baseline_after_attributes']['recall_at_1'], 1)
            catalog[0]['companyId'] = 'different'
            with self.assertRaises(ValueError):
                review.reviewed_metrics({'q': event}, path, catalog)

    def test_unknown_is_not_none_and_none_cannot_have_target(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'labels.csv'
            review.save_csv(path, [{'query_key': 'q', 'gold_status': 'UNDETERMINED', 'gold_material_id': ''}])
            self.assertEqual(review.reviewed_metrics({'q': {}}, path, [])['reviewed'], 0)
            review.save_csv(path, [{'query_key': 'q', 'gold_status': 'NONE', 'gold_material_id': 'incorrect'}])
            with self.assertRaises(ValueError):
                review.reviewed_metrics({'q': {}}, path, [])


if __name__ == '__main__':
    unittest.main()
