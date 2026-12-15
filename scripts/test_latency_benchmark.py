import unittest
from run_latency_benchmark import aggregate, classify, distribution, memory_bytes


class StatisticsTests(unittest.TestCase):
    def row(self, phase="warm", status="OK", events=None):
        return dict(phase=phase,status=status,config="mmbert",query_count=5,returned_queries=5,
                    total_ms=100,events=events or [dict(stage="shortlists",eligible=5),
                    dict(stage="joint_requested",groups=5),dict(stage="inference_completed",groups=5)])

    def test_nearest_rank_and_p99_sample_gate(self):
        result=distribution(list(range(1,101)))
        self.assertEqual((result["p50_ms"],result["p95_ms"]),(50,95));self.assertNotIn("p99_ms",result)
        self.assertEqual(distribution(list(range(1,1001)))["p99_ms"],990)

    def test_warmup_excluded_errors_retained_wall_clock_throughput(self):
        rows=[self.row("warmup"),self.row(),self.row(status="DEADLINE_EXCEEDED")]
        result=aggregate(rows,[dict(wall_seconds=10)])
        self.assertEqual(result["requests"],2);self.assertEqual(result["all_latency"]["n"],2)
        self.assertEqual(result["error_requests"],1);self.assertEqual(result["timeout_requests"],1)
        self.assertEqual(result["request_per_second"],.2);self.assertEqual(result["completed_queries_per_second"],.5)

    def test_inference_failure_with_grpc_ok_is_fallback(self):
        row=self.row(events=[dict(stage="shortlists",eligible=5),dict(stage="joint_requested",groups=5),
                             dict(stage="inference_completed",groups=4),dict(stage="inference_failure",reason="circuit_open")])
        result=classify(row);self.assertTrue(result["fallback"]);self.assertFalse(result["full_path"]);self.assertFalse(result["error"])

    def test_baseline_must_not_call_python(self):
        row=self.row();row["config"]="baseline"
        self.assertIn("inference_accounting_error",classify(row)["reasons"])

    def test_none_is_normal_inference_success(self):
        self.assertTrue(classify(self.row())["full_path"])

    def test_memory_units(self):
        self.assertEqual(memory_bytes("1.5GiB"),1.5*1024**3)
        self.assertEqual(memory_bytes("200 MiB"),200*1024**2)


if __name__=="__main__": unittest.main()
