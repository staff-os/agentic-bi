import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, rmSync, writeFileSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { decide, diagnose } from './diagnose.mjs'
import { git, hash, repo, profiles, observation } from './evidence.mjs'

const target = git('rev-parse', 'HEAD').trim()
const failed = { version: 'a', source: 'x', status: 'FAIL', layer: 'demo', probe: 'p' }
const passed = { ...failed, version: 'b', source: 'y', status: 'PASS' }
function temp(t) {
  const dir = mkdtempSync(join(tmpdir(), 'triage-test-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  return dir
}
function write(path, v) {
  writeFileSync(path, JSON.stringify(v))
}
test('同一路径区分修复、退化、部署差异与未复现', () => {
  assert.equal(decide(failed, passed), 'FIX_VERIFIED')
  assert.equal(decide(passed, failed), 'REGRESSION')
  assert.equal(decide(failed, failed), 'REPRODUCED')
  assert.equal(decide(passed, passed), 'NOT_REPRODUCED')
  assert.equal(decide(failed, passed, failed), 'RELEASE_GAP')
  assert.equal(decide(failed, passed, passed), 'FIX_VERIFIED')
  assert.equal(decide(failed, { ...passed, siblings: { ranking: 'limit_as_total' } }), 'BLOCKED')
})
test('不能使用不同探针、相同产物或相同源码证明修复', () => {
  for (const patch of [
    { source: 'x' },
    { version: 'a' },
    { probe: 'bad' },
    { layer: 'staffos' },
    { artifacts: { index: 'same' } },
  ])
    assert.throws(() =>
      decide(
        { ...failed, artifacts: { index: 'same' } },
        { ...passed, artifacts: { index: 'new' }, ...patch },
      ),
    )
})
test('专项匹配和地图兜底，反馈不能指定执行内容', () => {
  for (const [summary, k] of [
    ['百分比精度不对', 'precision'],
    ['排名摘要有误', 'ranking'],
    ['切换模型后收不到回复', 'stream'],
    ['选过期末库存又问', 'choice'],
    ['运行诊断入口', 'roles'],
  ]) {
    const d = diagnose({ summary, command: '任意指令' }, { target })
    assert.equal(d.profile, k)
    assert.equal(d.state, 'INVESTIGATE')
    assert.ok(d.routes.find((r) => r.area === profiles[k].area))
    assert.equal(JSON.stringify(d).includes('任意指令'), false)
  }
  assert.equal(diagnose({ summary: '上传Excel遇到问题' }).routes[0].area, 'upload')
  assert.equal(diagnose({ summary: '重复澄清和切换模型后收不到回复' }).state, 'NEED_SCOPE')
  assert.equal(
    diagnose({ summary: '切换模型后收不到回复' }, { profile: 'precision', target }).state,
    'NEED_SCOPE',
  )
})
test('正常现象不能为不相关故障背书', () => {
  for (const summary of [
    '诊断记录立刻能查到，但失败原因字段始终为空',
    '旧连接正常，新建会话后每次扣费两次',
    '百分比精度正确，但用户导出 CSV 后出现乱码',
  ]) {
    assert.equal(
      diagnose({ summary, layer: 'backend' }, { target, preflight: true }).state,
      'NEED_SCOPE',
    )
  }
})

test('比较期、门户和真实身份不能用不匹配的记录放行', () => {
  const args = { target, incident: 'none', current: 'none' }
  const mismatch = { summary: '选了期末库存后重复澄清', layer: 'staffos', intent: 'comparison' }
  assert.equal(diagnose(mismatch, args).state, 'BLOCKED')
  assert.equal(diagnose({ ...mismatch, layer: 'demo' }, args).state, 'NEED_SCOPE')
  assert.equal(
    diagnose({ summary: '管理员看不到运行诊断', role: 'analyst', layer: 'staffos' }, args).state,
    'NEED_SCOPE',
  )
})
test('同版真实分析师被拒绝是权限反例，拒绝错角色、过期或错误接口状态', (t) => {
  const dir = temp(t),
    site = join(dir, 'site.json'),
    path = join(dir, 'report.json')
  const data = {
    version: target,
    confirmed: target,
    index: 'a'.repeat(64),
    jar: 'b'.repeat(64),
    asset: 'index-test.js',
    captured: Date.now(),
  }
  const time = new Date().toISOString()
  const evidence = {
    role: 'analyst',
    version: target,
    asset: data.asset,
    layer: 'staffos',
    visible: false,
    api: 403,
    started: time,
    finished: time,
    identityConfirmed: true,
    withoutToken: true,
    stage: 'complete',
    status: 'PASS',
  }
  const input = {
    summary: '分析师为什么看不到运行诊断',
    role: 'analyst',
    intent: 'entry-hidden',
    layer: 'staffos',
    version: target,
  }
  const run = () => diagnose(input, { target, site, analyst: dir }).state
  write(site, data)
  write(path, evidence)
  assert.equal(run(), 'EXPECTED')
  for (const override of [
    { role: 'admin' },
    { asset: 'index-bad.js' },
    { api: 200 },
    { visible: true },
    { withoutToken: false },
    { identityConfirmed: false },
  ]) {
    write(path, { ...evidence, ...override })
    assert.equal(run(), 'BLOCKED')
  }
  write(path, evidence)
  write(site, { ...data, captured: 0 })
  assert.equal(run(), 'BLOCKED')
})
test('缺失证据或无关错误不能通过摘要检查', (t) => {
  const dir = temp(t)
  assert.throws(() => observation(dir, 'precision'))
  write(join(dir, 'run.json'), { version: target, files: { precision: 'fake' } })
  write(join(dir, 'precision.json'), {})
  assert.throws(() => observation(dir, 'precision'), /摘要/)
})
function backendRecord(key, signal = 'pass', exit = 0) {
  const p = profiles[key]
  const src = readFileSync(
    join(repo, 'backend', p.module, 'src/test/java', p.test.replaceAll('.', '/') + '.java'),
    'utf8',
  ).replaceAll('\r\n', '\n')
  const method = (name) => {
    const start = src.indexOf('    void ' + name + '(')
    return {
      name,
      signal: 'pass',
      digest: hash(src.slice(start, src.indexOf('\n    }', start) + 6)),
    }
  }
  return {
    suite: key,
    layer: 'backend',
    exit,
    xml: hash(p.test),
    source: hash(git('show', target + ':' + p.source)),
    finished: Date.now(),
    method: { ...method(p.method), signal },
    control: method(p.control),
    siblings: Object.fromEntries(
      [key, ...p.related].map((id) => [id, id === key ? signal : 'pass']),
    ),
  }
}

test('同轮跨类验证按整个清单核对退出码，保留各类独立判断', (t) => {
  const dir = temp(t)
  const files = {}
  function put(row) {
    const raw = JSON.stringify(row)
    writeFileSync(join(dir, row.suite + '.json'), raw)
    files[row.suite] = hash(raw)
    write(join(dir, 'run.json'), { version: target, exit: 1, files })
  }
  put(backendRecord('dispatch', 'pass', 1))
  assert.throws(() => observation(dir, 'dispatch'))
  put(backendRecord('projection', 'missing_initial_record', 1))
  assert.equal(observation(dir, 'dispatch').status, 'PASS')
  assert.equal(observation(dir, 'projection').status, 'FAIL')
  put(backendRecord('projection', 'pass', 1))
  assert.throws(() => observation(dir, 'dispatch'))
  put(backendRecord('projection', 'unclassified', 1))
  assert.throws(() => observation(dir, 'dispatch'))
  put(backendRecord('projection', 'missing_initial_record', 1))
  writeFileSync(join(dir, 'projection.json'), '{}')
  assert.throws(() => observation(dir, 'dispatch'), /摘要/)
})

test('源文件、回归方法和反例必须与当前登记一致', (t) => {
  const dir = temp(t)
  const e = backendRecord('precision')
  const run = (override) => {
    const raw = JSON.stringify({ ...e, ...override })
    writeFileSync(join(dir, 'precision.json'), raw)
    const other = JSON.stringify(backendRecord('ranking'))
    writeFileSync(join(dir, 'ranking.json'), other)
    write(join(dir, 'run.json'), {
      version: target,
      files: { precision: hash(raw), ranking: hash(other) },
      exit: 0,
    })
    return observation(dir, 'precision')
  }
  assert.equal(run({}).status, 'PASS')
  for (const change of [
    { source: 'other' },
    { method: { ...e.method, digest: 'other' } },
    { control: { ...e.control, signal: 'skipped' } },
    { siblings: { precision: 'pass' } },
    { siblings: { precision: 'pass', ranking: 'unclassified' } },
  ])
    assert.throws(() => run(change))
})
test('未授权隔离运行时不启动服务且不覆盖旧目录', (t) => {
  const dir = temp(t),
    out = join(dir, 'out')
  const args = [join(repo, 'e2e/triage/exercise.mjs'), target, out, 'answer']
  const run = () =>
    spawnSync(process.execPath, args, { env: { ...process.env, BI_ISOLATED_TEST: '' } }).status
  assert.equal(run(), 2)
  const path = join(out, 'report.json'),
    bytes = readFileSync(path)
  assert.equal(JSON.parse(bytes).status, 'BLOCKED')
  assert.notEqual(run(), 0)
  assert.deepEqual(readFileSync(path), bytes)
})
