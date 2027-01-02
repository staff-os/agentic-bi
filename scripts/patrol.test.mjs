import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import test from 'node:test'
import { changedLines, classify, collectReviewed, group, record, scan, title, weeks } from './patrol.mjs'

const java = ['backend/bi-agent/src/main/java/A.java']

test('历史上的两类问题各归各类，同词不同义的不混入', () => {
  for (const text of ['Reject HAVING clauses that cannot be preserved in a metric',
    'Preserve unchanged filters when assembling structured follow-ups', 'fix(nlq): 单字条件不再被静默忽略'])
    assert.equal(classify(text, java), '转换时丢失语义', text)
  for (const text of ['fix(agent): read every value when drilling down a change', 'fix(evolution): 口径回放按全部行求和，不再只算前 20 行',
    'fix(metrics): 指标试算按维度拆分时比较全部取值，脱敏后同名的分别对比 (#50)'])
    assert.equal(classify(text, java), '部分数据当作全部', text)
  assert.equal(classify('Preserve images needed by other environments before pruning', ['scripts/deploy-test.mjs']), '交付工具')
  assert.equal(classify('Preserve the chart instance when changing node selection', ['frontend/src/a.tsx']), '未归类')
  // 产品修复通常同时改 e2e 用例，不能因此归到交付工具。
  assert.equal(classify('fix: 恢复入口', ['frontend/src/a.tsx', 'e2e/features/a.feature']), '未归类')
})

test('按出现次数排序，未归类始终保留并放在最后', () => {
  const comment = text => ({ title: text, paths: java })
  const groups = group([comment('Something new'), comment('Something else'), comment('Something more'), comment('Preserve A')], [comment('fix: 遗漏条件')])
  assert.deepEqual(groups.map(g => [g.id, g.comments.length, g.fixes.length]), [['转换时丢失语义', 1, 1], ['未归类', 3, 0]])
})

test('意见标题去掉徽标和标记', () => {
  assert.equal(title('**<sub><sub>![P1 Badge](https://x/y)</sub></sub>  Keep it**\n正文'), 'Keep it')
})

test('只统计改掉的产品代码行，且删去 -- 开头行不误判为新文件头', () => {
  const diff = ['--- a/backend/bi-agent/src/main/java/A.java', '+++ b/backend/bi-agent/src/main/java/A.java', '@@ -5,4 +5 @@', '-  int a = 1;', '-', '-  // 说明', '-  b();', '+  c();',
    '--- a/backend/bi-app/src/main/resources/db/migration/V1__init.sql', '+++ b/backend/bi-app/src/main/resources/db/migration/V1__init.sql', '@@ -2,2 +2,0 @@', '--- sql comment', '-select 1;',
    '--- a/scripts/sample.mjs', '+++ b/scripts/sample.mjs', '@@ -9 +9 @@', '--- flag line', '+const x = 1',
    '--- /dev/null', '+++ b/backend/bi-agent/src/main/java/B.java', '@@ -0,0 +1 @@', '+x',
    '--- a/docs/a.md', '+++ b/docs/a.md', '@@ -1 +1 @@', '--- 旧', '+新'].join('\n')
  assert.deepEqual(changedLines(diff), [
    { path: java[0], lines: [5, 8] },
    { path: 'backend/bi-app/src/main/resources/db/migration/V1__init.sql', lines: [2, 3] },
    { path: 'scripts/sample.mjs', lines: [9] },
  ])
})

test('私有方法的名称和内容都相同才算重复', () => {
  const file = (name, body) => ['class ' + name + ' {', '    private static String key(String a) {', '        ' + body, '        return a;', '    }', '}']
    .map((line, i) => `abc:backend/${name}.java:${i + 1}:${line}`).join('\n')
  const same = scan([file('A', 'check(a);'), file('B', 'check( a );'), file('C', 'other(a);')].join('\n'))
  assert.deepEqual([...same.copies.values()].map(paths => [...paths]), [['backend/A.java', 'backend/B.java']])
  assert.equal(same.lengths.get('backend/C.java'), 6)
})

test('以东八区周一零点分周', () => {
  const [last, now] = weeks(Date.parse('2027-01-03T23:59:00+08:00'), 2)
  assert.equal(now.from, Date.parse('2026-12-28T00:00:00+08:00'))
  assert.equal(last.to, now.from)
  assert.equal(weeks(Date.parse('2027-01-04T00:00:00+08:00'), 1)[0].from, now.to)
})

test('重跑更新已有周，不重复追加', () => {
  const text = '说明\n\n| 周 | 数 |\n| --- | --- |\n| 一 | 1 |\n\n结尾\n'
  assert.equal(record(text, ['| 一 | 2 |', '| 二 | 3 |']), '说明\n\n| 周 | 数 |\n| --- | --- |\n| 一 | 2 |\n| 二 | 3 |\n\n结尾\n')
})

