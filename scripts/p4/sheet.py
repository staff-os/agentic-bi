"""盲测出题用的 Excel：生成空白模板，或把填好的表转换为评测输入。业务方不接触 JSON。"""

import argparse
from datetime import date, datetime, time
from decimal import Decimal
from difflib import SequenceMatcher
import json
from pathlib import Path
import re
import sys

from openpyxl import Workbook, load_workbook
from openpyxl.styles import Alignment, Font, PatternFill
from openpyxl.utils import get_column_letter
from openpyxl.worksheet.datavalidation import DataValidation

from validation import normalize, require, validate_gold

TYPES = {
    "应回答": "answer",
    "应反问": "clarification",
    "应拒绝": "error",
    "范围外": "out_of_scope",
    "普通对话": "dialogue",
}
MATCHES = {"全部结果": "rows", "只看第一名": "first", "只看名单": "names", "明细条数": "detail"}
DAYS = {"全部日期": None, "工作日": "workday", "休息日": "offday", "节假日": "holiday"}
YES = {"是": True, "否": False}
NO_DATES = "无"
# 题目表每列的名称、宽度、可选值和说明。
COLUMNS = (
    ("编号", 9, None, "必填。英文、数字、下划线或短横线，不要写工单号或姓名"),
    ("部门", 12, None, "提问的部门，用来分组统计"),
    ("来源编号", 12, None, "必填。原始工单或记录的脱敏编号，一条记录只出一题"),
    ("同类编号", 12, None, "只换了地名、月份或数字的问法填同一个编号，每类只留一题。不填时单独算一类"),
    ("问题", 46, None, "必填。业务人员的原话，不要改写"),
    ("提问身份", 12, None, "必填。「数据集和身份」表里的名称"),
    ("指定数据集", 18, None, "提问时会先选定数据集才填，最多 3 个，用顿号分开。大部分题留空"),
    ("期望结果", 11, tuple(TYPES), "必填"),
    ("比较方式", 12, tuple(MATCHES), "期望结果是「应回答」时使用，不填按「全部结果」"),
    ("开始日期", 12, None, "「应回答」必填。与日期无关时填「无」"),
    ("结束日期", 12, None, "含当天。开始日期填「无」时留空"),
    ("日期类型", 11, tuple(DAYS), "只统计工作日等日期时选择，不填按「全部日期」"),
    ("应使用的数据集", 18, None, "知道应该用哪份数据时填写，用来检查系统选得对不对"),
    ("数值已四舍五入", 14, tuple(YES), "选「是」时，按答案里写出的小数位数比较"),
    ("按顺序比较", 11, tuple(YES), "问题要求排序时选「是」"),
    ("应有的选项", 20, None, "期望结果是「应反问」时，前三个选项中应出现哪一个"),
    ("不应有的选项", 20, None, "多个用顿号分开"),
    ("必要提示", 24, None, "回复中必须出现的文字，多个用顿号分开"),
    ("核对依据", 28, None, "必填。对应哪张报表、哪一行，不能引用智析的回答"),
)
ANSWERS = 8
QUESTIONS, RESULTS, NAMES, BATCH, GUIDE = "题目", "答案", "数据集和身份", "批次信息", "填写说明"
BATCH_ROWS = (
    ("数据快照", "snapshot", "只读副本或快照的编号"),
    ("数据日期", "as_of", "问题里的「昨天」「上周」按这一天推算"),
    ("题目来源", "source", "例如工单批次"),
    ("复核人", "reviewer", "复核小组的代号，不写姓名"),
    ("业务范围", "scope", "获准使用的范围"),
    ("管理员代号", "steward", "大写英文，与令牌环境变量一致"),
    ("模型代号", "model_id", "不使用大模型时填 rules"),
    ("真实业务数据", "business_data", "核实后才能填「是」"),
    ("已独立复核", "independently_reviewed", "复核人没有参与开发，并抽查过答案，才能填「是」"),
)
GUIDANCE = (
    "1. 在「题目」表中一行写一题。先从工单、群内提问和报表需求中摘录原话，不要自己编。",
    "2. 期望结果是「应回答」时，在「答案」表中用相同编号填写结果，一行对应结果中的一行。",
    "3. 答案从现有报表抄录或独立计算，不能用智析的回答。",
    "4. 金额写完整数字，不要写「1.2万」。比例写 12.3% 或 0.123。日期写 2026-12-14，月份写 2026-12。",
    "5. 答案的列名和列的顺序不影响评分，但同一题各行的列要一致。",
    "6. 应该没有数据的题，在「答案」表中写编号，第 1 列写「没有数据」。",
    "7. 「只看第一名」填一行；「只看名单」只填第 1 列；「明细条数」在第 1 列填条数。",
    "8. 不清楚应该反问还是回答时，请和复核人商量后再写，不要去试智析的反应。",
    "9. 「数据集和身份」「批次信息」由管理员填写。",
)
EMPTY = "没有数据"
UNIT = re.compile(r"[-+]?[\d,.]+\s*(?:百|千|万|亿|元|块|k|K|M)+")
NUMBER = re.compile(r"[-+]?(?:\d{1,3}(?:,\d{3})+|\d+)(\.\d+)?(%?)")


