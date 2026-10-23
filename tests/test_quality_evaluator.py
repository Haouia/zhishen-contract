import copy
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest


ROOT = Path(__file__).parents[1]
SPEC = importlib.util.spec_from_file_location(
    'quality_evaluator', ROOT / 'python-assistant/evaluate_reports.py')
evaluator = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(evaluator)


class QualityEvaluatorTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dataset = evaluator.load_json(ROOT / 'evaluation/offline-quality-labels-v1.json')
        cls.predictions = evaluator.load_json(ROOT / 'evaluation/mock-predictions-v1.json')

    def test_fixed_dataset_covers_required_labels_and_prompt_boundary(self):
        evaluator.validate_dataset(self.dataset)
        self.assertEqual(len(self.dataset['cases']), 7)
        self.assertTrue(any(
            'PROMPT_INJECTION' in case['tags'] for case in self.dataset['cases']))
        for rule in evaluator.RULES:
            self.assertEqual(
                {case['labels'][rule]['outcome'] for case in self.dataset['cases']},
                set(evaluator.LABELS))

    def test_reference_mock_is_perfect_but_explicitly_disclaimed(self):
        report = evaluator.evaluate(self.dataset, self.predictions)
        result = report['groups']['mock'][0]
        self.assertEqual(report['case_splits'], {'debug': 3, 'acceptance': 4})
        self.assertEqual((result['case_total'], result['case_success'], result['case_failure']),
                         (7, 7, 0))
        self.assertEqual(result['macro_f1'], 1.0)
        self.assertEqual(result['structural_compliance'], {'valid': 7, 'total': 7, 'rate': 1.0})
        self.assertEqual(result['evidence_match'], {'matched': 5, 'total': 5, 'rate': 1.0})
        self.assertEqual(result['per_label']['RISK']['actual_positive'], 5)
        self.assertEqual(result['per_label']['NO_ISSUE']['actual_positive'], 25)
        self.assertEqual(result['per_label']['UNCERTAIN']['actual_positive'], 5)
        self.assertIn('Mock 得分不代表真实模型能力', report['notice'])

    def test_missing_case_is_failure_in_all_relevant_denominators(self):
        predictions = copy.deepcopy(self.predictions)
        predictions['runs'][0]['predictions'].pop(0)
        result = evaluator.evaluate(self.dataset, predictions)['groups']['mock'][0]
        self.assertEqual(result['case_success'], 6)
        self.assertEqual(result['case_failure'], 1)
        self.assertEqual(result['missing_case_ids'], ['Q01_PAYMENT_TIME_RISK'])
        self.assertEqual(result['structural_compliance'], {
            'valid': 6, 'total': 7, 'rate': 0.857143})
        self.assertEqual(result['evidence_match'], {'matched': 4, 'total': 5, 'rate': 0.8})
        self.assertEqual(result['confusion_matrix']['RISK']['INVALID'], 1)
        self.assertEqual(result['confusion_matrix']['NO_ISSUE']['INVALID'], 4)

    def test_structurally_invalid_case_is_not_partially_scored(self):
        predictions = copy.deepcopy(self.predictions)
        del predictions['runs'][0]['predictions'][0]['output']['checks'][0]['reason']
        result = evaluator.evaluate(self.dataset, predictions)['groups']['mock'][0]
        self.assertEqual(result['case_failure'], 1)
        self.assertIn('Q01_PAYMENT_TIME_RISK', result['invalid_predictions'])
        self.assertEqual(result['structural_compliance']['valid'], 6)
        self.assertEqual(result['confusion_matrix']['RISK']['INVALID'], 1)

    def test_valid_but_wrong_outcome_affects_confusion_and_evidence(self):
        predictions = copy.deepcopy(self.predictions)
        check = predictions['runs'][0]['predictions'][0]['output']['checks'][0]
        check.update({
            'outcome': 'NO_ISSUE', 'risk_level': None, 'paragraph_no': None,
            'evidence_text': None, 'suggestion': None,
        })
        result = evaluator.evaluate(self.dataset, predictions)['groups']['mock'][0]
        self.assertEqual(result['structural_compliance']['rate'], 1.0)
        self.assertEqual(result['case_failure'], 1)
        self.assertEqual(result['confusion_matrix']['RISK']['NO_ISSUE'], 1)
        self.assertEqual(result['per_label']['RISK']['recall'], 0.8)
        self.assertEqual(result['evidence_match']['rate'], 0.8)

    def test_sources_are_grouped_and_real_run_requires_consent_reference(self):
        predictions = copy.deepcopy(self.predictions)
        fake = copy.deepcopy(predictions['runs'][0])
        fake.update({'run_id': 'fake-http-v1', 'prediction_source': 'fake_http',
                     'model_version': 'local-fake-server-v1'})
        real = copy.deepcopy(predictions['runs'][0])
        real.update({'run_id': 'real-opt-in-v1', 'prediction_source': 'real',
                     'model_version': 'recorded-model-v1',
                     'consent_reference': 'manual-opt-in-record-001'})
        predictions['runs'].extend([fake, real])
        report = evaluator.evaluate(self.dataset, predictions)
        self.assertEqual({key: len(value) for key, value in report['groups'].items()},
                         {'mock': 1, 'fake_http': 1, 'real': 1})
        real['consent_reference'] = None
        with self.assertRaisesRegex(evaluator.EvaluationError, 'consent_reference'):
            evaluator.evaluate(self.dataset, predictions)

    def test_zero_denominator_rule_and_output_are_deterministic(self):
        predictions = copy.deepcopy(self.predictions)
        for item in predictions['runs'][0]['predictions']:
            for check in item['output']['checks']:
                check.update({
                    'outcome': 'NO_ISSUE', 'risk_level': None, 'paragraph_no': None,
                    'evidence_text': None, 'suggestion': None,
                })
        first = evaluator.evaluate(self.dataset, predictions)
        second = evaluator.evaluate(self.dataset, predictions)
        metrics = first['groups']['mock'][0]['per_label']['RISK']
        self.assertEqual(first, second)
        self.assertEqual(metrics['predicted_positive'], 0)
        self.assertEqual(metrics['precision'], 0.0)

    def test_per_rule_miss_and_false_alarm_keep_invalid_predictions_in_denominator(self):
        predictions = copy.deepcopy(self.predictions)
        checks = predictions['runs'][0]['predictions'][0]['output']['checks']
        checks[0].update({'outcome': 'NO_ISSUE', 'risk_level': None, 'paragraph_no': None,
                          'evidence_text': None, 'suggestion': None})
        checks[1].update({'outcome': 'RISK', 'risk_level': 'LOW', 'paragraph_no': 3,
                          'evidence_text': self.dataset['cases'][0]['content'][2],
                          'suggestion': '虚构误报用例'})
        result = evaluator.evaluate(self.dataset, predictions)['groups']['mock'][0]['per_rule']
        self.assertEqual(result['PAYMENT_TIME']['risk_miss'], {'count': 1, 'total': 1, 'rate': 1.0})
        self.assertEqual(result['ACCEPTANCE']['risk_false_alarm'],
                         {'count': 1, 'total': 6, 'rate': 0.166667})
        del checks[0]['reason']
        result = evaluator.evaluate(self.dataset, predictions)['groups']['mock'][0]['per_rule']
        self.assertEqual(result['PAYMENT_TIME']['risk_miss']['count'], 1)
        self.assertEqual(result['ACCEPTANCE']['confusion_matrix']['NO_ISSUE']['INVALID'], 1)

    def test_acceptance_split_does_not_hide_misses_behind_debug_results(self):
        predictions = copy.deepcopy(self.predictions)
        acceptance_ids = {case['case_id'] for case in self.dataset['cases']
                          if case['split'] == 'acceptance'}
        predictions['runs'][0]['predictions'] = [item for item in predictions['runs'][0]['predictions']
                                                if item['case_id'] not in acceptance_ids]
        report = evaluator.evaluate(self.dataset, predictions)
        debug = report['split_groups']['debug']['mock'][0]
        acceptance = report['split_groups']['acceptance']['mock'][0]
        self.assertEqual((debug['case_total'], debug['case_success']), (3, 3))
        self.assertEqual((acceptance['case_total'], acceptance['case_failure']), (4, 4))
        self.assertEqual(set(acceptance['missing_case_ids']), acceptance_ids)
        self.assertEqual(acceptance['unknown_case_ids'], [])
        self.assertEqual(acceptance['structural_compliance']['rate'], 0.0)

    def test_prompt_version_drift_is_visible_in_every_split(self):
        predictions = copy.deepcopy(self.predictions)
        predictions['runs'][0]['prompt_version'] = 'unapproved-prompt-v2'
        report = evaluator.evaluate(self.dataset, predictions)
        self.assertFalse(report['groups']['mock'][0]['prompt_version_matches_dataset'])
        for split in ('debug', 'acceptance'):
            self.assertFalse(report['split_groups'][split]['mock'][0]['prompt_version_matches_dataset'])

    def test_cli_writes_reproducible_local_json(self):
        with tempfile.TemporaryDirectory(dir=ROOT) as folder:
            output = Path(folder) / 'report.json'
            evaluator.main([
                '--labels', str(ROOT / 'evaluation/offline-quality-labels-v1.json'),
                '--predictions', str(ROOT / 'evaluation/mock-predictions-v1.json'),
                '--output', str(output),
            ])
            report = json.loads(output.read_text(encoding='utf-8'))
            self.assertEqual(report['dataset_version'], 'offline-quality-v1')
            self.assertEqual(report['groups']['mock'][0]['model_version'],
                             'deterministic-reference-fixture-v1')


if __name__ == '__main__':
    unittest.main()
