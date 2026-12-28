"""独立合成测试，验证蒸馏约束、动作门槛和拒判计分。"""
import unittest
from pathlib import Path
import sys

import torch

from decision import NAMES, LANGS, accept, calibrate, guard, mix
from experiment import validate
from train_gpu import choose_weights, objective
from transfer_data import variants, prepare

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'e5'))
from evaluate import summary
from materials import LABELS


class TransferTest(unittest.TestCase):
    def test_topic_family_and_script_boundaries(self):
        rows = list(variants(prepare(Path(__file__).resolve().parents[3])))
        self.assertGreater(len(rows), 200)
        self.assertEqual(LABELS[5:], ('QUERY', 'ANALYSIS', 'REPORT'))
        for row in rows:
            self.assertIn(row.lang, LANGS)
            self.assertNotIn('[数]', row.text)

    def test_class_balance_precedes_language_weight(self):
        y = torch.tensor([0, 0, 1, 2, 2])
        lang = torch.tensor([0, 0, 0, 1, 1])
        w = choose_weights(y, lang, torch.tensor([0, 1, 2, 3, 4]))
        self.assertAlmostEqual(float(w[:2].sum()), float(w[2]), places=5)
        self.assertAlmostEqual(float(w[:2].sum() / w[3:].sum()), 1.4, places=5)

    def test_wrong_teacher_and_new_rows_do_not_distill(self):
        class Toy:
            head = torch.nn.Linear(10, 8)
            action = torch.nn.Linear(10, 2)
        x = torch.eye(10, requires_grad=True)
        y = torch.arange(10) % 8
        language = torch.arange(10) % 3
        wrong = torch.eye(8)[(y + 1) % 8]
        all_old = torch.ones(10, dtype=torch.bool)
        model = Toy()
        a = objective(model, x, y, language, wrong, all_old)
        b = objective(model, x, y, language, torch.eye(8)[y], ~all_old)
        torch.testing.assert_close(a, b)
        objective(model, x, y, language, None, all_old).backward()
        self.assertTrue(torch.isfinite(x.grad).all())

    def test_disagreeing_action_cannot_pass_unanimity(self):
        chosen = torch.eye(8)[[5, 6, 7, 1]]
        views = {name: chosen.clone() for name in NAMES}
        views['original'][0] = torch.eye(8)[6]
        votes = torch.tensor([[0., 9.], [0., 9.], [0., 9.], [9., 0.]])
        packed = torch.cat((torch.zeros(4, 776), votes), dim=1)
        heads = {'retain': packed.clone(), 'broaden': packed.clone()}
        heads['retain'][1, 776:] = torch.tensor([8., 0.])
        self.assertEqual(guard(views, heads, chosen).tolist(), [False, False, True, True])
        self.assertEqual(mix(views, (0., .5, .5)).argmax(1).tolist(), [5, 6, 7, 1])
        with self.assertRaises(ValueError):
            guard(views, {k: votes.softmax(1) for k in heads}, chosen)

    def test_calibration_and_inference_keep_valid_actions(self):
        y = torch.arange(8).repeat(24)
        lang = torch.zeros_like(y)
        prob = torch.eye(8)[y]
        views = {name: prob for name in NAMES}
        features = torch.zeros(len(y), 778)
        features[torch.arange(len(y)), 776 + (y >= 5).long()] = 6
        mask = guard(views, {name: features for name in NAMES[1:]}, prob)
        limits = calibrate(prob, y, lang, mask)
        self.assertEqual(limits[1]['n'], 72)
        self.assertTrue(accept(prob, lang, limits, mask).all())

    def test_unsafe_action_partition_does_not_block_help(self):
        truth = torch.tensor([1] * 25 + [5] * 24 + [0])
        lang = torch.full_like(truth, 2)
        prob = torch.eye(8)[truth]
        prob[-1] = torch.eye(8)[5]
        enabled = torch.ones_like(truth, dtype=torch.bool)
        limits = calibrate(prob, truth, lang, enabled)
        keep = accept(prob, lang, limits, enabled)
        self.assertTrue(keep[:25].all())
        self.assertFalse(keep[25:].any())
        self.assertFalse(accept(prob, torch.zeros_like(lang), limits, enabled).any())

    def test_input_and_gold_must_match(self):
        with self.assertRaises(ValueError):
            validate(['a', 'b'], [('a', 1), ('a', 2)])
        with self.assertRaises(ValueError):
            validate(['a', 'b'], [('a', 1)])
        self.assertEqual(validate(['a', 'b'], [('b', 2), ('a', 1)])['b'], 2)

    def test_abstaining_does_not_erase_a_mistake(self):
        rows = [(i, [i, .99, .9, True]) for i in range(8)]
        rows[0] = (0, [6, .99, .95, False])
        stats = summary(rows, True)
        self.assertEqual(stats['accepted'], 7)
        self.assertEqual(stats['accepted_risk'], 0)
        self.assertEqual(stats['high_wrong'], 1)
        self.assertLess(stats['macro_f1'], 1)


if __name__ == '__main__':
    unittest.main()
