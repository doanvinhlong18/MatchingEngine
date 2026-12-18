import importlib.util
import unittest
from pathlib import Path

spec=importlib.util.spec_from_file_location('evaluator',Path(__file__).with_name('evaluate_history_synthetic_baseline.py'))
e=importlib.util.module_from_spec(spec);spec.loader.exec_module(e)


class HistorySyntheticEvaluationTest(unittest.TestCase):
    def test_entropy_stable_uniform_and_concentrated(self):
        self.assertAlmostEqual(e.entropy([.5]*5,.05),1)
        self.assertLess(e.entropy([1,0,0,0,0],.005),1e-20)

    def test_identity_guards_and_model_only_match_serving_gate(self):
        f={'baselineScores':[.9,.8,.7,.6,.5],'semanticAvailable':True,'hardConflict':False,
           'exactCount':0,'candidateCount':8,'retrievalEvidenceRequired':True,
           'branchAgreement':True,'nameAnchorMatch':True,'_modelIdentityOk':True}
        self.assertTrue(e.eligible(f))
        self.assertFalse(e.eligible({**f,'branchAgreement':False}))
        self.assertFalse(e.eligible({**f,'_modelIdentityOk':False}))
        self.assertFalse(e.eligible({**f,'nameAnchorMatch':False}))
        self.assertTrue(e.eligible({**f,'nameAnchorMatch':False,'modelOnlyQuery':True,'modelCodeAgreement':True}))
        self.assertFalse(e.eligible({**f,'baselineScores':[.7,.9,.6,.5,.4]}))

    def test_retrieval_miss_or_rejection_never_changes_select_gold_to_none(self):
        q={'expectedStatus':'SELECT','expectedMaterialGoodsIds':['right']}
        row={'top5':[{'id':'wrong','hardConflicts':['model_code']}]}
        self.assertIsNone(e.prediction(row))
        self.assertFalse(e.is_correct(q,e.prediction(row)))
        self.assertTrue(e.is_correct({'expectedStatus':'NONE','expectedMaterialGoodsIds':[]},None))

    def test_no_missing_attribute_is_inferred_as_conflict(self):
        self.assertEqual(e.prediction({'top5':[{'id':'a','hardConflicts':[]},{'id':'b','hardConflicts':['color']}]}),'a')
        self.assertIsNone(e.prediction({'top5':[]}))


if __name__=='__main__':unittest.main()