def template(path):
    book = Workbook()
    guide = book.active
    guide.title = GUIDE
    guide.column_dimensions["A"].width = 24
    guide.column_dimensions["B"].width = 96
    for line in GUIDANCE:
        guide.append([line])
    guide.append([])
    guide.append(["题目表的列", "怎么填"])
    guide.cell(guide.max_row, 1).font = guide.cell(guide.max_row, 2).font = Font(bold=True)
    for name, _, _, note in COLUMNS:
        guide.append([name, note])

    sheet = book.create_sheet(QUESTIONS)
    heading(sheet, [(name, width) for name, width, _, _ in COLUMNS])
    for i, (name, _, choices, _) in enumerate(COLUMNS, 1):
        if choices:
            rule = DataValidation(type="list", formula1='"' + ",".join(choices) + '"')
            rule.error = "请从下拉列表中选择"
            sheet.add_data_validation(rule)
            rule.add(f"{get_column_letter(i)}2:{get_column_letter(i)}2000")
    # 编号按文本保存，否则「001」会变成 1。
    texts = [i for i, c in enumerate(COLUMNS, 1) if c[0].endswith("编号")]
    as_text(sheet, texts, 600)

    sheet = book.create_sheet(RESULTS)
    heading(sheet, [("编号", 9)] + [(f"第{i}列", 16) for i in range(1, ANSWERS + 1)])
    as_text(sheet, [1], 3000)
    sheet = book.create_sheet(NAMES)
    heading(sheet, [("类型", 10), ("名称", 24), ("编号或代号", 24)])
    rule = DataValidation(type="list", formula1='"数据集,身份"')
    sheet.add_data_validation(rule)
    rule.add("A2:A500")
    sheet = book.create_sheet(BATCH)
    heading(sheet, [("项目", 16), ("内容", 28), ("说明", 60)])
    for name, key, note in BATCH_ROWS:
        value = {"model_id": "rules", "business_data": "否", "independently_reviewed": "否"}
        sheet.append([name, value.get(key), note])
    book.active = book.sheetnames.index(QUESTIONS)
    with path.open("xb") as out:
        book.save(out)


def heading(sheet, columns):
    sheet.append([name for name, _ in columns])
    for i, (_, width) in enumerate(columns, 1):
        cell = sheet.cell(1, i)
        cell.font = Font(bold=True)
        cell.fill = PatternFill("solid", fgColor="E7E7E7")
        cell.alignment = Alignment(vertical="center", wrap_text=True)
        sheet.column_dimensions[get_column_letter(i)].width = width
    sheet.freeze_panes = "A2"


def as_text(sheet, columns, rows):
    for row in range(2, rows + 2):
        for column in columns:
            sheet.cell(row, column).number_format = "@"


def shown(value):
    """单元格的文字。整数编号不带小数点。"""
    if value is None:
        return ""
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    if isinstance(value, (date, datetime)):
        return as_day(value)
    return str(value).strip()


