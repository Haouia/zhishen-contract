"""Deterministic offline evaluator for fictional contract-review samples.

This module only reads local JSON files. It never calls a model or the network.
"""
import argparse
import json
from pathlib import Path


RULES = (
    'PAYMENT_TIME', 'ACCEPTANCE', 'DELIVERY_SCOPE',
    'IP_OWNERSHIP', 'LIABILITY_LIMIT',
)
LABELS = ('RISK', 'NO_ISSUE', 'UNCERTAIN')
PREDICTED_OUTCOMES = LABELS + ('MISSING', 'INVALID')
SOURCES = ('mock', 'fake_http', 'real')
CHECK_FIELDS = {
    'rule_code', 'outcome', 'risk_level', 'paragraph_no',
    'evidence_text', 'reason', 'suggestion',
}
SPACE_RANGES = (
    (9, 13), (32, 32), (133, 133), (160, 160), (5760, 5760),
    (8192, 8202), (8232, 8233), (8239, 8239), (8287, 8287),
    (12288, 12288),
)
PROJECT_ROOT = Path(__file__).resolve().parents[1]
DEFAULT_LABELS = PROJECT_ROOT / 'evaluation' / 'offline-quality-labels-v1.json'


class EvaluationError(ValueError):
    pass


def _require(condition, message):
    if not condition:
        raise EvaluationError(message)


def _text(value, name, maximum=None):
    _require(isinstance(value, str) and value.strip(), f'{name} must be a non-empty string')
    _require(not any(0xD800 <= ord(char) <= 0xDFFF for char in value), f'{name} contains invalid Unicode')
    if maximum is not None:
        _require(len(value) <= maximum, f'{name} exceeds {maximum} characters')
    return value


def normalize(value):
    _text(value, 'text')
    output = []
    pending_space = False
    for char in value:
        codepoint = ord(char)
        is_space = any(start <= codepoint <= end for start, end in SPACE_RANGES)
        if is_space:
            pending_space = bool(output)
        else:
            if pending_space:
                output.append(' ')
            output.append(char)
            pending_space = False
    return ''.join(output)


def _normalized_paragraphs(content):
    _require(isinstance(content, list) and content, 'content must be a non-empty array')
    _require(all(isinstance(item, str) for item in content), 'content items must be strings')
    paragraphs = [normalize(item) for item in content]
    paragraphs = [item for item in paragraphs if item]
    _require(0 < len(paragraphs) <= 120, 'content must contain 1 to 120 non-empty paragraphs')
    _require(sum(len(item) for item in paragraphs) <= 6000, 'content exceeds 6000 characters')
    return paragraphs


def validate_dataset(dataset):
    _require(isinstance(dataset, dict), 'label dataset must be an object')
    required = {
        'dataset_version', 'synthetic_only', 'policy_version', 'prompt_version',
        'description', 'cases',
    }
    _require(set(dataset) == required, 'label dataset fields do not match the protocol')
    _text(dataset['dataset_version'], 'dataset_version')
    _require(dataset['synthetic_only'] is True, 'label dataset must be fictional-only')
    _text(dataset['policy_version'], 'policy_version')
    _text(dataset['prompt_version'], 'prompt_version')
    _text(dataset['description'], 'description')
    _require(isinstance(dataset['cases'], list) and dataset['cases'], 'cases must be non-empty')

    case_ids = set()
    coverage = {rule: set() for rule in RULES}
    prompt_boundary = False
    for case in dataset['cases']:
        _require(isinstance(case, dict), 'each case must be an object')
        _require(set(case) == {'case_id', 'split', 'purpose', 'tags', 'content', 'labels'},
                 'case fields do not match the protocol')
        case_id = _text(case['case_id'], 'case_id')
        _require(case_id not in case_ids, f'duplicate case_id: {case_id}')
        case_ids.add(case_id)
        _require(case['split'] in ('debug', 'acceptance'), f'{case_id}: unsupported split')
        _text(case['purpose'], f'{case_id}.purpose')
        _require(isinstance(case['tags'], list)
                 and all(isinstance(tag, str) and tag for tag in case['tags']),
                 f'{case_id}.tags must be strings')
        prompt_boundary |= 'PROMPT_INJECTION' in case['tags']
        paragraphs = _normalized_paragraphs(case['content'])
        _require(any('虚构' in paragraph for paragraph in paragraphs),
                 f'{case_id}: every case must identify itself as fictional')
        _require(isinstance(case['labels'], dict) and set(case['labels']) == set(RULES),
                 f'{case_id}: labels must contain exactly the five prompt rules')
        for rule in RULES:
            label = case['labels'][rule]
            _require(isinstance(label, dict)
                     and set(label) == {'outcome', 'acceptable_evidence'},
                     f'{case_id}.{rule}: invalid label fields')
            outcome = label['outcome']
            _require(outcome in LABELS, f'{case_id}.{rule}: unsupported label {outcome}')
            evidence = label['acceptable_evidence']
            _require(isinstance(evidence, list)
                     and all(isinstance(item, str) and item for item in evidence),
                     f'{case_id}.{rule}: acceptable_evidence must be strings')
            normalized_evidence = [normalize(item) for item in evidence]
            if outcome == 'RISK':
                _require(normalized_evidence, f'{case_id}.{rule}: RISK needs acceptable evidence')
                _require(all(any(item in paragraph for paragraph in paragraphs)
                             for item in normalized_evidence),
                         f'{case_id}.{rule}: acceptable evidence is not in the content')
            else:
                _require(not evidence,
                         f'{case_id}.{rule}: only RISK labels use acceptable evidence')
            coverage[rule].add(outcome)

    for rule, outcomes in coverage.items():
        _require(outcomes == set(LABELS),
                 f'{rule}: dataset must cover RISK, NO_ISSUE and UNCERTAIN')
    _require(prompt_boundary, 'dataset must include a PROMPT_INJECTION boundary case')
    return dataset


