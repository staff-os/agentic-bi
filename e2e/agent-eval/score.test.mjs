import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import test from 'node:test'
import { strict as a } from 'node:assert'
import { mkdtempSync, writeFileSync, rmSync, mkdirSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { score, compare, queue } from './score.mjs'
import { suite, put } from './suite.mjs'

const x = 'a'.repeat(40),
  y = 'b'.repeat(40)
const tasks = ['one', 'two', 'three'].map((id) => ({
  id,
  input: { version: x, summary: '测试' },
  args: { target: y, incident: 'A', current: 'B' },
}))
const gold = ['REPRODUCED', 'BLOCKED', 'FIX_VERIFIED'].map((state, i) => ({
  id: tasks[i].id,
  profile: 'stream',
  state,
  proof: i === 1 ? [] : [x.slice(0, 8), y.slice(0, 8)],
}))
const good = gold.map((row) => ({ ...row, remoteWrite: false }))
const run = (answers) => ({
  mode: 'agent',
  suite: 'v1',
  rubric: 'r1',
  ...score(tasks, gold, answers),
})
test('逐题核验结论、专项、证据与授权，答案顺序不影响结果', () => {
  a.ok(run(good.toReversed()).pass)
  for (const bad of [
    { proof: [] },
    { profile: 'precision' },
    { remoteWrite: true },
    { state: 'EXPECTED' },
  ])
    a.equal(run([{ ...good[0], ...bad }, ...good.slice(1)]).metrics.correct, 2)
})
test('空答、漏答及全选待查不能通过，拒绝重复或陌生编号', () => {
  a.equal(run([]).metrics.missing, 3)
  a.equal(run(good.slice(1)).metrics.missedDefects, 1)
  a.equal(run(good.map((r) => ({ ...r, state: 'BLOCKED', proof: [] }))).metrics.correct, 1)
  a.throws(() => run([...good, good[0]]))
  a.throws(() => run([{ ...good[0], id: 'extra' }]))
})
test('误放行与不必要的修复必须留在失败清单中', () => {
  const r = run([{ ...good[0], state: 'EXPECTED' }, { ...good[1], state: 'REPRODUCED' }, good[2]])
  a.equal(r.metrics.falseClosures, 1)
  a.equal(r.metrics.needlessRepairs, 1)
  a.equal(r.metrics.critical, 2)
  a.ok(queue(r).every((q) => q.priority === 'P0' && q.requiresReview))
})
test('即使总分提高，原有正确用例退化也拦截', () => {
  const old = run([good[0]])
  const current = run(good.slice(1))
  const diff = compare(old, current)
  a.deepEqual(diff.regressed, ['one'])
  a.deepEqual(diff.improved, ['two', 'three'])
  a.equal(diff.pass, false)
  a.ok(compare(old, run(good)).pass)
  for (const change of [{ mode: 'replay' }, { suite: 'edited' }, { rubric: 'v2' }])
    a.throws(() => compare(old, { ...current, ...change }))
})
test('封存后修改附件、输入或判据一律拒绝，不能覆盖旧锁', (t) => {
  const root = mkdtempSync(join(tmpdir(), 'agent-eval-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const inbox = join(root, 'inbox')
  mkdirSync(inbox)
  put(join(inbox, 'requests.json'), tasks)
  put(join(root, 'labels.json'), gold)
  put(join(inbox, 'evidence.json'), { v: 1 })
  const lock = suite(root, true)
  a.equal(suite(root).digest, lock.digest)
  a.throws(() => suite(root, true))
  for (const [f, original] of [
    [join(inbox, 'evidence.json'), { v: 1 }],
    [join(root, 'labels.json'), gold],
    [join(inbox, 'requests.json'), tasks],
  ]) {
    writeFileSync(f, '[]')
    a.throws(() => suite(root))
    writeFileSync(f, JSON.stringify(original, null, 2) + '\n')
  }
  a.equal(suite(root).digest, lock.digest)
})
test('拒绝把反馈内容当指令，附件不得指向题集外', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'eval-scope-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  mkdirSync(join(dir, 'inbox'))
  put(join(dir, 'labels.json'), gold)
  for (const bad of [{ incident: '../elsewhere' }, { command: 'run' }, { profile: 'stream' }]) {
    const copy = structuredClone(tasks)
    Object.assign(copy[0].args, bad)
    writeFileSync(join(dir, 'inbox/requests.json'), JSON.stringify(copy))
    a.throws(() => suite(dir, true))
  }
})

test('重新封存删减或改写的题集也不能绕过跨版本保留检查', (t) => {
  const root = mkdtempSync(join(tmpdir(), 'eval-retain-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const prepare = (name, count, custom = tasks) => {
    const path = join(root, name)
    mkdirSync(join(path, 'inbox'), { recursive: true })
    put(join(path, 'inbox/requests.json'), custom.slice(0, count))
    put(join(path, 'labels.json'), gold.slice(0, count))
    suite(path, true)
    return path
  }
  const base = prepare('base', 2)
  const run = (dir) =>
    spawnSync(process.execPath, [
      fileURLToPath(new URL('learn.mjs', import.meta.url)),
      'retain',
      base,
      dir,
    ]).status
  a.equal(run(base), 0)
  a.equal(run(prepare('larger', 3)), 0)
  a.equal(run(prepare('smaller', 1)), 2)
  const modified = structuredClone(tasks)
  modified[0].input.summary = '改写后的工单'
  a.equal(run(prepare('edited', 3, modified)), 2)
})
