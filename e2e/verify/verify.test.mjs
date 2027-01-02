import test from 'node:test'
import assert from 'node:assert/strict'
import { spawn, spawnSync } from 'node:child_process'
import { once } from 'node:events'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'
import {
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  utimesSync,
  writeFileSync,
} from 'node:fs'
import { tmpdir } from 'node:os'
import { loadMap, lookup } from './map.mjs'
import { judge, digest, PROBE_FILES } from './evidence.mjs'
import { compareDirs } from './bundle.mjs'
import { identities, pageOf, staleArtifacts, stopOwned, versionOf } from './drive.ts'

const rows = loadMap()
test('从投诉定位功能、角色和标签，未知路径不能猜测', () => {
  for (const [query, id] of [
    ['选过期末库存怎么又问', 'choice'],
    ['登录 StaffOS 管理员看不到运行诊断', 'roles'],
    ['表格上传', 'upload'],
    ['看板保存', 'dashboard'],
    ['数据权限', 'access'],
    ['数据源连接失败', 'source'],
  ]) {
    assert.equal(lookup(rows, query)[0].id, id)
  }
  const [diag] = lookup(rows, 'roles')
  assert.ok(
    diag.files.some((f) => f.tags.includes('@portal-diagnostics') && f.actors.includes('ada')),
  )
  assert.deepEqual(lookup(rows, '未命名功能 XYZ'), [])
})
test('地图缺行或重复映射时拒绝通过', () => {
  const txt = readFileSync(
    new URL('../../.agents/skills/bi-verify/references/map.md', import.meta.url),
    'utf8',
  )
  assert.throws(() => loadMap(txt.replace(/^\| choice .*$/m, '')), /缺少地图/)
  assert.throws(() => loadMap(txt.replace('chat/multi-turn', 'chat/diagnostics')), /重复/)
})

const run = { cases: 2, exit: 0, failed: 0, finished: true, other: false }
const red = { ...run, exit: 1, failed: 1 }
const roles = {
  admin: { admin: true, api: 200, visible: true, overview: true },
  analyst: { admin: false, api: 403, visible: false, overview: false },
}
const old = { ...roles, admin: { ...roles.admin, visible: false, overview: false } }
test('区分入口缺陷和认证、服务、执行异常', () => {
  assert.equal(judge('roles', roles, run), 'PASS')
  assert.equal(judge('roles', old, red), 'FAIL')
  for (const change of [
    { cases: 0 },
    { other: true },
    { finished: false },
    { exit: 1 },
    { failed: 1 },
  ]) {
    assert.equal(judge('roles', roles, { ...run, ...change }), 'BLOCKED')
  }
  for (const api of [200, 401, 500])
    assert.equal(judge('roles', { ...old, analyst: { ...old.analyst, api } }, red), 'BLOCKED')
})
test('正常澄清必须保留，出表时不能丢失时间或分组', () => {
  const d = {
    offered: { label: '上周各品类的期末库存', tables: 0 },
    comparison: { options: ['环比下降', '同比下降'] },
    choice: {
      repeat: false,
      columns: ['品类', '期末库存'],
      rows: 3,
      fields: ['上周', '按品类拆分'],
    },
  }
  assert.equal(judge('choice', d, run), 'PASS')
  assert.equal(
    judge(
      'choice',
      { ...d, choice: { repeat: true, reason: '没有识别到验收压仓量', rows: 0 } },
      red,
    ),
    'FAIL',
  )
  for (const partial of [
    { comparison: null },
    { choice: { ...d.choice, fields: ['上周'] } },
    { choice: { ...d.choice, rows: 0 } },
  ])
    assert.equal(judge('choice', { ...d, ...partial }, run), 'BLOCKED')
})

