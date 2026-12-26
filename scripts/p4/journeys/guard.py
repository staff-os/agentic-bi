"""由评测方在隔离环境比对新增生产文本，报告只返回匿名位置和疑点类别。"""

from collections import Counter
from pathlib import Path
import re
import subprocess

from journeys.evidence import REPO, load, outside, verify
from validation import development_questions, normalize, read_lines, require


SCOPES = ("backend", "frontend/src", "config", "deploy")
SUFFIXES = {
    ".java",
    ".kt",
    ".properties",
    ".yaml",
    ".yml",
    ".xml",
    ".sql",
    ".md",
    ".txt",
    ".json",
    ".ts",
    ".tsx",
    ".js",
    ".mjs",
    ".py",
}


def candidates(path):
    p = Path(path)
    return (
        p.suffix.lower() in SUFFIXES
        and "test" not in p.parts
        and ".test." not in p.name
        and ".spec." not in p.name
    )


def git(*args):
    return subprocess.check_output(
        ["git", "-c", "core.quotepath=false", *args], cwd=REPO
    ).decode("utf8")


def additions(base):
    """接受完整提交号，忽略删除行和未改动内容，纳入新增未跟踪的源码。"""
    require(re.fullmatch("[a-f0-9]{40}", base), "需指定完整基线提交号")
    diff = git("diff", "--no-ext-diff", "--no-textconv", "-U0", base, "--", *SCOPES)
    changed = {}
    current = None
    for line in diff.splitlines():
        if line.startswith("diff --git "):
            current = None
        elif current is None and line.startswith("+++ b/"):
            current = line[6:]
        elif current and line.startswith("+") and candidates(current):
            changed.setdefault(current, []).append(line[1:])
    for name in git("ls-files", "-oz", "--exclude-standard", "--", *SCOPES).split("\0"):
        if name and candidates(name):
            path = REPO / name
            require(
                not path.is_symlink() and path.resolve().is_relative_to(REPO),
                "源码引用越界",
            )
            changed[name] = path.read_text(encoding="utf-8-sig").splitlines()
    return changed


def detect(lines, questions, terms):
    """仅用于筛查。命中需独立复核，不把罕见词清单或题目标记返回给开发程序。"""
    result = Counter()
    markers = re.compile(
        r"(?i)\b(?:cases\.jsonl|gold\.jsonl|families\.json|packDigest|smoke-report\.json)\b"
    )
    for line in lines:
        text = normalize(line)
        if any(q in text for q in questions):
            result["question"] += 1
        if any(t in text for t in terms):
            result["term"] += 1
        if markers.search(line):
            result["pack"] += 1
    return dict(result)


def audit(root, manifest, base):
    root = outside(root)
    verify(root, manifest)
    entries = read_lines(root / "input/cases.jsonl")
    questions = {normalize(c["question"]) for c in entries}
    require(questions and "" not in questions, "问句清单无效")
    overlap = questions.intersection(map(normalize, development_questions()))
    terms = set()
    if (root / "guard-terms.txt").exists():
        text = (root / "guard-terms.txt").read_text(encoding="utf-8-sig")
        terms = {normalize(t) for t in text.splitlines() if t.strip()}
        require(all(len(t) >= 3 for t in terms), "特有词过短")
    files = additions(base)
    findings = [
        dict(file=n, counts=counts)
        for n, name in enumerate(sorted(files), 1)
        if (counts := detect(files[name], questions, terms))
    ]
    verify(root, manifest)
    return dict(
        schema="GeneralizationScreen/v1",
        exercise=True,
        base=base,
        packDigest=load(manifest)["packDigest"],
        files=len(files),
        developmentOverlap=len(overlap),
        findings=findings,
        termsChecked=len(terms),
        reviewRequired=bool(overlap or findings),
    )