def as_day(value):
    if isinstance(value, datetime):
        require(value.time() == time(0), "不支持带时刻的值")
        value = value.date()
    return value.isoformat()


def several(value):
    return [s.strip() for s in re.split(r"[、,，;；\n]", shown(value)) if s.strip()]


def places_of(cell):
    """数字格式显示的小数位数，没有固定位数时为空。"""
    fixed = re.fullmatch(r"[#,0]*0(?:\.(0+))?(%?)(?:_\)|_ |;.*)?", cell.number_format or "")
    return len(fixed[1] or "") + (2 if fixed[2] else 0) if fixed else None


def result_value(cell):
    """返回数值和写出的小数位数。文字中的千分位和百分号按数字处理，编号保留原样。"""
    value = cell.value
    if value is None:
        return None, None
    require(not isinstance(value, bool), "答案不能是 TRUE 或 FALSE")
    if isinstance(value, (date, datetime)):
        return as_day(value), None
    if isinstance(value, (int, float)):
        if isinstance(value, float) and value.is_integer():
            value = int(value)
        places = places_of(cell)
        if places is None:
            places = max(0, -Decimal(repr(value)).normalize().as_tuple().exponent)
        return value, places
    value = str(value).strip()
    require(not UNIT.fullmatch(value), "数字要写完整，不带「万」「元」等单位")
    number = NUMBER.fullmatch(value)
    # 「001」是编号，不是数字 1。
    if not number or cell.number_format == "@" or re.match(r"[-+]?0\d", value):
        return value, None
    places = len(number[1] or ".") - 1
    exact = Decimal(value.replace(",", "").rstrip("%"))
    if number[2]:
        exact, places = exact / 100, places + 2
    return int(exact) if exact == exact.to_integral_value() else float(exact), places


class Problems:
    def __init__(self):
        self.found = []

    def catch(self, sheet, row, work):
        try:
            return work()
        except ValueError as error:
            self.found.append(f"{sheet}第 {row} 行：{error}")
            return None


def rows_of(values, sheet, width):
    for cells in values[sheet].iter_rows(min_row=2, max_col=width):
        if any(shown(c.value) for c in cells):
            yield cells[0].row, cells


def check_headers(values):
    expected = {
        QUESTIONS: [c[0] for c in COLUMNS],
        RESULTS: ["编号"] + [f"第{i}列" for i in range(1, ANSWERS + 1)],
        NAMES: ["类型", "名称", "编号或代号"],
        BATCH: ["项目", "内容", "说明"],
    }
    for name, headers in expected.items():
        require(name in values.sheetnames, "缺少工作表「" + name + "」")
        first = next(values[name].iter_rows(max_row=1, max_col=len(headers), values_only=True), ())
        require([shown(v) for v in first] == headers, "「" + name + "」的表头被改动，请使用原模板")
    extra = values[RESULTS].iter_rows(min_row=2, min_col=ANSWERS + 2, values_only=True)
    require(
        not any(v is not None for row in extra for v in row), f"答案最多 {ANSWERS} 列，多出的列没有读取"
    )


def check_formulas(path, values):
    """公式没有算过时读不到结果，不能当作空白。"""
    formulas = load_workbook(path)
    for name in (QUESTIONS, RESULTS, NAMES, BATCH):
        for row in formulas[name].iter_rows(min_row=2):
            for cell in row:
                if cell.data_type == "f" and values[name][cell.coordinate].value is None:
                    raise ValueError(f"{name} {cell.coordinate} 的公式没有结果，请粘贴为数值")
        for cell in (c for row in values[name].iter_rows(min_row=2) for c in row):
            require(cell.data_type != "e", f"{name} {cell.coordinate} 是错误值")


