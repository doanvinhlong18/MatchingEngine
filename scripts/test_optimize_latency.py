import unittest
from optimize_latency import profiles, rank_screen, rank_finalists, compare_identity


def result(speed, p95=1000, ram=100, valid=True):
    return dict(valid=valid,cells=[dict(concurrency=4,full_path_queries_per_second=speed,
        full_path_latency=dict(p95_ms=p95),resources=dict(python=dict(max_rss_mib=ram)))])


class SelectionTests(unittest.TestCase):
    def test_matrix_has_exactly_14_unique_configurations(self):
        matrix=profiles()
        self.assertEqual(len(matrix),14)
        self.assertEqual(len({p['name'] for p in matrix}),14)
        self.assertEqual({(p['python']['inference_batch'],p['python']['threads']) for p in matrix[2:]},
                         {(b,t) for b in (1,2,4,5) for t in (2,4,6)})
        self.assertTrue(all(p['java_joint']['budget_ms']==10000 for p in matrix))

    def test_fallback_configuration_cannot_win_on_fast_responses(self):
        self.assertEqual(rank_screen(dict(failed=result(100,valid=False),a=result(5),b=result(6))),['b','a'])

    def test_finalists_use_median_then_p95_then_ram_and_require_three_runs(self):
        a=[result(5),result(5),result(100)]
        b=[result(6),result(6),result(1)]
        self.assertEqual(rank_finalists(dict(a=a,b=b))[0]['name'],'b')
        self.assertEqual(rank_finalists(dict(a=[result(6,100,200)]*3,b=[result(6,100,100)]*3))[0]['name'],'b')
        self.assertEqual(rank_finalists(dict(a=a[:2])),[])

    def test_identity_checks_shortlist_order_and_none_without_labels(self):
        old=dict(q=dict(shortlist=['a','b'],decision='NONE'))
        self.assertEqual(compare_identity(old,old),[])
        self.assertEqual(compare_identity(old,dict(q=dict(shortlist=['b','a'],decision='NONE'))),['q'])
        self.assertEqual(compare_identity(old,dict(q=dict(shortlist=['a','b'],decision='a'))),['q'])


if __name__=='__main__': unittest.main()
