// 仅在隔离测试机的全新 Git 副本执行。标准输出只交付结构化结果。
import { spawn, execFileSync } from 'node:child_process'
import { once } from 'node:events'
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, statSync, symlinkSync } from 'node:fs'
import { createServer } from 'node:net'
import { availableParallelism, totalmem } from 'node:os'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

// 这些改动会影响检查本身，或只有在测试机上才能提前验证，推送前仍执行完整预检。
const FULL = /^(?:\.github\/|\.githooks\/|scripts\/(?:pre-pr|prepare-maven|ci-evidence)|backend\/verify\.mjs$|backend\/[^/]+\/src\/test\/(?:.+\/)?(?:RealDatabaseTest|DirectSourcesTest|Postgres\w*Test)\.java$|e2e\/(?:scripts|support|package|cucumber|test-env))/

/** full 为真时执行全部检查。否则按改动范围快速检查，单元、数据库和浏览器测试由 CI 完成。 */
export function plan(paths, mode) {
  const touches = pattern => paths.some(path => pattern.test(path))
  const full = mode === 'full' || touches(FULL)
  return {
    full,
    backend: full || touches(/^(?:backend|config)\//),
    web: full || touches(/^frontend\//),
    e2e: full || touches(/^(?:e2e|\.agents\/skills\/bi-verify)\//),
    agent: full || touches(/^(?:backend|config|docs\/api|\.agents|scripts\/bi_worker|e2e)\//),
  }
}

function git(...args) {
  return execFileSync('git', args, { encoding: 'utf8' }).trimEnd()
}

export function summarizeTests(xml) {
  const tag = xml.match(/<testsuite\b[^>]*>/)?.[0] ?? ''
  const result = {}
  for (const key of ['tests', 'failures', 'errors', 'skipped']) {
    const match = tag.match(new RegExp('\\b' + key + '="([0-9]+)"'))
    if (!match) throw new Error('测试报告缺少 ' + key)
    result[key] = Number(match[1])
  }
  return result
}

function backendEvidence() {
  const classes = {}
  for (const module of readdirSync('backend').filter(name => name.startsWith('bi-'))) {
    const dir = join('backend', module, 'target/surefire-reports')
    if (!existsSync(dir)) continue
    for (const file of readdirSync(dir).filter(name => /^TEST-.*\.xml$/.test(name))) {
      classes[file.slice(5, -4)] = summarizeTests(readFileSync(join(dir, file), 'utf8'))
    }
  }
  return classes
}

export function requireTests(classes) {
  for (const name of ['RealDatabaseTest', 'DirectSourcesTest', 'PostgresIntegrationTest', 'PostgresLearningTest',
    'ApiContractTest', 'CompilerSnapshotTest', 'DialogueTest', 'AgentApiTest', 'QuestionEvaluationTest']) {
    const entry = Object.entries(classes).find(([key]) => key.endsWith('.' + name))
    const test = entry?.[1]
    // 问数评测另含需要外部模型与向量服务的可选实验，默认环境不启用。
    const optional = name === 'QuestionEvaluationTest' ? 2 : 0
    if (!test || !Number.isInteger(test.tests) || !Number.isInteger(test.skipped) ||
      test.tests <= test.skipped || test.skipped > optional || test.failures !== 0 || test.errors !== 0) {
      throw new Error('未通过必验测试 ' + name)
    }
  }
}

// 场景大纲的每一行示例都是独立用例，不能统一记在大纲的声明行。
function indexLocations(children, locations) {
  for (const { rule, scenario } of children) {
    if (rule) indexLocations(rule.children, locations)
    if (!scenario) continue
    locations.set(scenario.id, scenario.location.line)
    for (const example of scenario.examples ?? []) {
      for (const row of example.tableBody) locations.set(row.id, row.location.line)
    }
  }
}

// 仅在本份报告内解析消息编号，跨分片比较源文件和行号。
export function scenarios(contents) {
  const documents = new Map(), cases = new Map(), pickles = new Map(), started = []
  for (const line of contents.split(/\r?\n/).filter(Boolean)) {
    const { gherkinDocument: doc, pickle, testCase, testCaseStarted } = JSON.parse(line)
    if (doc?.feature) {
      const locations = new Map()
      indexLocations(doc.feature.children, locations)
      documents.set(doc.uri, locations)
    }
    if (pickle) pickles.set(pickle.id, pickle)
    if (testCase) cases.set(testCase.id, testCase.pickleId)
    if (testCaseStarted) started.push(testCaseStarted.testCaseId)
  }
  if (!started.length) throw new Error('浏览器场景为空')
  return started.map(id => {
    const item = pickles.get(cases.get(id))
    // 普通场景只有场景节点，场景大纲的最后一个节点指向本次示例行。
    const source = documents.get(item?.uri)?.get(item?.astNodeIds?.at(-1))
    const line = source ?? item?.location?.line
    if (!item?.uri || !Number.isInteger(line) || line <= 0) throw new Error('无法定位已执行场景')
    return item.uri + ':' + line
  })
}

export function verifySelection(expected, actual) {
  const unique = new Set(actual)
  if (!actual.length || unique.size !== actual.length || expected.length !== actual.length ||
    expected.some(name => !unique.has(name))) throw new Error('浏览器分片重复或缺少场景')
}

// 依赖失败也等其他已启动的任务退出，避免提前清理仍在使用的临时副本。
async function together(jobs) {
  const results = await Promise.allSettled(jobs)
  const errors = new Set(results.filter(r => r.status === 'rejected').map(r => r.reason.message))
  if (errors.size) throw new Error([...errors].join('，'))
}

// 前端构建和 check 的 tsc 会写同一个增量文件，需依次执行。后端打包完成后只读复用 JAR。
export async function pipeline({ backend, build, check, prepare, browsers }) {
  const jar = Promise.withResolvers()
  const verified = backend(jar.resolve)
  const packaged = Promise.race([jar.promise, verified.then(() => { throw new Error('后端未确认打包完成') })])
  const web = build()
  const ready = together([packaged, web, prepare()])
  await together([verified, web.then(check), ready.then(browsers)])
}

async function closeServer(server) {
  await new Promise((resolveClose, rejectClose) =>
    server.close(err => (err ? rejectClose(err) : resolveClose())))
}

async function freeOnIpv6(port) {
  const probe = createServer()
  let listening = false
  probe.listen(port, '::1')
  try {
    await once(probe, 'listening')
    listening = true
    return true
  } catch (error) {
    if (['EADDRNOTAVAIL', 'EAFNOSUPPORT'].includes(error?.code)) return true
    if (error?.code === 'EADDRINUSE') return false
    throw error
  } finally {
    if (listening) await closeServer(probe)
  }
}

// 动态向系统申请空闲端口，核对 IPv4/IPv6 均未占用并等待探测句柄完全释放后才返回。
export async function allocatePorts(count, used = new Set()) {
  if (!Number.isInteger(count) || count < 1) throw new Error('端口数量须为正整数')
  const held = []
  const picked = []
  try {
    for (let attempts = 0; picked.length < count && attempts < count * 16; attempts++) {
      const server = createServer()
      server.listen(0, '127.0.0.1')
      await once(server, 'listening')
      held.push(server)
      const address = server.address()
      const port = typeof address === 'object' && address ? address.port : 0
      if (!port || used.has(port)) continue
      if (!(await freeOnIpv6(port))) continue
      if (used.has(port)) continue
      used.add(port)
      picked.push(port)
    }
    if (picked.length < count) throw new Error('无法分配足够的空闲端口')
    return picked
  } finally {
    await Promise.all(held.map(closeServer))
  }
}

// 固定八片，空闲进程直接领取下一片，不再等待同批最慢的一片。
export async function runShards(count, runShard) {
  if (!Number.isInteger(count) || count < 1 || count > 8) throw new Error('分片并发数须在 1 到 8 之间')
  let next = 0
  const errors = []
  async function worker() {
    while (next < 8) {
      const i = next++
      try {
        await runShard(i)
      } catch (error) {
        errors.push(error.message)
      }
    }
  }
  await together(Array.from({ length: count }, worker))
  if (errors.length) throw new Error(errors.join('，'))
}

// 同机容器增删网卡时，Chromium 会以 ERR_NETWORK_CHANGED 中断回环请求，页面可能缺少样式表仍继续渲染。
// 浏览器和被测服务只用回环地址，放进只有 lo 的网络命名空间，不受宿主网卡变化影响。
export function loopbackOnly(cmd, args, uid = process.getuid?.()) {
  const user = uid === 0 ? [] : ['--map-root-user']
  return ['unshare', ['--net', ...user, 'sh', '-c', 'ip link set lo up && exec "$@"', 'sh', cmd, ...args]]
}

async function run(base, head, mode) {
  const start = Date.now()
  const report = { base, head, mode, passed: false, steps: [], skipped: [] }
  const memory = Math.min(process.constrainedMemory?.() || totalmem(), totalmem())
  const large = availableParallelism() >= 32 && memory >= 64 * 1024 ** 3
  function step(label, cmd, args, cwd = '.', env = {}, onMessage) {
    const record = { label, status: 'running', startMs: Date.now() - start }
    report.steps.push(record)
    const time = Date.now()
    console.error('[预检] ' + label)
    return new Promise((accept, reject) => {
      const stdio = onMessage ? ['ignore', 2, 2, 'ipc'] : ['ignore', 2, 2]
      const child = spawn(cmd, args, { cwd, stdio, env: { ...process.env, ...env } })
      if (onMessage) child.on('message', onMessage)
      child.once('error', error => { record.status = 'failed'; reject(error) })
      child.once('close', code => {
        record.ms = Date.now() - time
        record.status = code === 0 ? 'passed' : 'failed'
        if (code === 0) accept()
        else reject(new Error(label + ' 失败，退出码 ' + code))
      })
    })
  }
  const node = (label, ...args) => step(label, process.execPath, args)
  const npm = (dir, target) => step(dir + ' ' + target, 'npm', target === 'ci' ? ['ci'] : ['run', target], dir)
  async function guards() {
    await node('文本', 'scripts/check-text-hygiene.mjs')
    await node('协作指南', 'scripts/check-agents.mjs')
    await node('技能副本', 'scripts/sync-skills.mjs', '--check')
    await node('增量违规', 'scripts/no-new-violations.mjs', base)
    await node('改动规模', 'scripts/pr-size.mjs', base)
    await node('交付脚本', '--test', 'scripts/check-agents.test.mjs', 'scripts/codex-review.test.mjs', 'scripts/pre-pr.test.mjs',
      'scripts/publish-gate.test.mjs', 'scripts/sync-skills.test.mjs', 'scripts/pr-size.test.mjs', 'scripts/java-check.test.mjs', 'scripts/deliver.test.mjs', 'scripts/deploy-test.test.mjs', 'scripts/ci-evidence.test.mjs', 'scripts/patrol.test.mjs')
    await step('下载重试测试', 'bash', ['scripts/prepare-maven.test.sh'])
    await step('YAML', 'yamllint', ['-c', 'config/lint/.yamllint.yml', '.'])
    const skip = readFileSync('config/lint/.codespell.skip', 'utf8').split(/\r?\n/).filter(v => !/^\s*(#|$)/.test(v))
    await step('拼写', 'codespell', ['--skip', skip.join(','), '--ignore-words', 'config/lint/.codespell.ignorewords'])
    await step('密钥扫描', 'gitleaks', ['git', '--redact', '--config=.gitleaks.toml', '--log-opts=' + base + '..' + head])
    await step('Actions', 'actionlint', [])
  }
  async function agent() {
    const cli = 'e2e/agent-eval/cli.mjs', bank = 'e2e/agent-eval/regression'
    await node('评分规则', '--test', 'e2e/agent-eval/score.test.mjs')
    await step('本地执行器', 'python3', ['-B', '-m', 'unittest', 'discover', '-s', 'scripts/bi_worker'])
    await step('基线副本', 'git', ['worktree', 'add', '--detach', '../previous', base])
    const prior = '../previous/' + bank
    if (existsSync(prior + '/lock.json')) {
      await node('保留旧题', 'e2e/agent-eval/learn.mjs', 'retain', prior, bank)
      await node('基线回放', cli, 'replay', prior, '../previous', '../before')
      await node('历史回放', cli, 'replay', prior, '.', '../after')
      await node('逐题比较', cli, 'compare', prior, '../before', '../after', '../compare.json')
    }
    await node('当前回放', cli, 'replay', bank, '.', '../current')
  }
  async function backend(packaged) {
    await step('Maven 预取', 'bash', ['scripts/prepare-maven.sh'])
    await step('Docker 可用性', 'docker', ['version', '--format', '{{.Server.Version}}'])
    try {
      const args = ['backend/verify.mjs', '--clean', '--ci']
      if (large) args.push('--pre-pr')
      report.backendPhases = []
      await step('后端完整验证', process.execPath, args, '.', {}, message => {
        if (message?.type === 'phase') report.backendPhases.push(message)
        if (message?.type === 'packaged') {
          report.packagedMs = Date.now() - start
          console.error('[预检] 后端产物就绪')
          packaged()
        }
      })
    } finally {
      report.classes = backendEvidence()
    }
    requireTests(report.classes)
    await step('SQL 和 API 快照', 'git', ['diff', '--exit-code', 'HEAD', '--', 'backend/*/src/test/resources/golden', 'docs/api'])
  }
  // 快速检查不打包、不安装，也不运行测试。
  async function quickBackend() {
    await step('Maven 预取', 'bash', ['scripts/prepare-maven.sh'])
    await node('后端快速检查', 'scripts/java-check.mjs', base, '--all')
  }
  async function quickWeb() {
    await npm('frontend', 'ci')
    await together(['build', 'lint', 'format:check'].map(target => npm('frontend', target)))
  }
  async function quickE2e() {
    for (const target of ['ci', 'lint', 'type-check', 'check:scenarios']) await npm('e2e', target)
  }
  async function build() {
    await npm('frontend', 'ci')
    await npm('frontend', 'build')
  }
  async function check() {
    // 共享测试机的可见 CPU 数远大于 CI 单机，限制并行进程，保留原超时和所有断言。
    await step('frontend check', 'npm', ['run', 'check'], 'frontend', {
      VITEST_MAX_WORKERS: process.env.VITEST_MAX_WORKERS || '4',
    })
  }
  async function browserPrep() {
    for (const target of ['ci', 'lint', 'type-check', 'check:scenarios']) await npm('e2e', target)
    await step('启动测试', 'node', ['--test', 'support/test-server.test.ts'], 'e2e')
    await step('Chromium', 'npx', ['playwright', 'install', '--only-shell', 'chromium'], 'e2e')
    await step('默认场景清单', 'npx', ['cucumber-js', '--config', 'cucumber.config.ts', '--dry-run',
      '--format', 'message:../../expected.ndjson'], 'e2e')
  }
  async function browsers() {
    // 启动器缺少产物时会尝试补建，预检中必须拒绝这种情况，避免重复写入 target。
    for (const path of ['backend/bi-app/target/bi-app.jar', 'frontend/dist/index.html']) {
      const file = statSync(path)
      if (!file.isFile() || !file.size) throw new Error('缺少本轮构建产物 ' + path)
    }
    const expected = scenarios(readFileSync('../expected.ndjson', 'utf8'))
    report.expected = expected.length
    report.scenarios = []
    const usedPorts = new Set()
    async function runShard(i) {
      const lane = resolve('../lane-' + i)
      mkdirSync(lane)
      for (const dir of ['frontend', 'backend']) symlinkSync(resolve(dir), join(lane, dir))
      const cwd = join(lane, 'e2e')
      cpSync('e2e', cwd, { recursive: true, filter: file => !['e2e/node_modules', 'e2e/cucumber-report'].includes(file) })
      symlinkSync(resolve('e2e/node_modules'), join(cwd, 'node_modules'))
      const [p, snapshotPort, pushPort, oidcPort] = await allocatePorts(4, usedPorts)
      const shard = (i + 1) + '/8'
      await step('浏览器 ' + shard, ...loopbackOnly('node', ['scripts/run-cucumber.ts', '--', '--shard', shard]), cwd, {
        E2E_PORT: p, E2E_SNAPSHOT_PORT: snapshotPort, E2E_PUSH_PORT: pushPort, E2E_OIDC_PORT: oidcPort,
        E2E_JAVA_OPTS: '-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=3',
      })
      report.scenarios.push(...scenarios(readFileSync(join(cwd, 'cucumber-report/report.ndjson'), 'utf8')))
    }
    // 与后端并行时给真实数据库留出启动资源，默认最多四片同时运行。
    report.browserWorkers = Number(process.env.BI_PRE_PR_BROWSER_WORKERS ?? 4)
    await runShards(report.browserWorkers, runShard)
    verifySelection(expected, report.scenarios)
  }
  try {
    if (!['auto', 'full'].includes(mode) || git('rev-parse', 'HEAD') !== head) throw new Error('候选版本不符')
    git('merge-base', '--is-ancestor', base, head)
    for (const name of Object.keys(process.env)) if (name.startsWith('E2E_')) delete process.env[name]
    report.paths = git('diff', '--no-renames', '--name-only', '-z', base, head).split('\0').filter(Boolean)
    report.plan = plan(report.paths, mode)
    report.skipped = Object.keys(report.plan).filter(key => !report.plan[key])
    await guards()
    const jobs = []
    if (report.plan.agent) jobs.push(agent())
    if (report.plan.full) jobs.push(pipeline({ backend, build, check, prepare: browserPrep, browsers }))
    else {
      if (report.plan.backend) jobs.push(quickBackend())
      if (report.plan.web) jobs.push(quickWeb())
      if (report.plan.e2e) jobs.push(quickE2e())
    }
    await together(jobs)
    if (git('status', '--porcelain') || git('rev-parse', 'HEAD') !== head) throw new Error('预检期间源码发生变化')
    report.passed = true
  } catch (error) {
    report.error = error.message
    console.error(error)
    process.exitCode = 1
  } finally {
    report.ms = Date.now() - start
    console.log(JSON.stringify(report))
  }
}

if (import.meta.main ?? (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href)) {
  await run(...process.argv.slice(2))
}
