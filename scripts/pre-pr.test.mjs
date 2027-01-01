import test from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync, fork, spawnSync } from 'node:child_process'
import { once } from 'node:events'
import { chmodSync, cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, utimesSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { evaluateDrift, guards, matches, remoteCommand, shouldCheck, withLocalLock } from './pre-pr.mjs'
import { allocatePorts, loopbackOnly, pipeline, plan, runShards, scenarios, summarizeTests, requireTests, verifySelection } from './pre-pr-run.mjs'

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

test('浏览器分片只能看到回环网卡，回环服务照常可用', t => {
  const [cmd, args] = loopbackOnly('node', ['a b.ts', '--shard', '1/8'], 0)
  assert.equal(cmd, 'unshare')
  assert.deepEqual(args.slice(-4), ['node', 'a b.ts', '--shard', '1/8'])
  assert.equal(args.includes('--map-root-user'), false)
  assert.equal(loopbackOnly('node', [], 1000)[1].includes('--map-root-user'), true)

  const probe = spawnSync(...loopbackOnly('true', []))
  if (probe.error || probe.status !== 0) return t.skip('当前系统不允许创建网络命名空间')
  const script = `
    const server = require('node:http').createServer((_, res) => res.end('ok')).listen(0, '127.0.0.1', async () => {
      const text = await (await fetch('http://localhost:' + server.address().port)).text()
      const links = require('node:fs').readFileSync('/proc/net/dev', 'utf8').match(/^ *[^ :|]+(?=:)/gm).map(v => v.trim())
      console.log(JSON.stringify({ text, links }))
      server.close()
    })`
  const result = spawnSync(...loopbackOnly(process.execPath, ['-e', script]), { encoding: 'utf8' })
  assert.equal(result.status, 0, result.stderr)
  const { text, links } = JSON.parse(result.stdout)
  assert.equal(text, 'ok')
  // 内核可能自带未启用的隧道设备，宿主的网卡（eth、docker、veth）一律不能出现。
  assert.ok(links.includes('lo'))
  assert.deepEqual(links.filter(name => /^(eth|en|docker|br-|veth)/.test(name)), [])
  assert.equal(spawnSync(...loopbackOnly('sh', ['-c', 'exit 7'])).status, 7)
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

test('按整条分支的变更选择快速检查，影响检查本身或数据库容器的改动执行完整预检', () => {
  const all = { full: true, backend: true, web: true, e2e: true, agent: true }
  const none = { full: false, backend: false, web: false, e2e: false, agent: false }
  assert.deepEqual(plan(['README.md'], 'auto'), none)
  assert.deepEqual(plan([], 'full'), all)
  for (const name of ['.github/workflows/ci.yml', 'scripts/pre-pr.mjs', 'scripts/ci-evidence.mjs', 'backend/verify.mjs',
    'e2e/scripts/run-cucumber.ts', 'backend/bi-engine/src/test/java/io/staffos/datasource/RealDatabaseTest.java',
    'backend/bi-app/src/test/java/io/staffos/app/PostgresLearningTest.java']) {
    assert.deepEqual(plan(['README.md', name], 'auto'), all, name)
  }
  for (const [path, jobs] of [
    ['backend/bi-agent/src/main/java/Dialog.java', { backend: true, agent: true }],
    ['backend/bi-app/src/test/java/io/staffos/app/ApiContractTest.java', { backend: true, agent: true }],
    ['config/spotbugs/exclude.xml', { backend: true, agent: true }],
    ['docs/api/openapi.json', { agent: true }],
    ['frontend/src/App.tsx', { web: true }],
    ['e2e/features/a.feature', { e2e: true, agent: true }],
    ['.agents/skills/bi-verify/references/map.md', { e2e: true, agent: true }],
    ['.agents/skills/bi-delivery/SKILL.md', { agent: true }],
  ]) assert.deepEqual(plan([path], 'auto'), { ...none, ...jobs }, path)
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

test('快速报告须包含改动范围内的每项检查，不能冒充完整预检', () => {
  const report = (path, labels) => {
    const paths = [path]
    return { passed: true, mode: 'auto', head, base, host: 'test', paths, plan: plan(paths, 'auto'),
      steps: [...guards, ...labels].map(label => ({ label, status: 'passed' })) }
  }
  const agent = ['评分规则', '本地执行器', '基线回放', '历史回放', '逐题比较', '当前回放']
  for (const [path, labels] of [
    ['backend/bi-agent/src/main/java/Dialog.java', ['Maven 预取', '后端快速检查', ...agent]],
    ['frontend/src/App.tsx', ['frontend ci', 'frontend build', 'frontend lint', 'frontend format:check']],
    ['e2e/features/a.feature', ['e2e ci', 'e2e lint', 'e2e type-check', 'e2e check:scenarios', ...agent]],
  ]) {
    const saved = report(path, labels)
    assert.ok(matches(saved, saved), path)
    for (const label of labels) {
      assert.ok(!matches({ ...saved, steps: saved.steps.filter(step => step.label !== label) }, saved), path + ' 缺少 ' + label)
    }
    assert.ok(!matches({ ...saved, mode: 'full' }, saved))
    assert.ok(!matches({ ...saved, mode: 'full', plan: plan([path], 'full') }, saved))
  }
  // 影响检查本身的改动只有快速检查结果时不能放行。
  const gateChange = report('scripts/pre-pr.mjs', [])
  assert.ok(!matches(gateChange, gateChange))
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
  for (const path of ['scripts/pre-pr.mjs', 'scripts/pre-pr-run.mjs', '.githooks/pre-push', '.githooks/shared-pre-push', 'scripts/no-new-violations.mjs']) {
    cpSync(fileURLToPath(new URL('../' + path, import.meta.url)), join(dir, path))
  }
  chmodSync(join(dir, '.githooks/pre-push'), 0o755)
  git('add', '.')
  git('commit', '-qm', '基线')
  return { git, dir, options }
}

test('共享入口对新旧工作树都生效，旧分支不能静默推送', t => {
  const { git, dir, options } = fixture(t)
  git('init', '-q', '--bare', join(dir, '.git/origin'))
  git('remote', 'add', 'origin', join(dir, '.git/origin'))
  git('push', '-q', 'origin', 'main')
  git('config', 'extensions.worktreeConfig', 'true')
  // 旧分支没有任何预检文件，新工作树在安装之后才创建。
  git('switch', '-q', '--orphan', 'old')
  git('commit', '-q', '--allow-empty', '-m', '早于预检')
  git('switch', '-q', 'main')
  const cli = () => spawnSync(process.execPath, ['scripts/pre-pr.mjs', '--install-shared', 'test'], options)
  assert.equal(cli().status, 0)
  assert.equal(cli().status, 0, '可以重复安装')
  const old = join(dir, '.git/old-tree'), fresh = join(dir, '.git/new-tree')
  git('worktree', 'add', '-q', old, 'old')
  git('worktree', 'add', '-q', '-b', 'fresh', fresh)
  assert.equal(git('-C', fresh, 'config', 'bi.preprHost'), 'test')
  const push = (cwd, ...args) => spawnSync('git', ['push', 'origin', ...args], { ...options, cwd })
  const blocked = push(old, 'HEAD:refs/heads/old')
  assert.notEqual(blocked.status, 0)
  assert.match(blocked.stderr, /早于统一预检/)
  // 未提交文件会在连接测试机之前中止，用来证明新工作树确实进入了预检。
  writeFileSync(join(fresh, 'dirty'), 'x')
  const checked = push(fresh, 'HEAD:refs/heads/fresh')
  assert.notEqual(checked.status, 0)
  assert.match(checked.stderr, /未提交修改/)
  assert.equal(git('ls-remote', '--heads', 'origin').split('\n').length, 1)
  git('tag', 'demo', 'old')
  assert.equal(push(old, 'refs/tags/demo').status, 0)
  assert.equal(push(old, ':refs/tags/demo').status, 0)
})

test('共享安装迁移旧的钩子设置，保留并提示工作树自己的钩子', t => {
  const { git, dir, options } = fixture(t)
  git('init', '-q', '--bare', join(dir, '.git/origin'))
  git('remote', 'add', 'origin', join(dir, '.git/origin'))
  git('push', '-q', 'origin', 'main')
  git('config', 'extensions.worktreeConfig', 'true')
  git('switch', '-q', '--orphan', 'old')
  git('commit', '-q', '--allow-empty', '-m', '早于预检')
  git('branch', 'old-too')
  git('branch', 'own')
  git('switch', '-q', 'main')
  const tree = name => join(dir, '.git/tree-' + name)
  for (const name of ['old', 'old-too', 'own']) git('worktree', 'add', '-q', tree(name), name)
  // 旧方式留下仓库级和工作树级设置，都会让 Git 忽略共享入口。
  git('config', '--local', 'core.hooksPath', '.githooks')
  git('-C', tree('old-too'), 'config', '--worktree', 'core.hooksPath', '.githooks')
  git('-C', tree('own'), 'config', '--worktree', 'core.hooksPath', '.githooks')
  mkdirSync(join(tree('own'), '.githooks'))
  writeFileSync(join(tree('own'), '.githooks/pre-commit'), '#!/bin/sh\nexit 0\n')
  const run = (...args) => spawnSync(process.execPath, ['scripts/pre-pr.mjs', ...args], options)
  const installed = run('--install-shared', 'test')
  assert.equal(installed.status, 0, installed.stderr)
  for (const name of ['old', 'old-too']) {
    const pushed = spawnSync('git', ['push', 'origin', 'HEAD:refs/heads/' + name], { ...options, cwd: tree(name) })
    assert.notEqual(pushed.status, 0, name + ' 绕过了预检')
    assert.match(pushed.stderr, /早于统一预检/)
  }
  assert.equal(git('-C', tree('own'), 'config', 'core.hooksPath'), '.githooks')
  assert.match(installed.stderr, /未覆盖.*tree-own/)
  assert.doesNotMatch(installed.stdout, /所有工作树/)
  // 之后单独指定测试机也不能让共享入口失效。
  assert.equal(run('--install', 'other').status, 0)
  assert.equal(git('config', 'bi.preprHost'), 'other')
  assert.equal(spawnSync('git', ['config', 'core.hooksPath'], options).status, 1)
})

test('共享安装不覆盖其他来源的钩子', t => {
  const { git, dir, options } = fixture(t)
  const hook = join(dir, '.git/hooks/pre-push')
  mkdirSync(join(dir, '.git/hooks'), { recursive: true })
  writeFileSync(hook, '#!/bin/sh\nexit 0\n')
  const cli = () => spawnSync(process.execPath, ['scripts/pre-pr.mjs', '--install-shared', 'test'], options)
  assert.match(cli().stderr, /已存在其他 Git 钩子/)
  assert.equal(readFileSync(hook, 'utf8'), '#!/bin/sh\nexit 0\n')
  rmSync(hook)
  git('config', 'core.hooksPath', 'custom')
  assert.match(cli().stderr, /已存在其他 Git 钩子/)
  git('config', '--unset', 'core.hooksPath')
  // 用户级设置同样会让共享入口失效，不能误报安装成功。
  writeFileSync(options.env.GIT_CONFIG_GLOBAL, '[core]\n\thooksPath = .githooks\n')
  assert.match(cli().stderr, /已存在其他 Git 钩子/)
})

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

test('产品代码新增手工构造查询对象必须失败，测试代码不受限', t => {
  const { dir, options } = fixture(t)
  const run = () => spawnSync(process.execPath, ['scripts/no-new-violations.mjs', 'HEAD'], options)
  for (const [type, rule] of [
    ['SemanticQuery', /java-new-query/],
    ['QuestionFrame', /java-new-frame/],
    // 全限定类名同样计入，否则可以绕过检查。
    ['io.staffos.query.protocol.SemanticQuery', /java-new-query/],
  ]) {
    for (const [source, status] of [['test', 0], ['main', 1]]) {
      const folder = join(dir, 'backend/bi-demo/src/' + source + '/java/demo')
      mkdirSync(folder, { recursive: true })
      writeFileSync(join(folder, 'Demo.java'), 'var q = new ' + type + '(a, b);\n')
      const result = run()
      assert.equal(result.status, status, source + ' ' + type)
      if (status) assert.match(result.stderr, rule)
      rmSync(join(folder, 'Demo.java'))
    }
  }
})

test('动态端口分配不重复、避开已占用并在返回前释放探测句柄', async () => {
  const used = new Set()
  const batches = await Promise.all([allocatePorts(4, used), allocatePorts(4, used)])
  const all = batches.flat()
  assert.equal(all.length, 8)
  assert.equal(new Set(all).size, 8)
  assert.equal(used.size, 8)
  for (const port of all) {
    const server = createServer()
    server.listen(port, '127.0.0.1')
    await once(server, 'listening')
    await new Promise((resolve, reject) => server.close(err => (err ? reject(err) : resolve())))
  }
  for (const bad of [0, -1, 1.5, NaN]) await assert.rejects(allocatePorts(bad))
})

test('远端预检命令包含 flock 排队并拒绝非法参数', () => {
  const cmd = remoteCommand(base, head, 'auto')
  assert.match(cmd, /command -v flock/)
  assert.match(cmd, /flock -n 9/)
  assert.match(cmd, /BI_PRE_PR_LOCK/)
  assert.match(cmd, /BI_PRE_PR_LOCK_TIMEOUT/)
  assert.match(cmd, new RegExp('node scripts/pre-pr-run\\.mjs ' + base + ' ' + head + ' auto$'))
  // 快速检查单独排队，不被完整预检挡住，默认锁和自定义锁都要区分。
  assert.match(cmd, /lock="\$\{BI_PRE_PR_LOCK:-\$HOME\/\.cache\/bi-pre-pr\.lock\}"/)
  assert.match(remoteCommand(base, head, 'auto', false), /lock="\$\{BI_PRE_PR_LOCK:-\$HOME\/\.cache\/bi-pre-pr\.lock\}\.quick"/)
  assert.throws(() => remoteCommand('bad', head, 'auto'))
  assert.throws(() => remoteCommand(base, head, 'quick'))
})

test('主线漂移判定：无冲突且不重叠允许沿用，冲突、同文件或门禁变更必须重跑', () => {
  assert.deepEqual(evaluateDrift(['backend/bi-app/src/main/java/A.java'], ['backend/bi-app/src/main/java/B.java'], false), { ok: true, reason: '' })
  assert.deepEqual(evaluateDrift(['frontend/src/A.tsx'], ['frontend/src/B.tsx'], false), { ok: true, reason: '' })
  assert.equal(evaluateDrift(['backend/a.java'], ['backend/b.java'], true).ok, false)
  assert.equal(evaluateDrift(['backend/a.java'], ['backend/a.java'], false).ok, false)
  for (const gateFile of [
    '.github/workflows/ci.yml',
    'scripts/pre-pr.mjs',
    'scripts/no-new-violations.mjs',
    'config/checkstyle/checkstyle.xml',
    'config/spotbugs/exclude.xml',
    'backend/verify.mjs',
    'backend/pom.xml',
    'backend/bi-app/pom.xml',
    'backend/.mvn/maven.config',
    'frontend/package.json',
    'frontend/eslint.config.js',
    'frontend/tsconfig.json',
    'frontend/vite.config.ts',
    'e2e/support/test-server.ts',
    'e2e/eslint.config.js',
    'e2e/agent-eval/score.mjs',
  ]) {
    assert.equal(evaluateDrift([gateFile], ['backend/bi-app/src/main/java/Example.java'], false).ok, false, gateFile)
  }
})

test('本地同步锁检查持锁进程存活：存活老锁不抢占，已退出进程的残锁可回收', t => {
  const dir = mkdtempSync(join(tmpdir(), 'bi-local-lock-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const lock = join(dir, 'fetch.lock')
  // 持锁进程存活即使 mtime 很旧也绝不能被误删或抢占。
  writeFileSync(lock, `${process.pid}:1:live-owner\n`)
  const past = new Date(Date.now() - 300_000)
  utimesSync(lock, past, past)
  assert.throws(
    () => withLocalLock(dir, 'fetch.lock', () => {}, { timeoutMs: 80, pollMs: 20 }),
    /同步锁超时/,
  )
  assert.equal(readFileSync(lock, 'utf8').trim(), `${process.pid}:1:live-owner`)

  // 获取一个确定已退出的子进程 PID，验证死锁可被安全回收且结束后释放自己的锁。
  const exited = spawnSync(process.execPath, ['-e', 'process.exit(0)'])
  assert.equal(exited.status, 0)
  assert.ok(exited.pid)
  writeFileSync(lock, `${exited.pid}:1:dead-owner\n`)
  let ran = false
  withLocalLock(dir, 'fetch.lock', () => {
    ran = true
    assert.ok(readFileSync(lock, 'utf8').startsWith(`${process.pid}:`))
  }, { timeoutMs: 500, pollMs: 20 })
  assert.equal(ran, true)
  assert.equal(existsSync(lock), false)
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
  writeFileSync(join(dir, 'topic.txt'), 'v1\n')
  git('add', 'topic.txt')
  git('commit', '-qm', '候选')
  const push = () => git('push', 'origin', 'HEAD:refs/heads/codex/test')
  const create = () => cli('--create', '标题', 'scripts/pre-pr.mjs')
  assert.throws(push)
  assert.throws(create)
  assert.equal(git('ls-remote', 'origin', 'refs/heads/codex/test'), '')
  assert.ok(!existsSync(join(dir, '.git/created')))
  const base0 = git('rev-parse', 'origin/main')
  const head1 = git('rev-parse', 'HEAD')
  const response = { ...success, base: base0, head: head1, paths: ['topic.txt'], plan: plan(['topic.txt'], 'auto') }
  stub('ssh', `cat >/dev/null; echo '${JSON.stringify(response)}'`)
  push()
  stub('ssh', 'exit 1')
  create()
  assert.ok(readFileSync(join(dir, '.git/created'), 'utf8').includes(head1))
  assert.match(readFileSync(join(dir, '.git/created'), 'utf8'), /快速预检通过，单元、数据库和浏览器测试以 CI 为准/)

  // origin/main 无冲突且未改动同文件/门禁推进时，已通过的预检报告可沿用。
  const other = mkdtempSync(join(tmpdir(), 'bi-main-drift-'))
  t.after(() => rmSync(other, { recursive: true, force: true }))
  const otherOpts = { ...options, cwd: other }
  const ogit = (...args) => execFileSync('git', args, otherOpts).trim()
  ogit('clone', '-q', '-b', 'main', origin, '.')
  ogit('config', 'user.name', 'preflight-test')
  ogit('config', 'user.email', 'preflight@example.invalid')
  writeFileSync(join(other, 'unrelated.txt'), 'main update\n')
  ogit('add', 'unrelated.txt')
  ogit('commit', '-qm', '无关主线更新')
  ogit('push', '-q', 'origin', 'main')
  rmSync(join(dir, '.git/created'), { force: true })
  create()
  const createdAfterDrift = readFileSync(join(dir, '.git/created'), 'utf8')
  assert.ok(createdAfterDrift.includes(head1))
  assert.ok(createdAfterDrift.includes(base0))

  // origin/main 触及同一文件时必须拒绝沿用并要求同步主线。
  writeFileSync(join(other, 'topic.txt'), 'conflict\n')
  ogit('add', 'topic.txt')
  ogit('commit', '-qm', '同文件主线更新')
  ogit('push', '-q', 'origin', 'main')
  assert.throws(create)

  writeFileSync(join(dir, 'dirty'), 'x')
  assert.throws(create)
  rmSync(join(dir, 'dirty'))
  git('commit', '--allow-empty', '-qm', '追加修复')
  assert.throws(push)
  assert.throws(create)
  git('--git-dir=' + origin, 'update-ref', 'refs/heads/main', git('rev-parse', 'origin/codex/test'))
  assert.throws(create)
})

test('测试机 flock 串行排队，第二路等待首路释放后继续', { skip: process.platform === 'win32' }, async t => {
  const dir = mkdtempSync(join(tmpdir(), 'bi-flock-test-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const lock = join(dir, 'pre-pr.lock')
  const trace = join(dir, 'trace.log')
  const snippet = (id, hold) => [
    'set -eu',
    'command -v flock >/dev/null',
    `lock=${JSON.stringify(lock)}`,
    'exec 9>>"$lock"',
    'if ! flock -n 9; then echo "[预检] 测试机已有其他预检运行，正在排队等待…" >&2; flock 9; fi',
    `echo start-${id} >> ${JSON.stringify(trace)}`,
    `sleep ${hold}`,
    `echo end-${id} >> ${JSON.stringify(trace)}`,
  ].join('; ')
  const { spawn } = await import('node:child_process')
  const runShell = (id, hold) => new Promise((resolve, reject) => {
    const child = spawn('sh', ['-c', snippet(id, hold)], { stdio: ['ignore', 'ignore', 'pipe'] })
    let err = ''
    child.stderr.on('data', chunk => { err += chunk })
    child.once('error', reject)
    child.once('close', code => (code === 0 ? resolve(err) : reject(new Error(err || 'exit ' + code))))
  })
  const first = runShell('1', '0.4')
  await new Promise(resolve => setTimeout(resolve, 100))
  const second = runShell('2', '0.1')
  const [, err2] = await Promise.all([first, second])
  assert.match(err2, /正在排队等待/)
  const lines = readFileSync(trace, 'utf8').trim().split(/\r?\n/)
  assert.deepEqual(lines, ['start-1', 'end-1', 'start-2', 'end-2'])
})