def read_names(values, problems):
    names = {"数据集": {}, "身份": {}}

    def add(cells):
        kind, name, key = (shown(c.value) for c in cells)
        require(kind in names, "类型填「数据集」或「身份」")
        require(name and key, "名称和编号都要填")
        require(name not in names[kind], "名称重复")
        require(kind != "身份" or re.fullmatch("[A-Z][A-Z0-9_]*", key), "身份代号用大写英文")
        names[kind][name] = key

    for row, cells in rows_of(values, NAMES, 3):
        problems.catch(NAMES, row, lambda cells=cells: add(cells))
    return names


def read_results(values, problems):
    results = {}

    def add(cells):
        key = shown(cells[0].value)
        require(key, "缺少编号")
        found = [result_value(c) for c in cells[1:]]
        while found and found[-1][0] is None:
            found.pop()
        require(found, "没有填写结果，没有数据的题在第 1 列写「没有数据」")
        results.setdefault(key, []).append(found)

    for row, cells in rows_of(values, RESULTS, ANSWERS + 1):
        problems.catch(RESULTS, row, lambda cells=cells: add(cells))
    return results


def lookup(names, kind, name):
    require(name in names[kind], f"「{NAMES}」表里没有这个{kind}")
    return names[kind][name]


def choice(options, value, default, column):
    name = shown(value)
    require(not name or name in options, column + "请从下拉列表中选择")
    return options[name] if name else default


def answer_label(cell, results, names):
    """「应回答」的标注。"""
    start, end = shown(cell["开始日期"].value), shown(cell["结束日期"].value)
    require(start, f"缺少开始日期，与日期无关时填「{NO_DATES}」")
    require(start != NO_DATES or not end, "与日期无关时不填结束日期")
    require(start == NO_DATES or end, "缺少结束日期")
    require(results, "「答案」表里没有这个编号")
    gold = dict(
        match=choice(MATCHES, cell["比较方式"].value, "rows", "比较方式"),
        period=None if start == NO_DATES else [start, end],
    )
    empty = [r for r in results if r[0][0] == EMPTY]
    require(not empty or len(results) == 1, "写了「没有数据」就不要再写其他结果")
    # 末尾的空单元格会被省略，按最宽的一行补齐。
    width = 0 if empty else max(map(len, results))
    filled = [] if empty else [r + [(None, None)] * (width - len(r)) for r in results]
    gold["rows"] = [[value for value, _ in row] for row in filled]
    if choice(YES, cell["数值已四舍五入"].value, False, "数值已四舍五入") and filled:
        columns = [[p for _, p in column if p is not None] for column in zip(*filled)]
        gold["decimals"] = [max(c) if c else None for c in columns]
    if choice(YES, cell["按顺序比较"].value, False, "按顺序比较"):
        gold["ordered"] = True
    days = choice(DAYS, cell["日期类型"].value, None, "日期类型")
    if days:
        gold["days"] = days
    dataset = shown(cell["应使用的数据集"].value)
    if dataset:
        gold["expected_dataset"] = lookup(names, "数据集", dataset)
    return gold


def read_question(cells, results, names, seen):
    cell = {c[0]: value for c, value in zip(COLUMNS, cells)}
    key = shown(cell["编号"].value)
    require(re.fullmatch("[A-Za-z0-9_-]{1,64}", key), "编号只能用英文、数字、下划线或短横线")
    require(key not in seen, "编号重复")
    seen.add(key)
    for name in ("来源编号", "问题", "提问身份", "核对依据"):
        require(shown(cell[name].value), "缺少" + name)
    require(shown(cell["期望结果"].value), "缺少期望结果")
    kind = choice(TYPES, cell["期望结果"].value, None, "期望结果")
    case = dict(
        id=key,
        source_id=shown(cell["来源编号"].value),
        # 编号前加标记，避免与别人填写的同类编号相同。
        family=shown(cell["同类编号"].value) or "single-" + key,
        question=shown(cell["问题"].value),
        actor=lookup(names, "身份", shown(cell["提问身份"].value)),
        datasets=[lookup(names, "数据集", n) for n in several(cell["指定数据集"].value)],
    )
    require(len(case["datasets"]) <= 3, "指定数据集最多 3 个")
    if shown(cell["部门"].value):
        case["department"] = shown(cell["部门"].value)
    gold = dict(id=key, type=kind, reference=shown(cell["核对依据"].value))
    if kind == "answer":
        gold.update(answer_label(cell, results.get(key), names))
    else:
        require(key not in results, "只有「应回答」的题才在「答案」表里填写结果")
        hint = several(cell["必要提示"].value)
        if hint:
            gold["contains"] = hint
    if kind == "clarification":
        if shown(cell["应有的选项"].value):
            gold["target"] = shown(cell["应有的选项"].value)
        if several(cell["不应有的选项"].value):
            gold["forbidden"] = several(cell["不应有的选项"].value)
    elif kind == "error":
        gold["code"] = "PERMISSION_DENIED"
    validate_gold(gold)
    return case, gold


