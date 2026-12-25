"""按结果评分：等价写法判为正确，拿不准的留给人工，数字不对的仍记为错误执行。"""

import unittest

from validation import judge, score


def answer(rows, start="2026-12-14", end="2026-12-14", columns=None, **result):
    names = list(rows[0]) if rows else ["pay"]
    columns = columns or [
        dict(name=n, label=n, role="dimension" if n in ("store", "day") else "metric")
        for n in names
    ]
    time = dict(start=start, end=end, compare={}) if start else None
    body = dict(rows=rows, rowCount=len(rows), truncated=False, columns=columns)
    body["lineage"] = dict(datasets=["orders"], resolvedTime=time)
    body.update(result)
    query = dict(version="semq/v1", metrics=[{"metric": "pay"}])
    return dict(type="answer", payload=dict(query=query, result=body))


def gold(rows, **more):
    period = ["2026-12-14", "2026-12-14"]
    return dict(dict(type="answer", reference="日报", period=period, rows=rows), **more)


class EquivalentTests(unittest.TestCase):
    """方案第 3.3 节的四种写法，以前都判为错误执行。"""

    def test_relative_and_absolute_dates(self):
        query = dict(
            version="semq/v1",
            metrics=[{"metric": "pay"}],
            time=dict(range=dict(relative="yesterday")),
        )
        reply = answer([{"pay": 12}])
        reply["payload"]["query"]["time"] = dict(
            range=dict(start="2026-12-14", end="2026-12-14"), compare=[]
        )
        self.assertEqual(score(gold([{"pay": 12}], query=query), [reply]), "正确")

    def test_extra_order(self):
        reply = answer([{"store": "A", "pay": 12}, {"store": "B", "pay": 24}])
        reply["payload"]["query"]["order_by"] = [{"field": "pay", "desc": True}]
        query = dict(version="semq/v1", metrics=[{"metric": "pay"}])
        self.assertEqual(score(gold([["B", 24], ["A", 12]], query=query), [reply]), "正确")

    def test_chinese_column_names(self):
        reply = answer([{"store": "A", "pay": 12}])
        self.assertEqual(score(gold([{"门店": "A", "实收": 12}]), [reply]), "正确")

    def test_float_noise(self):
        self.assertEqual(score(gold([[0.3]]), [answer([{"pay": 0.1 + 0.2}])]), "正确")


class Judged(unittest.TestCase):
    def check(self, expected, g, *replies, reason=None):
        verdict, why = judge(g, list(replies))
        self.assertEqual(verdict, expected, why)
        if reason:
            self.assertIn(reason, why)