test('首次审查通过率按 PR 完整审查历史判定，不受窗口起止截断', () => {
  const pass = { nodes: [{ commit: { status: { contexts: [{ context: 'bi-codex-review', state: 'SUCCESS' }] } } }] }
  const { reviewed, noted } = collectReviewed(
    [
      // 窗口之前收到过审查意见、本周期合并的 PR，仍应计为有意见（非首次通过）。
      { number: 10, commits: pass, reviewThreads: { pageInfo: { hasNextPage: false }, nodes: [{ comments: { nodes: [{ author: { login: 'chatgpt-codex-connector' } }] } }] } },
      // 全程无审查意见的 PR 才计为首次通过。
      { number: 11, commits: pass, reviewThreads: { pageInfo: { hasNextPage: false }, nodes: [{ comments: { nodes: [{ author: { login: 'staff-os' } }] } }] } },
      // 超过 100 条讨论且意见在后续页时，回退读取该 PR 全量审查评论。
      { number: 12, commits: pass, reviewThreads: { pageInfo: { hasNextPage: true }, nodes: [] } },
      // 未通过 bi-codex-review 的不计入分母。
      { number: 13, commits: { nodes: [] }, reviewThreads: { pageInfo: { hasNextPage: false }, nodes: [] } },
    ],
    number => (number === 12 ? ['staff-os', 'chatgpt-codex-connector[bot]'] : []),
  )
  assert.deepEqual([...reviewed], [10, 11, 12])
  assert.deepEqual([...noted], [10, 12])
})

test('在真实仓库中找出返工，格式化和久远的代码不算，取不到 GitHub 时明确标出', t => {
  const cwd = mkdtempSync(join(tmpdir(), 'patrol-'))
  t.after(() => rmSync(cwd, { recursive: true, force: true }))
  const file = 'backend/bi-x/src/main/java/A.java'
  const commit = (day, subject, lines) => {
    mkdirSync(dirname(join(cwd, file)), { recursive: true })
    writeFileSync(join(cwd, file), lines.join('\n') + '\n')
    const date = `2026-12-${day}T12:00:00+08:00`
    const env = { ...process.env, GIT_AUTHOR_DATE: date, GIT_COMMITTER_DATE: date }
    execFileSync('git', ['add', '-A'], { cwd })
    execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.test', '-c', 'commit.gpgsign=false', '-c', 'core.hooksPath=', 'commit', '-qm', subject], { cwd, env })
  }
  execFileSync('git', ['init', '-q', '-b', 'main'], { cwd })
  execFileSync('git', ['config', 'core.autocrlf', 'false'], { cwd })
  const old = ['old1();', 'old2();', 'old3();'], code = ['a1();', 'a2();', 'a3();']
  commit('01', 'feat: 很早的代码 (#1)', old)
  commit('20', 'feat: 新功能 (#2)', [...old, ...code])
  commit('21', 'style: 重新缩进 (#3)', [...old, ...code.map(line => '  ' + line.replace('()', '( )'))])
  commit('22', 'fix: 修正新功能 (#4)', [...old, 'b1();', 'b2();', 'b3();'])
  commit('23', 'fix: 修正很早的代码 (#5)', ['c1();', 'c2();', 'c3();', 'b1();', 'b2();', 'b3();'])
  // 指向回环地址，确保测试不访问真实 GitHub。
  const env = { ...process.env, GITHUB_REPOSITORY: 'a/b', GH_HOST: '127.0.0.1', GH_ENTERPRISE_TOKEN: 'x' }
  const script = fileURLToPath(new URL('patrol.mjs', import.meta.url))
  const result = spawnSync(process.execPath, [script, '--ref', 'main', '--until', '2026-12-24T00:00:00+08:00'], { cwd, env, encoding: 'utf8' })
  assert.equal(result.status, 2, result.stderr)
  assert.match(result.stdout, /没有取到：审查意见.*夜间任务/)
  const section = result.stdout.match(/## 合并后 7 天内被修复\n([\s\S]*?)\n## /)[1].trim()
  assert.equal(section, '- #2 feat: 新功能，由 #4（3 行） 修复')
  assert.match(result.stdout, /\| 2026-12-21 至 2026-12-27 \| 3 \| 0%（0） 未满 7 天 \| 未取得/)
  // 统计窗口内无任何合并时，不应误读 HEAD 导致崩溃。
  const empty = spawnSync(process.execPath, [script, '--ref', 'main', '--days', '1', '--weeks', '1', '--until', '2027-01-15T00:00:00+08:00'], { cwd, env, encoding: 'utf8' })
  assert.equal(empty.status, 2, empty.stderr)
  assert.match(empty.stdout, /合并 0 次/)
})
