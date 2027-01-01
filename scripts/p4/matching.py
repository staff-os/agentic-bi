"""比较标注结果与系统结果。列名和顺序可以不同，每列标注须始终对应系统结果的同一列。"""

from decimal import ROUND_HALF_EVEN, ROUND_HALF_UP, Decimal, InvalidOperation
import math
import re
import unicodedata

KINDS = ("rows", "first", "names", "detail")
# 只抵消浮点误差，两个数都不超过两位小数时不使用。差一单、差一分钱都要能看出来。
EXACT = 1e-12
NEAR = 1e-6
# 四舍五入造成的差别不会超过这个比例。
ROUNDED = 5e-3


def number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def text(value):
    """编号、名称和日期的统一写法。"""
    if value is None:
        return None
    if isinstance(value, bool):
        return str(value).lower()
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    shown = unicodedata.normalize("NFKC", str(value)).strip()
    if re.fullmatch(r"\d{4}-\d{2}", shown):
        return shown + "-01"
    midnight = re.fullmatch(r"(\d{4}-\d{2}-\d{2})[T ]00:00(:00(\.0+)?)?Z?", shown)
    return midnight.group(1) if midnight else shown


def rounds_to(expected, actual, places):
    step = Decimal(1).scaleb(-places)
    want = Decimal(repr(expected)).quantize(step, ROUND_HALF_UP)
    return any(
        Decimal(repr(actual)).quantize(step, how) == want for how in (ROUND_HALF_UP, ROUND_HALF_EVEN)
    )


def written_places(value):
    return max(0, -Decimal(repr(value)).normalize().as_tuple().exponent)


def same_number(expected, actual):
    if expected == actual:
        return True
    # 件数和金额都能写准确，不相等就是不同的数。
    if written_places(expected) <= 2 and written_places(actual) <= 2:
        return False
    return math.isclose(expected, actual, rel_tol=EXACT, abs_tol=1e-12)


def cell(expected, actual, places=None):
    """相同时返回空文本，需要人工判断时返回原因，不同时返回 None。"""
    if expected is None or actual is None:
        if expected is None and actual is None:
            return ""
        other = actual if expected is None else expected
        return "没有数据与 0 需人工区分" if number(other) and other == 0 else None
    if number(expected) and number(actual):
        if same_number(expected, actual):
            return ""
        if places is not None:
            return "" if rounds_to(expected, actual, places) else None
        if math.isclose(expected, actual, rel_tol=NEAR):
            return "数值非常接近但不相等"
        if math.isclose(expected, actual, rel_tol=ROUNDED) and rounds_to(
            expected, actual, written_places(expected)
        ):
            return "可能是标注做了四舍五入"
        return None
    if isinstance(expected, bool) or isinstance(actual, bool):
        return "" if expected is actual else None
    if text(expected) == text(actual):
        return ""
    if number(expected):
        try:
            return "编号的写法不同" if Decimal(text(actual)) == Decimal(repr(expected)) else None
        except InvalidOperation:
            return None
    return None


def table(rows):
    """标注行可以写成对象或列表。返回列名（没有时为 None）和各行的值。"""
    if rows and isinstance(rows[0], dict):
        names = list(rows[0])
        return names, [[r.get(n) for n in names] for r in rows]
    return None, rows


class Grid:
    def __init__(self, result):
        rows = result.get("rows") or []
        columns = result.get("columns") or [dict(name=n) for n in (rows[0] if rows else {})]
        self.columns = [c for c in columns if not rows or c["name"] in rows[0]]
        self.rows = [[r.get(c["name"]) for c in self.columns] for r in rows]

    def named(self, name):
        return [
            i
            for i, c in enumerate(self.columns)
            if text(name) in (text(c["name"]), text(c.get("label")))
        ]


def pair_up(expected, actual, chosen, places, ordered, strict):
    """按已选的列逐行配对，返回需要人工判断的原因，配不上时返回 None。"""
    width = len(chosen)

    def compare(want, have):
        notes = set()
        for i in range(width):
            note = cell(want[i], have[chosen[i]], places[i])
            if note is None or (strict and note):
                return None
            notes.add(note)
        return notes

    found = set()
    if ordered:
        for want, have in zip(expected, actual):
            notes = compare(want, have)
            if notes is None:
                return None
            found |= notes
        return found - {""}
    # 文本列必须完全相同，先按它分组，行数多时也不必两两比较。
    keys = [i for i in range(width) if all(isinstance(r[i], str) for r in expected)]
    groups = {}
    for have in actual:
        groups.setdefault(tuple(text(have[chosen[i]]) for i in keys), []).append(have)
    for want in expected:
        left = groups.get(tuple(text(want[i]) for i in keys), [])
        for n, have in enumerate(left):
            notes = compare(want, have)
            if notes is not None:
                found |= notes
                del left[n]
                break
        else:
            return None
    return found - {""}


