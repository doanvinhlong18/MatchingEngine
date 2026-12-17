import unittest

from evaluate_confidence_gate import label_query, score_row, request_details


class GateScoringTest(unittest.TestCase):
    def setUp(self):
        self.canonical = {f'original{i}': f'id{i}' for i in range(8)}
        self.source = dict(target=2, candidates=[dict(id=f'original{i}') for i in range(5)])

    def test_retrieval_miss_and_none_do_not_erase_select_gold(self):
        result = score_row(self.source, ['id0', 'id1', 'id3', 'id4', 'id5'], None, self.canonical)
        self.assertEqual(result['gold_id'], 'id2')
        self.assertFalse(result['gold_in_top5'])
        self.assertFalse(result['correct'])
        self.assertTrue(result['returned_none'])

    def test_candidate_order_does_not_change_gold(self):
        result = score_row(self.source, ['id4', 'id3', 'id2', 'id1', 'id0'], 'id2', self.canonical)
        self.assertTrue(result['correct'])

    def test_old_none_does_not_label_new_candidates(self):
        self.source['target'] = 5
        self.assertFalse(label_query(self.source, ['id0', 'id1', 'id2', 'id3', 'id6'], self.canonical)['scorable'])
        self.assertTrue(score_row(self.source, ['id4', 'id3', 'id2', 'id1', 'id0'], None, self.canonical)['correct'])

    def test_gate_bypass_is_not_missing_inference(self):
        row = dict(config='mmbert', status='OK', query_count=1, returned_queries=1, events=[
            dict(stage='gate_decision', easy=True, candidate_ids=['a', 'b', 'c', 'd', 'e']),
            dict(stage='adaptive_decisions', rows=[dict(model_called=False, model_completed=False, fallback=False)])])
        self.assertTrue(request_details(row)['valid'])
        row['events'][0]['easy'] = False
        with self.assertRaises(ValueError):
            request_details(row)

    def test_model_none_is_completed_but_timeout_invalidates_run(self):
        row = dict(config='mmbert', status='OK', query_count=1, returned_queries=1, events=[
            dict(stage='gate_decision', easy=False, candidate_ids=['a', 'b', 'c', 'd', 'e']),
            dict(stage='joint_requested', groups=1), dict(stage='inference_completed', groups=1),
            dict(stage='joint_http_attempt'),
            dict(stage='adaptive_decisions', rows=[dict(model_called=True, model_completed=True, fallback=False)])])
        self.assertTrue(request_details(row)['valid'])
        row['events'].append(dict(stage='inference_failure', reason='timeout'))
        self.assertFalse(request_details(row)['valid'])


if __name__ == '__main__':
    unittest.main()
