import { chromium } from '@playwright/test'
import { existsSync, readFileSync } from 'node:fs'
import { resolve, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parseArgs } from 'node:util'
import {
  artifacts as builds,
  availableAddress,
  startServer,
  stopServer,
  waitForHealth,
} from '../support/test-server.ts'
import { compareDirs } from './bundle.mjs'
import { digest, folder, judge, probeDigest, save } from './evidence.mjs'
import { runProbes } from './probe.ts'

const { values, positionals } = parseArgs({
  allowPositionals: true,
  options: { root: { type: 'string' } },
})
const [suite, dest, source] = positionals
const json = (file) => JSON.parse(readFileSync(file, 'utf8'))
if (suite === 'compare') {
  const ok = compareDirs(dest, source)
  console.log(ok ? '同一探针，旧版复现，新版通过' : '证据不足或对照不成立')
  process.exit(ok ? 0 : 2)
}
if (!dest || !['choice', 'roles'].includes(suite)) {
  console.error(
    'node e2e/verify/run.mjs choice|roles 新目录 40位源码提交号 [--root 已构建的副本] 或 compare 旧目录 新目录',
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
const root = resolve(values.root ?? fileURLToPath(new URL('../..', import.meta.url)))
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
  const { env } = process
  if (env.E2E_REUSE_SERVER === '1' || env.E2E_BASE_URL || !/^\d+$/.test(env.E2E_PORT || '18080'))
    throw Error('只验收自己启动的回环服务')
  delete env.BI_PORTAL_USER
  delete env.BI_PORTAL_PASSWORD
  env.E2E_JAVA_OPTS = '-XX:TieredStopAtLevel=1 ' + (env.E2E_JAVA_OPTS ?? '')
  report.probe = probeDigest((file) => readFileSync(new URL(file, import.meta.url)))
  const files = builds(root)
  const artifacts = () => ({ jar: digest(files.jar), index: digest(files.index) })
  report.artifacts = artifacts()
  const port = Number(env.E2E_PORT || '18080')
  const baseURL = 'http://127.0.0.1:' + port
  const address = await availableAddress(baseURL, port)
  const log = join(dir, 'server.log')
  const { server, marker } = await startServer({ root, address, port, log })
  let result
  try {
    await waitForHealth(baseURL, log, server, marker)
    const browser = await chromium.launch({ headless: true, args: ['--no-proxy-server'] })
    try {
      result = await runProbes(browser, baseURL, suite, dir)
    } finally {
      await browser.close()
    }
  } finally {
    await stopServer(server)
  }
  if (JSON.stringify(report.artifacts) !== JSON.stringify(artifacts())) throw Error('产物变化')
  for (const key of suite === 'choice'
    ? ['offered', 'choice', 'comparison']
    : ['admin', 'analyst']) {
    if (existsSync(join(dir, key + '.json'))) {
      report.data[key] = json(join(dir, key + '.json'))
      report.data[key].screenshot = digest(join(dir, key + '.png'))
    }
  }
  report.run = { ...result, exit: result.failed ? 1 : 0, finished: true, other: false }
  report.status = judge(suite, report.data, report.run)
} catch (e) {
  console.error(e.message)
  report.error = e.code || 'INCOMPLETE'
}
report.finished = new Date().toISOString()
save(dir, report)
