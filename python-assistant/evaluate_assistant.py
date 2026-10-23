"""Offline development metrics for fictional assistant runs; no network or legal certification."""
import argparse
import hashlib
import json
from pathlib import Path


def evaluate(dataset, predictions):
    cases = {case['case_id']: case for case in dataset['cases']}
    results = []
    per_rule = {}
    per_fact = {}
    for run in predictions['runs']:
        case = cases.get(run.get('case_id'))
        if case is None:
            raise ValueError('Unknown development case')
        output = run.get('output')
        record = {'case_id': run['case_id'], 'run_id': run['run_id'], 'status': run['status'],
                  'latency_ms': run.get('latency_ms'), 'facts_correct': 0, 'facts_total': 8,
                  'checks_correct': 0, 'checks_total': 5, 'risk_misses': 0, 'risk_false_alarms': 0,
                  'revision_count': 0, 'revision_semantics': 'PENDING_HUMAN_REVIEW'}
        expected = case['expected']
        facts = {fact['field']: fact for fact in (output or {}).get('facts', [])}
        for fact in expected['facts']:
            metric = per_fact.setdefault(fact['field'], {'correct': 0, 'total': 0})
            actual = facts.get(fact['field'], {})
            correct = actual.get('status') == fact['status']
            if fact['status'] == 'PRESENT':
                value = actual.get('value')
                correct = correct and isinstance(value, str) and fact['value'] in value and any(
                    value in evidence['quote'] for evidence in actual.get('evidence', []))
            else:
                correct = correct and actual.get('value') is None
            record['facts_correct'] += bool(correct)
            metric['total'] += 1
            metric['correct'] += bool(correct)
        checks = {check['rule_code']: check for check in (output or {}).get('checks', [])}
        for check in expected['checks']:
            actual = checks.get(check['rule_code'], {}).get('outcome')
            metric = per_rule.setdefault(check['rule_code'], {'correct': 0, 'total': 0,
                                        'expected_risks': 0, 'risk_misses': 0, 'risk_false_alarms': 0})
            metric['total'] += 1
            metric['correct'] += actual == check['outcome']
            metric['expected_risks'] += check['outcome'] == 'RISK'
            metric['risk_misses'] += check['outcome'] == 'RISK' and actual != 'RISK'
            metric['risk_false_alarms'] += check['outcome'] != 'RISK' and actual == 'RISK'
            record['checks_correct'] += actual == check['outcome']
            record['risk_misses'] += check['outcome'] == 'RISK' and actual != 'RISK'
            record['risk_false_alarms'] += check['outcome'] != 'RISK' and actual == 'RISK'
        record['revision_count'] = len((output or {}).get('revisions', []))
        results.append(record)
    return {'dataset_version': dataset['dataset_version'], 'prediction_source': predictions['prediction_source'],
            'runs': results, 'per_rule': per_rule, 'per_fact': per_fact, 'summary': {
                'runs': len(results), 'successful_runs': sum(r['status'] == 'SUCCEEDED' for r in results),
                'planned_runs': len(cases) + len(dataset.get('repeat_case_ids', [])),
                'unattempted_runs': max(0, len(cases) + len(dataset.get('repeat_case_ids', [])) - len(results)),
                'facts_correct': sum(r['facts_correct'] for r in results), 'facts_total': len(results) * 8,
                'checks_correct': sum(r['checks_correct'] for r in results), 'checks_total': len(results) * 5,
                'risk_misses': sum(r['risk_misses'] for r in results),
                'risk_false_alarms': sum(r['risk_false_alarms'] for r in results)},
            'limitations': ['Developer-created fictional labels, not independent blind acceptance',
                            'Fact metrics accept a sourced span containing the labelled value',
                            'Semantic correctness of proposed transaction changes needs human review',
                            'Failed or missing outputs remain in all denominators']}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dataset', default='evaluation/assistant-development-v1.json')
    parser.add_argument('--predictions', required=True)
    parser.add_argument('--output')
    args = parser.parse_args()
    data = Path(args.dataset).read_bytes()
    predictions = Path(args.predictions).read_bytes()
    result = evaluate(json.loads(data), json.loads(predictions))
    result['dataset_sha256'] = hashlib.sha256(data).hexdigest()
    result['predictions_sha256'] = hashlib.sha256(predictions).hexdigest()
    encoded = json.dumps(result, ensure_ascii=False, indent=2) + '\n'
    if args.output:
        Path(args.output).write_text(encoded, encoding='utf-8')
    else:
        print(encoded, end='')


if __name__ == '__main__':
    main()
