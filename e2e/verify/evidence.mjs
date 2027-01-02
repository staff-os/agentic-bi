import { createHash } from 'node:crypto'
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs'
import { resolve, join } from 'node:path'

export const digest = (file) => createHash('sha256').update(readFileSync(file)).digest('hex')

/** 决定对照结论的全部程序。任何一个变化后，旧报告都不能与新报告比较。 */
export const PROBE_FILES = [
  'pages.ts',
  'probe.ts',
  'evidence.mjs',
  'run.mjs',
  'bundle.mjs',
  '../support/test-server.ts',
]
export function probeDigest(read) {
  const hash = createHash('sha256')
  for (const file of PROBE_FILES) hash.update(createHash('sha256').update(read(file)).digest('hex'))
  return hash.digest('hex')
}
export function folder(name) {
  const dir = resolve(name)
  mkdirSync(dir, { mode: 0o700 })
  return dir
}
export function save(dir, report) {
  writeFileSync(join(dir, 'report.json'), JSON.stringify(report, null, 2) + '\n', { flag: 'wx' })
  console.log(JSON.stringify(report))
  process.exitCode = { PASS: 0, FAIL: 1, BLOCKED: 2 }[report.status] ?? 2
}

// 缺失证据、跑错场景或对照不成立时，不得推断产品缺陷。
export function judge(suite, data, run) {
  if (run.cases !== 2 || !run.finished || ![0, 1].includes(run.exit) || run.other) return 'BLOCKED'
  const { offered, choice, comparison, admin, analyst } = data
  let valid, defect
  if (suite === 'choice') {
    if (
      offered?.tables !== 0 ||
      !offered.label?.includes('期末库存') ||
      comparison?.options?.join('|') !== '环比下降|同比下降' ||
      !choice
    )
      return 'BLOCKED'
    defect = choice.repeat === true && choice.reason?.includes('验收压仓量') && choice.rows === 0
    valid =
      choice.repeat === false &&
      offered.label === '上周各品类的期末库存' &&
      choice.rows === 3 &&
      choice.columns?.includes('品类') &&
      choice.columns?.join().includes('期末库存') &&
      ['上周', '按品类拆分'].every((v) => choice.fields?.join().includes(v))
  } else if (suite === 'roles') {
    if (
      admin?.admin !== true ||
      analyst?.admin !== false ||
      admin.api !== 200 ||
      analyst.api !== 403 ||
      analyst.visible !== false
    )
      return 'BLOCKED'
    defect = admin.visible === false && admin.overview === false
    valid = admin.visible === true && admin.overview === true
  }
  if (valid && run.exit === 0 && run.failed === 0) return 'PASS'
  if (defect && run.exit === 1 && run.failed === 1) return 'FAIL'
  return 'BLOCKED'
}

export function comparable(a, b) {
  return (
    ['choice', 'roles'].includes(a.suite) &&
    a.suite === b.suite &&
    a.layer === b.layer &&
    a.layer === (a.suite === 'choice' ? 'demo' : 'gateway-simulation') &&
    [a, b].every(
      (r) => /^[a-f0-9]{40}$/.test(r.version) && r.status === judge(r.suite, r.data, r.run),
    ) &&
    a.version !== b.version &&
    /^[a-f0-9]{64}$/.test(a.probe) &&
    a.probe === b.probe &&
    a.status === 'FAIL' &&
    b.status === 'PASS'
  )
}