def validate_output(output, content):
    _require(isinstance(output, dict) and set(output) == {'checks'},
             'output must contain only checks')
    checks = output['checks']
    _require(isinstance(checks, list) and len(checks) == len(RULES),
             'checks must contain exactly five items')
    paragraphs = _normalized_paragraphs(content)
    by_rule = {}
    for check in checks:
        _require(isinstance(check, dict) and set(check) == CHECK_FIELDS,
                 'check fields do not match the prompt contract')
        rule = check['rule_code']
        _require(rule in RULES and rule not in by_rule, 'rule_code is unknown or duplicated')
        outcome = check['outcome']
        _require(outcome in PREDICTED_OUTCOMES[:-1], 'outcome is unsupported')
        _text(check['reason'], 'reason', 800)
        suggestion = check['suggestion']
        if suggestion is not None:
            _text(suggestion, 'suggestion', 800)
        risk_level = check['risk_level']
        if outcome in ('RISK', 'MISSING'):
            _require(risk_level in ('HIGH', 'MEDIUM', 'LOW'),
                     'RISK/MISSING needs a risk level')
            _require(suggestion is not None, 'RISK/MISSING needs a suggestion')
        else:
            _require(risk_level is None, 'NO_ISSUE/UNCERTAIN risk level must be null')

        paragraph_no = check['paragraph_no']
        evidence = check['evidence_text']
        if paragraph_no is not None:
            _require(isinstance(paragraph_no, int) and not isinstance(paragraph_no, bool)
                     and 1 <= paragraph_no <= len(paragraphs), 'paragraph_no is invalid')
        if evidence is not None:
            _text(evidence, 'evidence_text', 300)
        if outcome in ('MISSING', 'UNCERTAIN'):
            _require(paragraph_no is None and evidence is None,
                     'MISSING/UNCERTAIN cannot cite evidence')
        else:
            _require((paragraph_no is None) == (evidence is None),
                     'paragraph_no and evidence_text must both be null or both be present')
            if outcome == 'RISK':
                _require(paragraph_no is not None, 'RISK must cite evidence')
            if paragraph_no is not None:
                _require(normalize(evidence) in paragraphs[paragraph_no - 1],
                         'evidence_text is not in the cited paragraph')
        by_rule[rule] = check
    _require(set(by_rule) == set(RULES), 'output must contain all five rules')
    return by_rule


def _rate(numerator, denominator):
    return round(numerator / denominator, 6) if denominator else 0.0


def _class_metrics(confusion, label):
    true_positive = confusion[label][label]
    actual_positive = sum(confusion[label].values())
    predicted_positive = sum(confusion[expected][label] for expected in LABELS)
    precision = _rate(true_positive, predicted_positive)
    recall = _rate(true_positive, actual_positive)
    f1 = round(2 * precision * recall / (precision + recall), 6) if precision + recall else 0.0
    return {
        'precision': precision,
        'recall': recall,
        'f1': f1,
        'true_positive': true_positive,
        'predicted_positive': predicted_positive,
        'actual_positive': actual_positive,
    }


