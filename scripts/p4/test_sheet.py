"""出题表的检查与转换。用生成的模板填写，保证模板与转换一致。"""

from datetime import datetime
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from openpyxl import load_workbook

from sheet import ANSWERS, BATCH, COLUMNS, NAMES, QUESTIONS, RESULTS, alike, convert, template, write
from validation import load_pack

HEADERS = [c[0] for c in COLUMNS]
QUESTION = {
    "编号": "Q001",
    "部门": "财务",
    "来源编号": "R001",
    "问题": "昨天各分店实收多少",
    "提问身份": "财务专员",
    "期望结果": "应回答",
    "开始日期": "2026-12-14",
    "结束日期": datetime(2026, 12, 14),
    "核对依据": "分店日报",
}


class SheetTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.path = self.folder / "questions.xlsx"
        template(self.path)
        self.book = load_workbook(self.path)
        for row in (("数据集", "订单", "orders"), ("数据集", "退货", "returns")):
            self.book[NAMES].append(row)
        self.book[NAMES].append(("身份", "财务专员", "FINANCE"))
        for row in self.book[BATCH].iter_rows(min_row=2):
            row[1].value = row[1].value or "ADMIN"

    def add(self, *results, **changes):
        sheet = self.book[QUESTIONS]
        row = next(n for n in range(2, 99) if sheet.cell(n, 1).value is None)
        for name, value in dict(QUESTION, **changes).items():
            sheet.cell(row, HEADERS.index(name) + 1).value = value
        answers = self.book[RESULTS]
        line = next(n for n in range(2, 99) if answers.cell(n, 1).value is None)
        for i, values in enumerate(results):
            for j, value in enumerate([changes.get("编号", "Q001"), *values], 1):
                answers.cell(line + i, j).value = value

    def convert(self):
        self.book.save(self.path)
        return convert(self.path)

    def refuses(self, *words):
        with self.assertRaises(ValueError) as caught:
            self.convert()
        for word in words:
            self.assertIn(word, str(caught.exception))

    def test_answers(self):
        self.add(["城东店", "12,034.50"], ["城西店", 8000.0])
        cases, gold, context = self.convert()
        self.assertEqual(cases[0]["actor"], "FINANCE")
        self.assertEqual(cases[0]["datasets"], [])
        self.assertEqual(cases[0]["department"], "财务")
        self.assertEqual(gold[0]["period"], ["2026-12-14", "2026-12-14"])
        self.assertEqual(gold[0]["rows"], [["城东店", 12034.5], ["城西店", 8000]])
        self.assertNotIn("decimals", gold[0])
        self.assertIs(context["business_data"], False)

    def test_the_result_can_be_frozen(self):
        self.add(["城东店", 1])
        self.add(
            编号="Q002", 来源编号="R002", 问题="卖得怎么样", 期望结果="应反问", 应有的选项="订单"
        )
        target = self.folder / "pack"
        write(target, *self.convert())
        cases, answers, _ = load_pack(target, smoke=True)
        self.assertEqual(set(cases), {"Q001", "Q002"})
        self.assertEqual(answers["Q002"]["target"], "订单")
        with self.assertRaisesRegex(ValueError, "覆盖"):
            write(target, *self.convert())
        asked = (target / "cases.jsonl").read_text(encoding="utf8")
        self.assertNotIn("城东店", asked)
        self.assertNotIn("reference", json.loads(asked.splitlines()[0]))

    def test_rounded_places(self):
        self.add(["城东店", "12.50", "12.3%"], ["城西店", 8.0, 0.1], 数值已四舍五入="是")
        cell = self.book[RESULTS].cell(3, 4)
        cell.number_format = "0.00%"
        self.assertEqual(self.convert()[1][0]["decimals"], [None, 2, 4])
        self.assertEqual(self.convert()[1][0]["rows"][0], ["城东店", 12.5, 0.123])

    def test_codes_stay_text(self):
        self.add(["001", 5])
        self.assertEqual(self.convert()[1][0]["rows"], [["001", 5]])

    def test_options(self):
        self.add(
            ["城东店"],
            比较方式="只看第一名",
            日期类型="工作日",
            按顺序比较="是",
            指定数据集="订单、退货",
            应使用的数据集="订单",
        )
        cases, gold, _ = self.convert()
        self.assertEqual(cases[0]["datasets"], ["orders", "returns"])
        self.assertEqual(
            {k: gold[0][k] for k in ("match", "days", "ordered", "expected_dataset")},
            dict(match="first", days="workday", ordered=True, expected_dataset="orders"),
        )

    def test_no_data_and_no_dates(self):
        self.add(["没有数据"], 开始日期="无", 结束日期=None)
        gold = self.convert()[1][0]
        self.assertEqual((gold["rows"], gold["period"]), ([], None))

    def test_trailing_blanks_are_part_of_the_row(self):
        self.add(["城东店", 5], ["城西店"])
        self.assertEqual(self.convert()[1][0]["rows"], [["城东店", 5], ["城西店", None]])

    def test_all_problems_are_listed_with_their_rows(self):
        self.add(["1.2万"])
        self.add(编号="Q001", 来源编号="R002")
        self.add([1], 编号="Q003", 提问身份="店长")
        self.add([1], 编号="Q004", 开始日期=None)
        self.add(编号="Q005", 期望结果="应反问")
        self.refuses(
            "答案第 2 行：数字要写完整",
            "题目第 3 行：编号重复",
            "题目第 4 行：「数据集和身份」表里没有这个身份",
            "题目第 5 行：缺少开始日期",
            "题目第 6 行：澄清需要",
        )

    def test_answers_without_a_question(self):
        self.add([1])
        self.book[RESULTS].append(["Q9", 1])
        self.refuses("编号 Q9")

    def test_wrong_choices(self):
        self.add([1], 比较方式="差不多")
        self.refuses("比较方式请从下拉列表中选择")

    def test_formulas_need_a_result(self):
        self.add(["=1+1"])
        self.refuses("公式没有结果")

    def test_changed_headers(self):
        self.book[QUESTIONS].insert_cols(3)
        self.refuses("表头被改动")

    def test_too_many_columns(self):
        self.add([1] * (ANSWERS + 1))
        self.refuses("最多")

    def test_similar_questions(self):
        cases = [
            dict(id=str(i), question=q)
            for i, q in enumerate(("11月各分店实收多少", "12月各分店实收多少", "上周谁的退货最多"))
        ]
        self.assertEqual(list(alike(cases)), [("0", "1")])


if __name__ == "__main__":
    unittest.main()
