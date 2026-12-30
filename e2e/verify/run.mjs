import { spawnSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, readFileSync } from 'node:fs'
import { resolve, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { compareDirs } from './bundle.mjs'
import { digest, folder, judge, save } from './evidence.mjs'

const [suite, dest, source] = process.argv.slice(2)
const json = (file) => JSON.parse(readFileSync(file, 'utf8'))
if (suite === 'compare') {
  const ok = compareDirs(dest, source)
  console.log(ok ? '同一探针，旧版复现，新版通过' : '证据不足或对照不成立')
  process.exit(ok ? 0 : 2)
}
if (!dest || !['choice', 'roles'].includes(suite)) {
  console.error(
    'node e2e/verify/run.mjs choice|roles 新目录 40位源码提交号 或 compare 旧目录 新目录',
  )
  process.exit(2)
}
let dir
try {
  dir = folder(dest)
} catch {
  console.error('证据目录须为可创建的新目录')
  process.exit(2)
}
const cwd = fileURLToPath(new URL('..', import.meta.url))
const report = {
  suite,
  version: source,
  layer: suite === 'choice' ? 'demo' : 'gateway-simulation',
  started: new Date().toISOString(),
  status: 'BLOCKED',
  data: {},
}
try {
  if (!/^[a-f0-9]{40}$/.test(source)) throw Error('请提供构建来源的完整提交号')
  const env = { ...process.env }
  if (
    env.E2E_REUSE_SERVER === '1' ||
    env.E2E_FORCE_BUILD === '1' ||
    env.E2E_CUCUMBER_TAGS ||
    !/^\d+$/.test(env.E2E_PORT || '18080')
  )
    throw Error('不能复用外部服务、强制构建或覆盖标签')
  env.E2E_BASE_URL = 'http://127.0.0.1:' + (env.E2E_PORT || '18080')
  env.BI_VERIFY_OUT = dir
  const hash = createHash('sha256')
  for (const f of ['probe.feature', 'probe.steps.ts', 'evidence.mjs', 'run.mjs', 'bundle.mjs'])
    hash.update(digest(join(cwd, 'verify', f)))
  report.probe = hash.digest('hex')
  const jar = resolve(cwd, '../backend/bi-app/target/bi-app.jar')
  const index = resolve(cwd, '../frontend/dist/index.html')
  const artifacts = () => ({ jar: digest(jar), index: digest(index) })
  report.artifacts = artifacts()
  env.E2E_FORCE_BUILD = '0'
  delete env.BI_PORTAL_USER
  delete env.BI_PORTAL_PASSWORD
  env.E2E_JAVA_OPTS = '-XX:TieredStopAtLevel=1'
  const result = spawnSync(
    process.execPath,
    [
      'scripts/run-cucumber.ts',
      '--',
      '--import',
      'verify/probe.steps.ts',
      '--tags',
      '@verify-' + suite,
      'verify/probe.feature',
    ],
    { cwd, env, stdio: 'inherit' },
  )
  if (
    result.error ||
    result.signal ||
    JSON.stringify(report.artifacts) !== JSON.stringify(artifacts())
  )
    throw Error('运行中断或产物变化')
  for (const key of suite === 'choice'
    ? ['offered', 'choice', 'comparison']
    : ['admin', 'analyst']) {
    if (existsSync(join(dir, key + '.json'))) {
      report.data[key] = json(join(dir, key + '.json'))
      report.data[key].screenshot = digest(join(dir, key + '.png'))
    }
  }
  const messages = readFileSync(join(cwd, 'cucumber-report/report.ndjson'), 'utf8')
    .trim()
    .split(/\r?\n/)
    .map((line) => JSON.parse(line))
  const steps = messages
    .filter((m) => m.testStepFinished)
    .map((m) => m.testStepFinished.testStepResult.status)
  report.run = {
    exit: result.status,
    cases: messages.filter((m) => m.testCaseFinished).length,
    finished: messages.at(-1)?.testRunFinished?.success === (result.status === 0),
    failed: steps.filter((s) => s === 'FAILED').length,
    other:
      messages.some(
        (m) => m.testRunHookFinished && m.testRunHookFinished.result.status !== 'PASSED',
      ) ||
      !steps.length ||
      steps.some((s) => !['PASSED', 'FAILED'].includes(s)),
  }
  report.status = judge(suite, report.data, report.run)
} catch (e) {
  console.error(e.message)
  report.error = e.code || 'INCOMPLETE'
}
report.finished = new Date().toISOString()
save(dir, report)