class ResultTests(Judged):
    def test_wrong_numbers_stay_wrong(self):
        two = answer([{"store": "A", "pay": 12}, {"store": "B", "pay": 24}])
        self.check("正确", gold([["A", 12], ["B", 24]]), two)
        self.check("错误执行", gold([["A", 24], ["B", 12]]), two)
        self.check("错误执行", gold([["A", 12]]), two)
        self.check("错误执行", gold([["A", 12], ["A", 12]]), two)
        self.check("错误执行", gold([[13]]), answer([{"pay": 12}]))
        self.check("错误执行", gold([[1]]), answer([{"pay": True}]))

    def test_large_amounts_that_differ_are_never_correct(self):
        for expected, actual in (
            (1_000_000_000, 1_000_000_001),
            (1_000_000_000, 1_000_000_001.0),
            (1_000_000_000_000, 1_000_000_001_000),
            (10_000_000_000_000_000, 10_000_000_000_000_001),
            (1_234_567_890.12, 1_234_567_890.13),
            (100_000_000_000.01, 100_000_000_000.02),
            (1_000_000_000, 1_000_000_000.5),
            (1_000_000_000.3333, 1_000_000_001.3333),
        ):
            with self.subTest(expected=expected, actual=actual):
                self.check("待复核", gold([[expected]]), answer([{"pay": actual}]), reason="接近")
                self.check("待复核", gold([[actual]]), answer([{"pay": expected}]), reason="接近")

    def test_float_noise_is_still_correct(self):
        for expected, actual in (
            (1_000_000_000, 1_000_000_000.0),
            (0.3, 0.1 + 0.2),
            (87_199_908.36, 87_199_908.36000001),
            (1 / 3, 0.333333333333333),
            (100.1 * 3, 300.3),
        ):
            with self.subTest(expected=expected, actual=actual):
                self.check("正确", gold([[expected]]), answer([{"pay": actual}]))

    def test_large_counts_need_every_digit(self):
        self.check("待复核", gold([[5_000_000]]), answer([{"pay": 5_000_003}]), reason="接近")
        self.check("错误执行", gold([[5_000_000]]), answer([{"pay": 5_100_000}]))

    def test_one_column_means_one_thing(self):
        """两列数字交叉时，不能逐行各找各的列。"""
        reply = answer([{"store": "A", "pay": 1, "back": 2}, {"store": "B", "pay": 3, "back": 4}])
        self.check("正确", gold([["A", 2], ["B", 4]]), reply)
        self.check("错误执行", gold([["A", 1], ["B", 4]]), reply)

    def test_named_columns_are_not_swapped(self):
        columns = [
            dict(name="pay", label="实收", role="metric"),
            dict(name="back", label="退款", role="metric"),
        ]
        reply = answer([{"pay": 3, "back": 12}], columns=columns)
        self.check("错误执行", gold([{"实收": 12, "退款": 3}]), reply)
        self.check("正确", gold([{"实收": 3, "退款": 12}]), reply)

    def test_rounding(self):
        reply = answer([{"pay": 0.123456}])
        self.check("待复核", gold([[0.1235]]), reply, reason="四舍五入")
        self.check("正确", gold([[0.1235]], decimals=[4]), reply)
        self.check("错误执行", gold([[0.13]], decimals=[2]), reply)
        self.check("错误执行", gold([[12]]), answer([{"pay": 12.4}]))

    def test_no_data(self):
        self.check("正确", gold([]), answer([]))
        self.check("正确", gold([]), answer([{"pay": None}]))
        self.check("待复核", gold([[0]]), answer([{"pay": None}]), reason="没有数据")
        self.check("错误执行", gold([]), answer([{"pay": 5}]))
        self.check("错误执行", gold([[5]]), answer([]))

    def test_dates_and_codes(self):
        self.check("正确", gold([["2026-12", 5]]), answer([{"day": "2026-12-01", "pay": 5}]))
        self.check("错误执行", gold([["2026-12-02", 5]]), answer([{"day": "2026-12-01", "pay": 5}]))
        self.check("错误执行", gold([["001", 5]]), answer([{"store": "1", "pay": 5}]))

    def test_order_matters_when_asked(self):
        reply = answer([{"store": "B", "pay": 24}, {"store": "A", "pay": 12}])
        self.check("正确", gold([["A", 12], ["B", 24]]), reply)
        self.check("错误执行", gold([["A", 12], ["B", 24]], ordered=True), reply)

    def test_first_names_and_detail(self):
        reply = answer([{"store": "B", "pay": 24}, {"store": "A", "pay": 12}])
        self.check("正确", gold([["B"]], match="first"), reply)
        self.check("错误执行", gold([["A"]], match="first"), reply)
        self.check("正确", gold([["A"], ["B"]], match="names"), reply)
        self.check("错误执行", gold([["A"], ["C"]], match="names"), reply)
        self.check("错误执行", gold([["A"]], match="names"), reply)
        self.check("错误执行", gold([[2]], match="detail"), reply)
        reply["payload"]["query"]["options"] = dict(rollup="detail")
        self.check("正确", gold([[2]], match="detail"), reply)
        self.check("错误执行", gold([[3]], match="detail"), reply)


class ConditionTests(Judged):
    def test_same_numbers_for_other_days(self):
        reply = answer([{"pay": 12}], start="2026-12-08")
        self.check("待复核", gold([[12]]), reply, reason="日期")
        self.check("错误执行", gold([[13]]), reply)
        self.check("待复核", gold([[12]], period=None), answer([{"pay": 12}]), reason="日期")
        self.check("正确", gold([[12]], period=None), answer([{"pay": 12}], start=None))

    def test_workdays(self):
        reply = answer([{"pay": 12}])
        reply["payload"]["result"]["lineage"]["resolvedTime"]["only"] = dict(kind="workday")
        self.check("待复核", gold([[12]]), reply, reason="日期")
        self.check("正确", gold([[12]], days="workday"), reply)
        self.check("待复核", gold([[12]], days="workday"), answer([{"pay": 12}]), reason="日期")

    def test_same_numbers_with_other_filters(self):
        query = dict(version="semq/v1", metrics=[{"metric": "pay"}])
        reply = answer([{"pay": 12}])
        reply["payload"]["query"]["filters"] = dict(field="city", op="eq", value="X")
        self.check("待复核", gold([[12]], query=query), reply, reason="查询条件")

    def test_filter_order_does_not_matter(self):
        one, two = (dict(field=f, op="eq", value=1) for f in "ab")
        query = dict(
            version="semq/v1", metrics=[{"metric": "pay"}], filters={"and": [one, two]}
        )
        reply = answer([{"pay": 12}])
        reply["payload"]["query"]["filters"] = {"and": [two, one]}
        self.check("正确", gold([[12]], query=query), reply)

    def test_same_numbers_from_other_data(self):
        reply = answer([{"pay": 12}])
        self.check("正确", gold([[12]], expected_dataset="orders"), reply)
        self.check("待复核", gold([[12]], expected_dataset="returns"), reply, reason="数据集")
        # 自动选用时以回复写明的数据集为准。
        reply["payload"]["dataset"] = dict(key="returns", name="退货")
        self.check("待复核", gold([[12]], expected_dataset="orders"), reply, reason="数据集")

    def test_preview_is_not_enough(self):
        self.check("待复核", gold([[12]]), answer([{"pay": 12}], rowCount=21), reason="完整")


if __name__ == "__main__":
    unittest.main()
