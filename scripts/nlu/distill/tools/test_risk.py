"""独立复核只能减少建议，不能改变分类或放行原先拒绝的建议。"""
from pathlib import Path
import sys
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'reliability'))
import risk


class ReviewTest(TestCase):
    def setUp(self):
        self.policy = dict(logistic=dict(bias=12., coeff=[0.] * 4),
                           rules={'zh': [dict(limit=.94), dict(limit=.985)]})

    def decision(self, raw, action):
        original = raw.copy()
        with patch.object(risk, 'evidence', return_value=([0.] * 4, action)):
            accepted = risk.check('独立样例', 'zh', raw, {}, self.policy)[1]
        self.assertEqual(original, raw)
        return accepted

    def test_original_rejection_is_final(self):
        self.assertFalse(self.decision([5, .999, .99, False], 1.))

    def test_disagreement_blocks_both_directions(self):
        self.assertFalse(self.decision([5, .999, .99, True], .649))
        self.assertTrue(self.decision([5, .999, .99, True], .65))
        self.assertTrue(self.decision([2, .999, .99, True], .70))
        self.assertFalse(self.decision([2, .999, .99, True], .701))

    def test_insufficient_support_closes_group(self):
        rows = [SimpleNamespace(text='独立样例', label=5, lang='zh')] * 15
        with patch.object(risk, 'confidence', return_value=(1., True)):
            self.policy['rules'] = risk.calibrate(rows, [[5, .999, .99, True]] * 15, {}, {})
        self.assertFalse(self.decision([5, .999, .99, True], 1.))

    def test_danger_blocks_even_large_group(self):
        rows = [SimpleNamespace(text='独立样例', label=5 if i else 0, lang='zh') for i in range(100)]
        with patch.object(risk, 'confidence', return_value=(1., True)):
            rules = risk.calibrate(rows, [[5, .999, .99, True]] * 100, {}, {})
        self.assertEqual(1., rules['zh'][1]['limit'])
