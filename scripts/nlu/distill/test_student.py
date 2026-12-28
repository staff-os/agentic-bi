"""独立构造的蒸馏、动作和计分检查，不使用业务盲题。"""
import sys
from pathlib import Path
import unittest

import torch

from student import distillation, weights, measure
from screen import decide, fit_gate, veto
from run import summarize

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'e5'))
from decision import calibrate, accept


class StudentTest(unittest.TestCase):
    def test_wrong_teacher_never_contributes_to_distillation(self):
        y = torch.arange(8)
        logits = torch.randn(8, 8, requires_grad=True)
        soft = torch.eye(8)[(y + 1) % 8]
        loss = distillation(logits, y, soft)
        loss.backward()
        self.assertEqual(loss.item(), 0.)
        self.assertEqual(logits.grad.abs().max().item(), 0.)

    def test_only_correct_non_tied_rows_supply_a_gradient(self):
        y = torch.tensor([0, 1, 2])
        logits = torch.zeros(3, 8, requires_grad=True)
        soft = torch.eye(8)[[0, 3, 2]]
        soft[2] = 1 / 8
        distillation(logits, y, soft).backward()
        self.assertLess(logits.grad[0, 0].item(), 0.)
        self.assertEqual(logits.grad[1:].abs().max().item(), 0.)
        with self.assertRaises(ValueError):
            distillation(logits, y, soft[1:])

    def test_sampling_weights_balance_classes_within_language(self):
        y = torch.tensor([1, 1, 0, 0, 0])
        lang = torch.tensor([0, 0, 0, 1, 2])
        z = weights(y, lang, torch.arange(5))
        self.assertAlmostEqual(float(z[:2].sum()), float(z[2]), places=5)
        self.assertGreater(float(z[2]), float(z[3]))
        self.assertAlmostEqual(float(z[3]), float(z[4]), places=5)

    def test_double_check_does_not_replace_any_class(self):
        p = torch.eye(8)[[5, 6, 7, 3, 4]]
        other = p.clone()
        other[0] = torch.eye(8)[0]
        action = torch.tensor([[0., 6.], [0., 6.], [0., 1.], [0., 6.], [6., 0.]])
        mask = veto(p, other, action, p)
        self.assertEqual(mask.tolist(), [False, True, False, False, True])
        self.assertEqual(p.argmax(1).tolist(), [5, 6, 7, 3, 4])
        with self.assertRaises(ValueError):
            veto(p, other, p, p)

    def test_low_support_cannot_activate_data_actions(self):
        y = torch.tensor([0] * 24 + [5] * 10)
        p = torch.eye(8)[y]
        lang = torch.zeros_like(y)
        safe = torch.ones_like(y, dtype=torch.bool)
        limits = calibrate(p, y, lang, safe)
        self.assertEqual(int(accept(p, lang, limits, safe).sum()), 24)
        self.assertEqual(int(accept(p, lang + 1, limits, safe).sum()), 0)

    def test_gate_uses_same_raw_action_columns_at_both_stages(self):
        y = torch.arange(8).repeat(16)
        lang = torch.zeros_like(y)
        actions = torch.eye(2)[(y >= 5).long()] * 7
        logits = torch.eye(8)[y] * 9
        config = dict(head_temperature=1., kernel_temperature=1., weight=.5)
        config['limits'] = fit_gate(logits, logits, actions, config, y, lang)
        prob, keep = decide(logits, logits, actions, config, lang)
        self.assertTrue(keep.all())
        self.assertTrue(prob.argmax(1).eq(y).all())
        with self.assertRaises(ValueError):
            fit_gate(logits, logits, prob, config, y, lang)

    def test_rejected_wrong_actions_still_lower_macro_f1(self):
        keys = list(range(8))
        gold = {i: i for i in keys}
        data = {i: {k: [i, .98, .96, True] for k in ('teacher', 'direct9', 'student')} for i in keys}
        data[0]['student'] = [5, .99, .97, False]
        report = summarize(keys, gold, data, 'student', True)
        self.assertEqual(report['accepted_risk'], 0)
        self.assertEqual(report['high_wrong'], 1)
        self.assertEqual(report['vs_teacher']['loss'], 1)
        self.assertAlmostEqual(report['macro_f1'], (6 + 2 / 3) / 8)


if __name__ == '__main__':
    unittest.main()