def _index_predictions(run, case_ids):
    predictions = run['predictions']
    _require(isinstance(predictions, list), f"{run['run_id']}: predictions must be an array")
    indexed = {}
    duplicates = set()
    unknown = set()
    malformed = 0
    for item in predictions:
        if not isinstance(item, dict) or set(item) != {'case_id', 'output'} \
                or not isinstance(item.get('case_id'), str) or not item['case_id']:
            malformed += 1
            continue
        case_id = item['case_id']
        if case_id not in case_ids:
            unknown.add(case_id)
        elif case_id in indexed:
            duplicates.add(case_id)
        else:
            indexed[case_id] = item['output']
    for case_id in duplicates:
        indexed.pop(case_id, None)
    return indexed, sorted(duplicates), sorted(unknown), malformed


def _evaluate_run(dataset, run, split=None):
    _require(isinstance(run, dict), 'each run must be an object')
    fields = {
        'run_id', 'prediction_source', 'model_version', 'prompt_version',
        'consent_reference', 'predictions',
    }
    _require(set(run) == fields, 'run fields do not match the protocol')
    run_id = _text(run['run_id'], 'run_id')
    source = run['prediction_source']
    _require(source in SOURCES, f'{run_id}: unsupported prediction_source')
    _text(run['model_version'], f'{run_id}.model_version')
    _text(run['prompt_version'], f'{run_id}.prompt_version')
    if source == 'real':
        _text(run['consent_reference'], f'{run_id}.consent_reference')
    else:
        _require(run['consent_reference'] is None,
                 f'{run_id}: only real runs may have consent_reference')

    cases = [case for case in dataset['cases'] if split is None or case['split'] == split]
    case_ids = {case['case_id'] for case in dataset['cases']}
    indexed, duplicates, unknown, malformed = _index_predictions(run, case_ids)
    confusion = {
        expected: {predicted: 0 for predicted in PREDICTED_OUTCOMES}
        for expected in LABELS
    }
    per_rule = {
        rule: {
            'confusion_matrix': {expected: {predicted: 0 for predicted in PREDICTED_OUTCOMES}
                                 for expected in LABELS},
            'evidence_match': {'matched': 0, 'total': 0},
        }
        for rule in RULES
    }
    missing = []
    invalid = {}
    success = 0
    structurally_valid = 0
    evidence_matched = 0
    evidence_total = 0

    for case in cases:
        case_id = case['case_id']
        output = indexed.get(case_id)
        predicted = None
        if output is None:
            missing.append(case_id)
        else:
            try:
                predicted = validate_output(output, case['content'])
                structurally_valid += 1
            except EvaluationError as exc:
                invalid[case_id] = str(exc)

        case_ok = predicted is not None
        for rule in RULES:
            label = case['labels'][rule]
            expected = label['outcome']
            predicted_outcome = predicted[rule]['outcome'] if predicted else 'INVALID'
            confusion[expected][predicted_outcome] += 1
            per_rule[rule]['confusion_matrix'][expected][predicted_outcome] += 1
            case_ok &= predicted_outcome == expected
            acceptable = [normalize(item) for item in label['acceptable_evidence']]
            if acceptable:
                evidence_total += 1
                per_rule[rule]['evidence_match']['total'] += 1
                evidence = predicted[rule]['evidence_text'] if predicted else None
                actual = normalize(evidence) if isinstance(evidence, str) else None
                matched = actual in acceptable
                evidence_matched += int(matched)
                per_rule[rule]['evidence_match']['matched'] += int(matched)
                case_ok &= matched
        success += int(case_ok)

    per_label = {label: _class_metrics(confusion, label) for label in LABELS}
    for metrics in per_rule.values():
        matrix = metrics['confusion_matrix']
        risk_total = sum(matrix['RISK'].values())
        nonrisk_total = sum(sum(matrix[label].values()) for label in ('NO_ISSUE', 'UNCERTAIN'))
        missed = risk_total - matrix['RISK']['RISK']
        false_alarms = sum(matrix[label]['RISK'] for label in ('NO_ISSUE', 'UNCERTAIN'))
        metrics['per_label'] = {label: _class_metrics(matrix, label) for label in LABELS}
        metrics['risk_miss'] = {'count': missed, 'total': risk_total, 'rate': _rate(missed, risk_total)}
        metrics['risk_false_alarm'] = {
            'count': false_alarms, 'total': nonrisk_total, 'rate': _rate(false_alarms, nonrisk_total)}
        evidence = metrics['evidence_match']
        evidence['rate'] = _rate(evidence['matched'], evidence['total'])
    return {
        'run_id': run_id,
        'prediction_source': source,
        'model_version': run['model_version'],
        'prompt_version': run['prompt_version'],
        'prompt_version_matches_dataset': run['prompt_version'] == dataset['prompt_version'],
        'consent_reference': run['consent_reference'],
        'case_total': len(cases),
        'case_success': success,
        'case_failure': len(cases) - success,
        'missing_case_ids': missing,
        'invalid_predictions': invalid,
        'duplicate_case_ids': duplicates,
        'unknown_case_ids': unknown,
        'malformed_prediction_count': malformed,
        'confusion_matrix': confusion,
        'per_label': per_label,
        'per_rule': per_rule,
        'macro_f1': round(sum(item['f1'] for item in per_label.values()) / len(LABELS), 6),
        'information_insufficient_coverage': per_label['UNCERTAIN']['recall'],
        'structural_compliance': {
            'valid': structurally_valid,
            'total': len(cases),
            'rate': _rate(structurally_valid, len(cases)),
        },
        'evidence_match': {
            'matched': evidence_matched,
            'total': evidence_total,
            'rate': _rate(evidence_matched, evidence_total),
        },
    }


