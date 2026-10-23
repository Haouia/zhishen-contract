import importlib.util
import json
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location('evaluate_assistant', ROOT / 'python-assistant/evaluate_assistant.py')
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class AssistantEvaluatorTest(unittest.TestCase):
    def setUp(self):
        self.dataset = json.loads((ROOT / 'evaluation/assistant-development-v1.json').read_text(encoding='utf-8'))

    def test_reference_outputs_are_only_a_deterministic_fixture(self):
        runs = [{'run_id': str(i), 'case_id': case['case_id'], 'status': 'SUCCEEDED', 'output': case['expected']}
                for i, case in enumerate(self.dataset['cases'])]
        result = MODULE.evaluate(self.dataset, {'prediction_source': 'fake_http', 'runs': runs})
        self.assertEqual(result['summary']['facts_correct'], 96)
        self.assertEqual(result['summary']['checks_correct'], 60)
        self.assertEqual(result['per_rule']['PAYMENT_TIME']['total'], 12)
        self.assertEqual(result['per_fact']['party_b']['correct'], 12)
        self.assertEqual(result['prediction_source'], 'fake_http')

    def test_failed_run_and_invented_fact_are_not_dropped(self):
        case = self.dataset['cases'][0]
        result = MODULE.evaluate(self.dataset, {'prediction_source': 'real', 'runs': [
            {'run_id': 'failed', 'case_id': case['case_id'], 'status': 'FAILED'}]})
        self.assertEqual(result['summary']['facts_total'], 8)
        self.assertEqual(result['summary']['facts_correct'], 0)
        self.assertEqual(result['summary']['successful_runs'], 0)
        self.assertEqual(result['per_rule']['PAYMENT_TIME']['total'], 1)
        self.assertEqual(result['per_rule']['PAYMENT_TIME']['correct'], 0)
        self.assertEqual(result['summary']['unattempted_runs'], 14)

    def test_unknown_case_cannot_create_a_score(self):
        with self.assertRaises(ValueError):
            MODULE.evaluate(self.dataset, {'prediction_source': 'real', 'runs': [
                {'run_id': 'bad', 'case_id': 'unknown', 'status': 'FAILED'}]})
