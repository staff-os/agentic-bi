import unittest
from analytics import analyze


class AnalyticsTest(unittest.TestCase):
    def run_series(self, xs):
        return analyze(dict(values=xs, horizon=3, season=4))

    def test_trend(self):
        result = self.run_series(list(range(20)))
        self.assertEqual(result['method'], 'linear')
        self.assertEqual(result['forecast'][0]['value'], 20)
        self.assertLess(result['test']['pValue'], 0.05)

    def test_periodic(self):
        result = self.run_series([3, 2, 8, 4]*5)
        self.assertEqual(result['method'], 'seasonal')
        self.assertEqual([x['value'] for x in result['forecast']], [3, 2, 8])

    def test_flat_and_spike(self):
        self.assertEqual(self.run_series([10]*8)['test']['pValue'], 1)
        self.assertEqual(self.run_series([10]*8)['anomalies'], [])
        self.assertEqual(self.run_series([10]*7+[50])['anomalies'][0]['index'], 7)

    def test_calendar_peaks(self):
        xs = [100, 100, 100, 190] * 6
        self.assertEqual(self.run_series(xs)['anomalies'], [])
        xs[-1] = 20
        self.assertEqual(self.run_series(xs)['anomalies'][0]['index'], len(xs)-1)

    def test_contract(self):
        for xs in ([0]*7, [1]*181, [float('nan')]*10, [True]*8, ['a']*8):
            with self.assertRaises(ValueError):
                self.run_series(xs)
        with self.assertRaises(ValueError):
            analyze(dict(values=[1]*10, horizon=1, season=4, script=''))


if __name__ == '__main__':
    unittest.main()