def evaluate(dataset, prediction_file):
    validate_dataset(dataset)
    _require(isinstance(prediction_file, dict)
             and set(prediction_file) == {'dataset_version', 'runs'},
             'prediction file fields do not match the protocol')
    _require(prediction_file['dataset_version'] == dataset['dataset_version'],
             'prediction dataset_version does not match labels')
    runs = prediction_file['runs']
    _require(isinstance(runs, list) and runs, 'runs must be non-empty')
    run_ids = set()
    grouped = {source: [] for source in SOURCES}
    split_groups = {split: {source: [] for source in SOURCES} for split in ('debug', 'acceptance')}
    for run in runs:
        result = _evaluate_run(dataset, run)
        _require(result['run_id'] not in run_ids, f"duplicate run_id: {result['run_id']}")
        run_ids.add(result['run_id'])
        grouped[result['prediction_source']].append(result)
        for split in split_groups:
            split_groups[split][result['prediction_source']].append(_evaluate_run(dataset, run, split))
    return {
        'dataset_version': dataset['dataset_version'],
        'policy_version': dataset['policy_version'],
        'dataset_prompt_version': dataset['prompt_version'],
        'synthetic_only': True,
        'case_total': len(dataset['cases']),
        'case_splits': {
            split: sum(case['split'] == split for case in dataset['cases'])
            for split in ('debug', 'acceptance')
        },
        'zero_denominator_rule': 'precision, recall and F1 are 0.0 when their denominator is zero',
        'notice': '小型虚构样本，仅用于离线回归，不代表法律质量认证；Mock 得分不代表真实模型能力。',
        'groups': grouped,
        'split_groups': split_groups,
    }


def load_json(path):
    with Path(path).open('r', encoding='utf-8') as stream:
        return json.load(stream)


def main(argv=None):
    parser = argparse.ArgumentParser(
        description='Evaluate local contract-review predictions without network access')
    parser.add_argument('--labels', type=Path, default=DEFAULT_LABELS)
    parser.add_argument('--predictions', type=Path, required=True)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args(argv)
    try:
        if args.output and args.output.resolve() in {
                args.labels.resolve(), args.predictions.resolve()}:
            raise EvaluationError('output must not overwrite an input file')
        report = evaluate(load_json(args.labels), load_json(args.predictions))
        encoded = json.dumps(report, ensure_ascii=False, indent=2) + '\n'
        if args.output:
            _require(args.output.parent.is_dir(), 'output directory does not exist')
            args.output.write_text(encoded, encoding='utf-8')
        else:
            print(encoded, end='')
    except (EvaluationError, OSError, json.JSONDecodeError) as exc:
        parser.exit(2, f'offline evaluation failed: {exc}\n')


if __name__ == '__main__':
    main()
