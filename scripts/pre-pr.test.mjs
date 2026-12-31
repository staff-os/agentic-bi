import test from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync, fork, spawnSync } from 'node:child_process'
import { once } from 'node:events'
import { chmodSync, cpSync, existsSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { guards, matches, shouldCheck } from './pre-pr.mjs'
import { pipeline, plan, runShards, scenarios, summarizeTests, requireTests, verifySelection } from './pre-pr-run.mjs'

const head = 'a'.repeat(40), base = 'b'.repeat(40), zero = '0'.repeat(40)

test('产物和场景清单齐备后立即跑浏览器，慢任务失败仍阻断交付', async () => {
  const jar = Promise.withResolvers()
  const web = Promise.withResolvers()
  const prepared = Promise.withResolvers()
  const backendTests = Promise.withResolvers()
  const frontendTests = Promise.withResolvers()
  const events = []
  const tick = () => new Promise(resolve => setImmediate(resolve))
  const result = pipeline({
    backend: async notify => { await jar.promise; notify(); await backendTests.promise },
    build: () => web.promise,
    check: () => { events.push('前端检查'); return frontendTests.promise },
    prepare: () => prepared.promise,
    browsers: async () => { events.push('浏览器') },
  })
  const rejected = assert.rejects(result, /后端失败.*前端失败/)
  prepared.resolve()
  await tick()
  assert.deepEqual(events, [])
  web.resolve()
  await tick()
  assert.deepEqual(events, ['前端检查'])
  jar.resolve()
  await tick()
  assert.deepEqual(events, ['前端检查', '浏览器'])
  backendTests.reject(new Error('后端失败'))
  await tick()
  frontendTests.reject(new Error('前端失败'))
  await rejected
})

test('构建失败、缺少打包回执或浏览器准备失败不能启动分片', async () => {
  const ok = async () => {}
  const fail = async () => { throw new Error('模拟失败') }
  for (const broken of [{ backend: fail }, { backend: ok }, { build: fail }, { prepare: fail }]) {
    let ran = false
    await assert.rejects(pipeline({
      backend: async notify => notify(), build: ok, check: ok, prepare: ok,
      browsers: async () => { ran = true }, ...broken,
    }), /模拟失败|未确认打包/)
    assert.equal(ran, false)
  }
})

test('分片并发有上限，快片继续领取任务，失败也要等在途片结束', async () => {
  const release = Promise.withResolvers()
  const started = []
  let active = 0, peak = 0
  const shards = runShards(2, async i => {
    started.push(i)
    peak = Math.max(peak, ++active)
    if (i === 0) await release.promise
    active--
    if (i === 1) throw new Error('分片失败')
  })
  const rejected = assert.rejects(shards, /分片失败/)
  await new Promise(resolve => setImmediate(resolve))
  assert.deepEqual(started, [0, 1, 2, 3, 4, 5, 6, 7])
  assert.equal(active, 1)
  assert.equal(peak, 2)
  release.resolve()
  await rejected
  assert.equal(active, 0)
  for (const value of [0, 9, NaN, 1.5]) await assert.rejects(runShards(value, async () => {}))
})

test('预检多进程只允许干净构建与 CI 测试配置同时使用', () => {
  const verify = fileURLToPath(new URL('../backend/verify.mjs', import.meta.url))
  for (const option of ['--clean', '--ci']) {
    const result = spawnSync(process.execPath, [verify, '--pre-pr', option], { encoding: 'utf8' })
    assert.equal(result.status, 1)
    assert.match(result.stderr, /需同时指定/)
  }
})

test('打包回执先于后续失败，阶段计时不能超过进程总耗时', { skip: process.platform === 'win32' }, async t => {
  const dir = mkdtempSync(join(tmpdir(), 'bi-verify-test-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const script = join(dir, 'verify.mjs')
  cpSync(fileURLToPath(new URL('../backend/verify.mjs', import.meta.url)), script)
  writeFileSync(join(dir, 'pom.xml'), '<module>bi-app</module><module>bi-core</module>')
  // 只模拟打包成功，之后的测试和静态检查故意失败。
  writeFileSync(join(dir, 'mvnw'), '#!/bin/sh\ncase "$*" in *install:install*) exit 0;; *) exit 1;; esac\n', { mode: 0o755 })
  const messages = []
  const start = performance.now()
  const child = fork(script, ['--clean', '--ci', '--pre-pr'], { cwd: dir, stdio: ['ignore', 'ignore', 'ignore', 'ipc'] })
  child.on('message', message => messages.push(message))
  const [code] = await once(child, 'close')
  assert.equal(code, 1)
  assert.deepEqual(messages.map(m => m.type), ['phase', 'packaged'])
  const { startMs, ms } = messages[0]
  assert.ok(startMs >= 0 && ms >= 0 && startMs + ms <= performance.now() - start)
})

test('按整条分支的变更选择任务，公共检查配置强制全量', () => {
  const all = { backend: true, web: true, browser: true, agent: true }
  assert.deepEqual(plan(['README.md'], 'auto'), { backend: false, web: false, browser: false, agent: false })
  assert.deepEqual(plan([], 'full'), all)
  for (const name of ['.github/workflows/ci.yml', 'scripts/pre-pr.mjs', 'e2e/scripts/run-cucumber.ts']) {
    assert.deepEqual(plan([name], 'auto'), all)
  }
  assert.deepEqual(plan(['backend/a', 'frontend/b', '.agents/skills/bi-delivery/SKILL.md'], 'auto'), all)
  assert.ok(plan(['backend/bi-agent/Dialog.java'], 'auto').browser)
  assert.ok(plan(['docs/api/openapi.json'], 'auto').backend)
  assert.ok(plan(['config/a'], 'auto').backend)
  assert.ok(plan(['e2e/features/a.feature'], 'auto').browser)
})

const success = {
  passed: true, mode: 'auto', paths: [], plan: plan([], 'auto'),
  steps: guards.map(label => ({ label, status: 'passed' })),
}

test('拒绝过期、快速、缺失和失败的报告', () => {
  const version = { head, base, host: 'test', paths: [] }
  const report = { ...version, ...success }
  assert.ok(matches(report, version))
  for (const delta of [{ head: base }, { base: head }, { host: 'other' }, { mode: 'quick' }, { mode: 'full' }, { steps: [] }, { steps: [{ status: 'passed' }] }, { steps: success.steps.slice(1) },
    { passed: false }, { steps: [{ status: 'failed' }] }]) assert.ok(!matches({ ...report, ...delta }, version))
})

test('逐条核对推送提交，忽略删除和标签', () => {
  const first = 'HEAD ' + head + ' refs/heads/topic ' + zero + '\n'
  assert.ok(shouldCheck(first, head))
  assert.throws(() => shouldCheck(first + 'b ' + base + ' refs/heads/other ' + zero, head))
  assert.ok(!shouldCheck('(delete) ' + zero + ' refs/heads/b ' + base, head))
  assert.ok(!shouldCheck('tag ' + base + ' refs/tags/test ' + zero, head))
  assert.throws(() => shouldCheck('broken', head))
})

test('不能凭空跑的 Docker 测试或缺失的报告通过', () => {
  const summary = summarizeTests('<testsuite name="sample" errors="0" tests="3" skipped="3" failures="0">')
  assert.equal(summary.skipped, 3)
  assert.throws(() => requireTests({ 'sample.RealDatabaseTest': summary }), /RealDatabaseTest/)
  assert.throws(() => summarizeTests(''))
})

test('对比分片和默认场景清单，包含场景大纲的具体行号', () => {
  const uri = 'demo.feature'
  const ast = { gherkinDocument: { uri, feature: { children: [
    { scenario: { id: 'solo', location: { line: 3 }, examples: [] } },
    { rule: { children: [{ scenario: { id: 'outline', location: { line: 7 }, examples: [
      { tableBody: [{ id: 'first', location: { line: 12 } }, { id: 'second', location: { line: 13 } }] },
    ] } }] } },
  ] } } }
  const records = [['solo'], ['outline', 'first'], ['outline', 'second']].flatMap((astNodeIds, i) => [
    { pickle: { id: 'p' + i, uri, astNodeIds } },
    { testCase: { id: 'case' + i, pickleId: 'p' + i } }, { testCaseStarted: { testCaseId: 'case' + i } },
  ])
  const read = rows => scenarios(rows.map(item => JSON.stringify(item)).join('\n'))
  assert.deepEqual(read([ast, ...records]), ['demo.feature:3', 'demo.feature:12', 'demo.feature:13'])
  assert.throws(() => read(records), /无法定位/)
  const direct = { pickle: { id: 'p0', uri, location: { line: 3 } } }
  assert.deepEqual(read([direct, ...records.slice(1, 3)]), ['demo.feature:3'])
  assert.throws(() => scenarios(''))
  verifySelection(['a', 'b'], ['b', 'a'])
  for (const actual of [[], ['a'], ['a', 'a'], ['a', 'c']]) assert.throws(() => verifySelection(['a', 'b'], actual))
})

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'bi-git-test-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const env = { ...process.env, GIT_CONFIG_GLOBAL: join(dir, 'empty'), GIT_CONFIG_NOSYSTEM: '1' }
  for (const key of ['GIT_DIR', 'GIT_WORK_TREE', 'GIT_INDEX_FILE', 'GIT_COMMON_DIR', 'GIT_PREFIX']) delete env[key]
  const options = { cwd: dir, env, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }
  const git = (...args) => execFileSync('git', args, options).trim()
  git('init', '-q', '-b', 'main')
  git('config', 'user.name', 'preflight-test')
  git('config', 'user.email', 'preflight@example.invalid')
  for (const path of ['scripts/pre-pr.mjs', 'scripts/pre-pr-run.mjs', '.githooks/pre-push', 'scripts/no-new-violations.mjs']) {
    cpSync(fileURLToPath(new URL('../' + path, import.meta.url)), join(dir, path))
  }
  chmodSync(join(dir, '.githooks/pre-push'), 0o755)
  git('add', '.')
  git('commit', '-qm', '基线')
  return { git, dir, options }
}

test('目录联接和符号链接也执行入口', t => {
  const { dir, options } = fixture(t)
  const link = join(dir, 'linked')
  symlinkSync(join(dir, 'scripts'), link, process.platform === 'win32' ? 'junction' : 'dir')
  const result = spawnSync(process.execPath, [join(link, 'pre-pr.mjs'), '--invalid'], options)
  assert.equal(result.status, 1)
  assert.match(result.stderr, /参数错误/)
})

test('真实 Git 基线无效与新增豁免必须失败', t => {
  const { dir, options } = fixture(t)
  const run = ref => spawnSync(process.execPath, ['scripts/no-new-violations.mjs', ref], options)
  assert.equal(run('HEAD').status, 0)
  assert.notEqual(run('missing').status, 0)
  writeFileSync(join(dir, 'Demo.java'), '@Suppress' + 'Warnings("unchecked")\n')
  assert.equal(run('HEAD').status, 1)
})

test('本地裸仓真实推送，模拟测试机与创建 PR，核对失败拦截及版本失效', { skip: process.platform === 'win32' }, t => {
  const { git, dir, options } = fixture(t)
  const origin = join(dir, '.git/origin')
  git('init', '-q', '--bare', origin)
  git('remote', 'add', 'origin', origin)
  git('push', 'origin', 'main')
  git('switch', '-qc', 'codex/test')
  const cli = (...args) => execFileSync(process.execPath, ['scripts/pre-pr.mjs', ...args], options)
  const stub = (name, contents) => writeFileSync(join(dir, '.git', name), '#!/bin/sh\n' + contents, { mode: 0o755 })
  options.env.PATH = join(dir, '.git') + ':' + options.env.PATH
  stub('ssh', 'cat >/dev/null; echo offline >&2; exit 1')
  stub('gh', 'case "$*" in "api user"*) echo staff-os;; "api "*main*) git rev-parse origin/main;; "api "*) git rev-parse origin/codex/test;; "pr create"*) cat >.git/created;; esac')
  cli('--install', 'test')
  git('commit', '--allow-empty', '-qm', '候选')
  const push = () => git('push', 'origin', 'HEAD:refs/heads/codex/test')
  const create = () => cli('--create', '标题', 'scripts/pre-pr.mjs')
  assert.throws(push)
  assert.throws(create)
  assert.equal(git('ls-remote', 'origin', 'refs/heads/codex/test'), '')
  assert.ok(!existsSync(join(dir, '.git/created')))
  const response = { ...success, base: git('rev-parse', 'origin/main'), head: git('rev-parse', 'HEAD') }
  stub('ssh', `cat >/dev/null; echo '${JSON.stringify(response)}'`)
  push()
  stub('ssh', 'exit 1')
  create()
  assert.ok(readFileSync(join(dir, '.git/created'), 'utf8').includes(git('rev-parse', 'HEAD')))
  writeFileSync(join(dir, 'dirty'), 'x')
  assert.throws(create)
  rmSync(join(dir, 'dirty'))
  git('commit', '--allow-empty', '-qm', '追加修复')
  assert.throws(push)
  assert.throws(create)
  git('--git-dir=' + origin, 'update-ref', 'refs/heads/main', git('rev-parse', 'origin/codex/test'))
  assert.throws(create)
})
