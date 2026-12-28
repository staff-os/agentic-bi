"""协议、标注隔离和评分回归。只需 Python 标准库。"""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compare import check_lock, measure, save, softmax, thresholds
from corpus import LABELS, LANGS, Example, augmented, blind, digest, external, key, splits, styled


class Protocol(unittest.TestCase):
    def test_training_is_disjoint_from_selection_and_calibration(self):
        for design in (splits, augmented, styled):
            train, dev, cal = design()
            keys = [key(x.text) for x in train + dev + cal]
            self.assertEqual(len(keys), len(set(keys)))
            for data in (train, dev, cal):
                for lang in LANGS:
                    self.assertEqual(set(range(8)), {x.label for x in data if x.lang == lang})
        self.assertEqual(splits()[1:], styled()[1:])

    def test_unknown_is_a_real_class_and_abstentions_count(self):
        items = [(i, i, True) for i in range(8)]
        items[0] = (0, LABELS.index('QUERY'), False)
        scores = measure(items)
        self.assertEqual(scores['n'], 8)
        self.assertEqual(scores['correct'], 7)
        self.assertEqual(scores['accepted_action_risk'], 0)
        self.assertAlmostEqual(scores['macro_f1'], (6 + 2 / 3) / 8)
        self.assertEqual(scores['per_class']['UNKNOWN'], 1)
        items[0] = (0, LABELS.index('QUERY'), True)
        self.assertEqual(measure(items)['accepted_action_risk'], 1)
        with self.assertRaises(ValueError):
            measure(items[1:])

    def test_no_confidence_without_calibration_support(self):
        probs = [[1., 0., 0., 0., 0., 0., 0., 0.]] * 11
        self.assertEqual(thresholds(probs, [Example('en', 0, 'x')] * 11)['en'], [1., 1.])
        with self.assertRaises(ValueError):
            softmax([float('nan')] * 8, 1.)
        with self.assertRaises(ValueError):
            softmax([1.] * 7, 1.)

    def test_private_inputs_and_immutable_output(self):
        with self.assertRaises(ValueError):
            external(Path(__file__))
        with TemporaryDirectory() as tmp:
            base = Path(tmp)
            path = base / 'q.tsv'
            path.write_text('a\ten\tHello\nb\tzh\t你好\n', encoding='utf-8')
            ids, items = blind(path)
            self.assertEqual(ids, ['a', 'b'])
            self.assertEqual([r.label for r in items], [-1, -1])
            lock = base / 'lock.json'
            save(lock, {'sha256': {'q.tsv': digest(path)}, 'sources': {}})
            check_lock(base)
            with self.assertRaises(FileExistsError):
                save(lock, {})
            path.write_text('a\ten\tHello\na\ten\tHello\n', encoding='utf-8')
            with self.assertRaises(ValueError):
                blind(path)
            with self.assertRaises(ValueError):
                check_lock(base)


if __name__ == '__main__':
    unittest.main()