def read_batch(values, problems):
    context = {}
    keys = {name: key for name, key, _ in BATCH_ROWS}

    def add(cells):
        name, value = shown(cells[0].value), shown(cells[1].value)
        require(name in keys, "不认识的项目")
        require(value, "缺少" + name)
        flag = keys[name] in ("business_data", "independently_reviewed")
        context[keys[name]] = choice(YES, value, False, name) if flag else value

    for row, cells in rows_of(values, BATCH, 3):
        problems.catch(BATCH, row, lambda cells=cells: add(cells))
    return context


def alike(cases):
    """只换了数字或个别字的问法。是否同一类由复核人判断。"""
    plain = [(c["id"], re.sub(r"\d+", "", normalize(c["question"]))) for c in cases]
    for i, (key, question) in enumerate(plain):
        matcher = SequenceMatcher(b=question, autojunk=False)
        for other, text in plain[:i]:
            matcher.set_seq1(text)
            if matcher.quick_ratio() >= 0.85 and matcher.ratio() >= 0.85:
                yield other, key


def convert(path):
    values = load_workbook(path, data_only=True)
    check_headers(values)
    check_formulas(path, values)
    problems = Problems()
    names, results = read_names(values, problems), read_results(values, problems)
    context = read_batch(values, problems)
    pairs, seen = [], set()
    for row, cells in rows_of(values, QUESTIONS, len(COLUMNS)):
        pair = problems.catch(
            QUESTIONS, row, lambda cells=cells: read_question(cells, results, names, seen)
        )
        if pair:
            pairs.append(pair)
    for key in results.keys() - seen:
        problems.found.append(f"{RESULTS}：编号 {key} 在「{QUESTIONS}」表里没有")
    if problems.found:
        raise ValueError("\n".join(problems.found))
    require(pairs, "没有题目")
    return [c for c, _ in pairs], [g for _, g in pairs], context


def write(folder, cases, gold, context):
    folder.mkdir(parents=True, exist_ok=True)
    names = ("cases.jsonl", "gold.jsonl", "context.json", "excluded.txt", "manifest.json")
    require(not any((folder / n).exists() for n in names), "输出文件夹已有评测输入，禁止覆盖")

    def lines(rows):
        return "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows)

    files = {
        "cases.jsonl": lines(cases),
        "gold.jsonl": lines(gold),
        "context.json": json.dumps(context, ensure_ascii=False, indent=2) + "\n",
        "excluded.txt": "",
    }
    for name, content in files.items():
        with (folder / name).open("x", encoding="utf8", newline="\n") as out:
            out.write(content)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    blank = actions.add_parser("template", help="生成空白的出题模板")
    blank.add_argument("path", type=Path)
    fill = actions.add_parser("convert", help="检查填好的表，并转换为评测输入")
    fill.add_argument("path", type=Path)
    fill.add_argument("folder", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    target = (args.path if args.action == "template" else args.folder).resolve()
    require(not target.is_relative_to(root), "验收材料须放在仓库外")
    if args.action == "template":
        template(target)
        print("已生成模板", target.name)
        return
    cases, gold, context = convert(args.path)
    write(target, cases, gold, context)
    print("已转换", len(cases), "题")
    for first, second in alike(cases):
        print("问法相近，请复核是否同一类：", first, second)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, FileExistsError) as error:
        sys.exit(str(error))