function temp(t) {
  const dir = mkdtempSync(join(tmpdir(), 'bi-verify-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  return dir
}
function sample(t, before) {
  const dir = temp(t)
  const data = structuredClone(before ? old : roles)
  for (const [id, obs] of Object.entries(data)) {
    writeFileSync(join(dir, id + '.json'), JSON.stringify(obs))
    const png = join(dir, id + '.png')
    writeFileSync(png, Buffer.from('89504e470d0a1a0a', 'hex'))
    obs.screenshot = digest(png)
  }
  const report = {
    started: '2026-01-01T01:01:00Z',
    finished: '2026-01-01T01:02:00Z',
    version: (before ? 'a' : 'b').repeat(40),
    suite: 'roles',
    layer: 'gateway-simulation',
    artifacts: { jar: 'c'.repeat(64), index: (before ? 'd' : 'e').repeat(64) },
    probe: 'f'.repeat(64),
    run: before ? red : run,
    data,
    status: before ? 'FAIL' : 'PASS',
  }
  writeFileSync(join(dir, 'report.json'), JSON.stringify(report))
  return { dir, report }
}
test('缺截图、篡改观测记录、不同验收版本、相同产物或反向对照均不能通过', (t) => {
  const a = sample(t, true),
    b = sample(t, false)
  assert.equal(compareDirs(a.dir, b.dir), true)
  assert.equal(compareDirs(b.dir, a.dir), false)
  for (const override of [
    { artifacts: null },
    { artifacts: a.report.artifacts },
    { probe: '0'.repeat(64) },
    { version: a.report.version },
    { layer: 'staffos' },
  ]) {
    writeFileSync(join(b.dir, 'report.json'), JSON.stringify({ ...b.report, ...override }))
    assert.equal(compareDirs(a.dir, b.dir), false)
  }
  writeFileSync(join(b.dir, 'report.json'), JSON.stringify(b.report))
  writeFileSync(join(b.dir, 'analyst.json'), '{}')
  assert.equal(compareDirs(a.dir, b.dir), false)
  const c = sample(t, false)
  rmSync(join(c.dir, 'admin.png'))
  assert.equal(compareDirs(a.dir, c.dir), false)
})
test('禁止复用站点，缺少门户身份也不能发起请求', (t) => {
  for (const [file, args] of [
    ['run.mjs', ['choice', 'test', 'a'.repeat(40)]],
    ['portal.mjs', ['analyst', 'test']],
  ]) {
    const cwd = temp(t)
    const res = spawnSync(
      process.execPath,
      [fileURLToPath(new URL(file, import.meta.url)), ...args],
      {
        cwd,
        env: { ...process.env, BI_PORTAL_USER: '', BI_PORTAL_PASSWORD: '', E2E_REUSE_SERVER: '1' },
        encoding: 'utf8',
      },
    )
    assert.equal(res.status, 2, res.stderr)
    assert.equal(JSON.parse(readFileSync(join(cwd, 'test/report.json'), 'utf8')).status, 'BLOCKED')
  }
})

const drive = (t, args, env = {}) => {
  const home = temp(t)
  const res = spawnSync(
    process.execPath,
    [fileURLToPath(new URL('drive.ts', import.meta.url)), ...args],
    {
      env: {
        ...process.env,
        E2E_REUSE_SERVER: '',
        E2E_BASE_URL: '',
        BI_VERIFY_HOME: join(home, 'runs'),
        ...env,
      },
      encoding: 'utf8',
    },
  )
  return { home, status: res.status, out: JSON.parse(res.stdout) }
}
test('地图中的每个分组都有可用身份，写明的页面能解析', () => {
  for (const row of rows) assert.ok(identities(row).length, row.id)
  const page = (id, user) =>
    pageOf(
      rows.find((r) => r.id === id),
      user,
    )
  assert.equal(page('choice', 'sam'), '问数')
  assert.equal(page('roles', 'alice'), '运行诊断')
  assert.equal(page('metrics', 'sam'), '指标目录')
  assert.equal(page('inbox', 'alice'), '订阅与告警')
  assert.equal(page('models', 'ada'), null)
})
test('演练只说明动作，不创建运行目录', (t) => {
  const { home, status, out } = drive(t, ['open', 'roles', '--as', 'ada', '--dry-run'])
  assert.equal(status, 0)
  assert.deepEqual([out.dryRun, out.signInAs, out.page], [true, 'ada', '运行诊断'])
  assert.deepEqual(readdirSync(home), [])
})
test('拒绝共享站点，错误均给出下一步', (t) => {
  for (const [args, env, error, next] of [
    [['open', 'choice'], { E2E_REUSE_SERVER: '1' }, /只连接自己启动/, /portal/],
    [['open', 'choice'], { E2E_BASE_URL: 'http://example.test' }, /只连接自己启动/, /portal/],
    [['open', '选过期末库存怎么又问'], {}, /没有编号/, /choice/],
    [['open', 'choice', '--as', 'guest'], {}, /没有登记身份/, /sam/],
    [['ask', '你好'], {}, /没有运行中/, /open/],
    [['deploy'], {}, /未知命令/, /doctor/],
  ]) {
    const { home, status, out } = drive(t, args, env)
    assert.equal(status, 2)
    assert.equal(out.ok, false)
    assert.match(out.error, error)
    assert.match(out.next, next)
    assert.deepEqual(readdirSync(home), [])
  }
})
test('产物比源码旧时标出，没有 Git 的副本不猜提交号', (t) => {
  const root = temp(t)
  const jar = join(root, 'backend/bi-app/target/bi-app.jar')
  const source = join(root, 'backend/bi-app/src/main/A.java')
  for (const file of [jar, source]) {
    mkdirSync(join(file, '..'), { recursive: true })
    writeFileSync(file, '')
  }
  utimesSync(source, 1000, 1000)
  assert.deepEqual(staleArtifacts(root), [])
  assert.deepEqual(versionOf(root), { sha: null, source: 'unknown', stale: false })
  utimesSync(jar, 500, 500)
  assert.deepEqual(staleArtifacts(root), ['bi-app.jar'])
  assert.throws(() => versionOf(root, 'main'), /40 位/)
  assert.deepEqual(versionOf(root, 'a'.repeat(40)), {
    sha: 'a'.repeat(40),
    source: 'caller',
    stale: true,
  })
})
test('只停止命令行带本轮标记的进程', async (t) => {
  const child = spawn(process.execPath, ['-e', 'setInterval(() => {}, 1000)', 'bi-e2e-mine'])
  t.after(() => child.kill('SIGKILL'))
  await once(child, 'spawn')
  assert.equal(await stopOwned(child.pid, 'bi-e2e-other'), 'not-ours')
  assert.equal(child.exitCode ?? child.signalCode, null)
  assert.equal(await stopOwned(child.pid, 'bi-e2e-mine'), 'stopped')
})
test('对照程序引用的本地文件都计入探针摘要', () => {
  for (const file of PROBE_FILES) {
    const text = readFileSync(new URL(file, import.meta.url), 'utf8')
    for (const [, target] of text.matchAll(/from '(\.[^']+)'/g))
      assert.ok(PROBE_FILES.includes(target.replace(/^\.\/(?!\.)/, '')), file + ' → ' + target)
  }
})