def tie_column(gold, expected):
    """只从封存的参考查询识别唯一的聚合排序键。复杂表达式和多重排序仍逐行检查。"""
    sql = gold.get("sql")
    if not isinstance(sql, str) or gold.get("sort") or (gold.get("query") or {}).get("order_by"):
        return None
    # 仅列表行按 SELECT 位置对应。去掉字符串常量后拒绝注释、子查询和多语句。
    if isinstance(gold["rows"][0], dict):
        return None
    sql = re.sub(r"'(?:''|[^'])*'", "?", sql.strip().removesuffix(";")).lower()
    if re.search(r"""['";]|--|/\*|\b(union|intersect|except)\b""", sql):
        return None
    if len(re.findall(r"\bselect\b|\border\s+by\b", sql)) != 2:
        return None
    field = r"[a-z_]\w*(?:\.[a-z_]\w*)?"
    aggregate = rf"(?:count|sum|avg|min|max)\s*\(\s*(?:\*|{field})\s*\)"
    match = re.fullmatch(
        rf"select\s+(.+?)\s+from\s+.+?\border\s+by\s+({aggregate})"
        r"(?:\s+(asc|desc))?(?:\s+limit\s+\d+)?", sql, re.S,
    )
    if not match:
        return None
    expressions = [value.strip() for value in match[1].split(",")]
    if len(expressions) != len(expected[0]) or any(
        not re.fullmatch(rf"{field}|{aggregate}", value) for value in expressions
    ):
        return None
    keys = [i for i, expr in enumerate(expressions) if expr.replace(" ", "") == match[2].replace(" ", "")]
    if len(keys) != 1:
        return None
    key = keys[0]
    values = [row[key] for row in expected]
    if not all(number(v) and math.isfinite(v) for v in values):
        return None
    return key if values == sorted(values, reverse=match[3] == "desc") else None


def ranked_pairs(expected, actual, chosen, places, strict, key):
    """按金标划定连续等值段。只在同段内一对一匹配，所有段共用同一列映射。"""
    start, notes = 0, set()
    while start < len(expected):
        end = start + 1
        value = expected[start][key]
        while end < len(expected) and expected[end][key] == value:
            end += 1
        # 搜索列映射时排序列可能尚未选中，选中后必须核对原始值，不能靠舍入制造并列。
        tied = end > start + 1 and (key >= len(chosen) or all(
            number(row[chosen[key]]) and row[chosen[key]] == value for row in actual[start:end]
        ))
        found = pair_up(expected[start:end], actual[start:end], chosen, places, not tied, strict)
        if found is None:
            return None
        notes |= found
        start = end
    return notes


def align(names, expected, grid, places, ordered, key=None):
    """找出每列标注对应的结果列。先要求完全相同，再接受需要人工判断的差别。"""
    if len(expected) != len(grid.rows):
        return None
    width = len(expected[0])
    allowed = [
        (names and grid.named(names[i])) or range(len(grid.columns)) for i in range(width)
    ]

    def search(chosen, strict):
        notes = set()
        if chosen:
            if key is None:
                notes = pair_up(expected, grid.rows, chosen, places, ordered, strict)
            else:
                notes = ranked_pairs(expected, grid.rows, chosen, places, strict, key)
            if notes is None:
                return None
        if len(chosen) == width:
            return notes
        for i in allowed[len(chosen)]:
            if i not in chosen:
                done = search(chosen + [i], strict)
                if done is not None:
                    return done
        return None

    exact = search([], True)
    return exact if exact is not None else search([], False)


def match_rows(gold, result):
    names, expected = table(gold["rows"])
    grid = Grid(result)
    if not expected:
        # 只有合计时，没有数据也会返回一行空值。
        blank = len(grid.rows) == 1 and all(v is None for v in grid.rows[0])
        return set() if not grid.rows or blank else None
    places = gold.get("decimals") or [None] * len(expected[0])
    kind = gold.get("match", "rows")
    if kind == "first":
        grid.rows = grid.rows[:1]
    if not grid.rows:
        nothing = len(expected) == 1 and all(v is None or v == 0 for v in expected[0])
        return {"没有数据与 0 需人工区分"} if nothing else None
    ordered = gold.get("ordered") is True or bool((gold.get("query") or {}).get("order_by"))
    if gold.get("result_contract"):
        # 合同里的列已核对唯一名称或标签，匹配失败时不能寻找其他碰巧同值的列。
        chosen = [grid.named(name)[0] for name in names]
        if len(expected) != len(grid.rows):
            return None
        for i, column in enumerate(chosen):
            kind = gold["result_contract"]["columns"][names[i]]["role"]
            if kind in ("metric", "derived", "compare"):
                if any(v is not None and not number(v) for v in (row[column] for row in grid.rows)):
                    return None
        return pair_up(expected, grid.rows, chosen, places, ordered, True)
    key = tie_column(gold, expected) if ordered else None
    return align(names, expected, grid, places, ordered, key)


def match_names(gold, result):
    wanted = {text(r[0]) for r in table(gold["rows"])[1]}
    grid = Grid(result)
    if len(grid.rows) != len(wanted):
        return None
    for i, column in enumerate(grid.columns):
        if column.get("role") in ("metric", "compare", "derived"):
            continue
        if {text(r[i]) for r in grid.rows} == wanted:
            return set()
    return None


def match_detail(gold, payload):
    detail = (payload["query"].get("options") or {}).get("rollup") == "detail"
    return set() if detail and payload["result"]["rowCount"] == gold["rows"][0][0] else None


def match(gold, payload):
    """返回需要人工判断的原因集合，空集合表示一致，None 表示结果不同。"""
    kind = gold.get("match", "rows")
    if kind == "detail":
        return match_detail(gold, payload)
    if kind == "names":
        return match_names(gold, payload["result"])
    return match_rows(gold, payload["result"])


def match_total(expected, actual):
    if expected is None:
        return set()
    if not isinstance(actual, dict):
        return None
    names, rows = table([expected if isinstance(expected, (dict, list)) else [expected]])
    grid = Grid(dict(rows=[actual]))
    return align(names, rows, grid, [None] * len(rows[0]), False)
