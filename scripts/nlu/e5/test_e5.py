"""独立的概率、风险、覆盖及封存协议测试。测试用例不使用盲评原文。"""
from pathlib import Path
import tempfile
import unittest

import torch

from materials import LABELS, LANGS, key, partitions, save
from candidate import kernel
from evaluate import summary
from fit_e5 import contrast
from policy import VIEWS, accepted, calibrate, consensus, metrics, temperature


class Check(unittest.TestCase):
    def test_data_boundaries(self):
        data, dev, cal = partitions()
        all_text = [key(x.text) for x in [r for r, _ in data] + dev + cal]
        self.assertEqual(len(set(all_text)), len(all_text))
        self.assertEqual(LABELS[5:], ('QUERY', 'ANALYSIS', 'REPORT'))
        for group in (dev, cal):
            for lang in LANGS:
                self.assertEqual({x.label for x in group if x.lang == lang}, set(range(8)))

    def test_conflicting_heads_abstain_without_rewriting_labels(self):
        answers = torch.eye(8)[[0, 5, 7, 4]]
        views = {k: answers.clone() for k in VIEWS}
        views['joint'][0] = torch.eye(8)[1]
        views['joint'][1] = torch.eye(8)[2]
        action = torch.tensor([[.9, .1], [.1, .9], [.1, .9], [.9, .1]])
        heads = {'plain': action, 'paired': action.clone()}
        heads['paired'][2] = torch.tensor([.8, .2])
        safe, votes = consensus(views, heads, answers)
        self.assertEqual(votes.tolist(), [3, 3, 4, 4])
        self.assertEqual(safe.tolist(), [True, False, False, True])
        self.assertEqual(answers.argmax(1).tolist(), [0, 5, 7, 4])

    def test_abstention_does_not_inflate_f1(self):
        truth = torch.arange(8)
        pred = truth.clone()
        pred[0] = 5
        self.assertAlmostEqual(metrics(truth, pred)[0], (6 + 2 / 3) / 8)
        pairs = [(i, [int(p), .97, .95, i != 0]) for i, p in enumerate(pred)]
        result = summary(pairs, True)
        self.assertEqual((result['high_wrong'], result['accepted_risk'], result['action_risk']), (1, 0, 1))
        self.assertEqual(result['correct'], 7)
        with self.assertRaises(ValueError):
            metrics(truth[1:], pred[1:])

    def test_small_group_and_threshold_tie(self):
        prob = torch.eye(8)
        ids = torch.zeros(8, dtype=torch.long)
        mask = torch.ones(8, dtype=torch.bool)
        limits = calibrate(prob, torch.arange(8), ids, mask)
        self.assertFalse(accepted(prob, ids, limits, mask).any())
        with self.assertRaises(ValueError):
            temperature(torch.full((8, 8), float('nan')), torch.arange(8))

    def test_kernel_has_no_cross_question_dependency(self):
        rows = torch.arange(72, dtype=torch.float32).reshape(3, 6, 4)
        test = rows[:, 1:4]
        weights = (.5, .25, .25)
        torch.testing.assert_close(kernel(rows, test, weights, 3)[:1],
                                   kernel(rows, test[:, :1], weights, 3))

    def test_cross_language_positive_pair_has_finite_gradient(self):
        x = torch.eye(4, requires_grad=True)
        contrast(x, torch.tensor([1, 1, 2, 3]), torch.tensor([0, 2, 1, 0])).backward()
        self.assertTrue(torch.isfinite(x.grad).all())
        self.assertGreater(x.grad.abs().sum().item(), 0)

    def test_output_cannot_overwrite_first_score(self):
        with tempfile.TemporaryDirectory() as path:
            dest = Path(path) / 'grade'
            save(dest, {'n': 8})
            with self.assertRaises(FileExistsError):
                save(dest, {'n': 9})


if __name__ == '__main__':
    unittest.main()
