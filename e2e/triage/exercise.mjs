import { spawnSync } from 'node:child_process'
import { readFileSync, existsSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { loadMap } from '../verify/map.mjs'
import { folder, save, digest } from '../verify/evidence.mjs'
import { requireProof } from './evidence.mjs'

const [version, dest, ...ids] = process.argv.slice(2)
const cwd = fileURLToPath(new URL('..', import.meta.url))
const out = folder(dest)
const report = {
  version,
  areas: ids,
  started: new Date().toISOString(),
  layer: 'area-e2e',
  status: 'BLOCKED',
}
try {
  requireProof(
    process.env.BI_ISOLATED_TEST === '1' && /^[0-9a-f]{40}$/.test(version) && ids.length,
    '仅在隔离测试副本运行',
  )
  const map = loadMap()
  const paths = ids.flatMap((id) => {
    const area = map.find((a) => a.id === id)
    requireProof(area && id !== 'vector', '未知分组或需要外部模型')
    return area.files
      .filter((f) => f.path !== 'features/accessibility/main-pages.feature')
      .map((f) => f.path)
  })
  requireProof(new Set(paths).size === paths.length && paths.length, '重复或空场景')
  const env = { ...process.env }
  requireProof(
    !env.E2E_CUCUMBER_TAGS &&
      env.E2E_REUSE_SERVER !== '1' &&
      env.E2E_FORCE_BUILD !== '1' &&
      /^\d+$/.test(env.E2E_PORT || '18080'),
    '检查端口与复用开关',
  )
  env.BI_TRIAGE_FILES = paths.join(',')
  env.E2E_BASE_URL = 'http://127.0.0.1:' + (env.E2E_PORT || '18080')
  env.E2E_JAVA_OPTS = '-XX:TieredStopAtLevel=1'
  delete env.BI_PORTAL_PASSWORD
  delete env.BI_PORTAL_USER
  const jar = join(cwd, '../backend/bi-app/target/bi-app.jar')
  const web = join(cwd, '../frontend/dist/index.html')
  report.artifacts = { jar: digest(jar), index: digest(web) }
  const file = join(cwd, 'cucumber-report/report.ndjson')
  const start = Date.now()
  const result = spawnSync(
    process.execPath,
    ['scripts/run-cucumber.ts', '--', '--profile', 'triage'],
    { cwd, env, stdio: 'inherit' },
  )
  requireProof(
    !result.error &&
      !result.signal &&
      existsSync(file) &&
      statSync(file).mtimeMs >= start &&
      digest(jar) === report.artifacts.jar &&
      digest(web) === report.artifacts.index,
    '运行结果缺失或过期',
  )
  const events = readFileSync(file, 'utf8')
    .trim()
    .split(/\r?\n/)
    .map((s) => JSON.parse(s))
  const pickles = new Map(events.filter((m) => m.pickle).map((m) => [m.pickle.id, m.pickle]))
  const cases = new Map(
    events.filter((m) => m.testCase).map((m) => [m.testCase.id, pickles.get(m.testCase.pickleId)]),
  )
  const starts = events.filter((m) => m.testCaseStarted).map((m) => m.testCaseStarted)
  const ended = new Set(events.map((m) => m.testCaseFinished?.testCaseStartedId).filter(Boolean))
  report.scenarios = starts.map((c) => {
    const item = cases.get(c.testCaseId)
    const steps = events
      .map((m) => m.testStepFinished)
      .filter((s) => s?.testCaseStartedId === c.id)
      .map((s) => s.testStepResult.status)
    const path = item.uri.replaceAll('\\', '/')
    requireProof(paths.includes(path) && ended.has(c.id) && steps.length, '场景缺失或越界')
    return { path, name: item.name, steps: steps.length, ok: steps.every((s) => s === 'PASSED') }
  })
  requireProof(
    paths.every((path) => report.scenarios.some((s) => s.path === path)) &&
      events.at(-1).testRunFinished,
    '场景范围不完整',
  )
  if (
    result.status === 0 &&
    events.at(-1).testRunFinished.success &&
    report.scenarios.every((s) => s.ok)
  )
    report.status = 'PASS'
  else if (result.status === 1 && report.scenarios.some((s) => !s.ok)) report.status = 'FAIL'
} catch {
  console.error('未取得完整的分组测试结果，请核对测试副本、端口、依赖和场景。')
}
report.finished = new Date().toISOString()
save(out, report)
