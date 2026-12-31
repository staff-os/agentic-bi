// 仅在隔离测试机的全新 Git 副本执行。标准输出只交付结构化结果。
import { spawn, execFileSync } from 'node:child_process'
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, symlinkSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { randomInt } from 'node:crypto'

export function plan(paths, mode) {
  const touches = pattern => paths.some(path => pattern.test(path))
  const full = mode === 'full' || touches(/^(?:\.github\/|\.githooks\/|scripts\/(?:pre-pr|prepare-maven)|e2e\/(?:scripts|support|package|cucumber|test-env))/)
  const backend = full || touches(/^(backend|config|docs\/api)\//)
  const web = full || touches(/^frontend\//)
  const browser = full || backend || web || touches(/^(?:e2e\/|Dockerfile|docker-compose|deploy\/)/)
  // 业务代码使用整个确定性套件，避免业务标签遗漏跨模块回归。
  return { backend, web, browser, agent: backend || touches(/^(?:\.agents\/|scripts\/bi_worker\/|e2e\/)/) }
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

async function run(base, head, mode) {
  const start = Date.now()
  const report = { base, head, mode, passed: false, steps: [], skipped: [] }
  function step(label, cmd, args, cwd = '.', env = {}) {
    const record = { label, status: 'running' }
    report.steps.push(record)
    const time = Date.now()
    console.error('[预检] ' + label)
    return new Promise((accept, reject) => {
      const child = spawn(cmd, args, { cwd, stdio: ['ignore', 2, 2], env: { ...process.env, ...env } })
      child.once('error', error => { record.status = 'failed'; reject(error) })
      child.once('close', code => {
        record.ms = Date.now() - time
        record.status = code === 0 ? 'passed' : 'failed'
        if (code === 0) accept()
        else reject(new Error(label + ' 失败，退出码 ' + code))
      })
    })
  }
  async function together(jobs) {
    const results = await Promise.allSettled(jobs)
    const errors = results.filter(r => r.status === 'rejected')
    if (errors.length) throw new Error(errors.map(r => r.reason.message).join('，'))
  }
  const node = (label, ...args) => step(label, process.execPath, args)
  const npm = (dir, target) => step(dir + ' ' + target, 'npm', target === 'ci' ? ['ci'] : ['run', target], dir)
  async function guards() {
    await node('文本', 'scripts/check-text-hygiene.mjs')
    await node('增量违规', 'scripts/no-new-violations.mjs', base)
    await node('交付脚本', '--test', 'scripts/codex-review.test.mjs', 'scripts/pre-pr.test.mjs')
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
  async function backend() {
    await step('Maven 预取', 'bash', ['scripts/prepare-maven.sh'])
    if (report.plan.backend) {
      await step('Docker 可用性', 'docker', ['version', '--format', '{{.Server.Version}}'])
      try {
        await node('后端完整验证', 'backend/verify.mjs', '--clean', '--ci')
      } finally {
        report.classes = backendEvidence()
      }
      requireTests(report.classes)
      await step('SQL 和 API 快照', 'git', ['diff', '--exit-code', 'HEAD', '--', 'backend/*/src/test/resources/golden', 'docs/api'])
    } else {
      await step('浏览器后端构建', './mvnw', ['-B', '-ntp', 'package', '-pl', 'bi-app', '-am', '-Dmaven.test.skip=true', '-Dquality.skip=true'], 'backend')
    }
  }
  async function frontend() {
    await npm('frontend', 'ci')
    // 共享测试机的可见 CPU 数远大于 CI 单机，限制并行进程，保留原超时和所有断言。
    if (report.plan.web) await step('frontend check', 'npm', ['run', 'check'], 'frontend', {
      VITEST_MAX_WORKERS: process.env.VITEST_MAX_WORKERS || '4',
    })
    await npm('frontend', 'build')
  }
  async function browserPrep() {
    for (const target of ['ci', 'lint', 'type-check', 'check:scenarios']) await npm('e2e', target)
    await step('启动测试', 'node', ['--test', 'support/test-server.test.ts'], 'e2e')
    await step('Chromium', 'npx', ['playwright', 'install', '--only-shell', 'chromium'], 'e2e')
    await step('默认场景清单', 'npx', ['cucumber-js', '--config', 'cucumber.config.ts', '--dry-run',
      '--format', 'message:../../expected.ndjson'], 'e2e')
  }
  async function browsers() {
    const expected = scenarios(readFileSync('../expected.ndjson', 'utf8'))
    report.expected = expected.length
    report.scenarios = []
    const port = randomInt(19000, 31000)
    async function runShard(i) {
      const lane = resolve('../lane-' + i)
      mkdirSync(lane)
      for (const dir of ['frontend', 'backend']) symlinkSync(resolve(dir), join(lane, dir))
      const cwd = join(lane, 'e2e')
      cpSync('e2e', cwd, { recursive: true, filter: file => !['e2e/node_modules', 'e2e/cucumber-report'].includes(file) })
      symlinkSync(resolve('e2e/node_modules'), join(cwd, 'node_modules'))
      const p = port + i * 4, shard = (i + 1) + '/8'
      await step('浏览器 ' + shard, 'node', ['scripts/run-cucumber.ts', '--', '--shard', shard], cwd, {
        E2E_PORT: p, E2E_SNAPSHOT_PORT: p + 1, E2E_PUSH_PORT: p + 2, E2E_OIDC_PORT: p + 3,
        E2E_JAVA_OPTS: '-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=3',
      })
      report.scenarios.push(...scenarios(readFileSync(join(cwd, 'cucumber-report/report.ndjson'), 'utf8')))
    }
    // 单台测试机分两批执行，仍使用 CI 的八份分片。
    for (const start of [0, 4]) await together([0, 1, 2, 3].map(offset => runShard(start + offset)))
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
    if (report.plan.browser) jobs.push(backend(), frontend(), browserPrep())
    await together(jobs)
    if (report.plan.browser) await browsers()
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
